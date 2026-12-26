package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.levarac.beid.persistence.BindingRecord
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecord
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.persistence.withFolderSync
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CheckpointSigningIdentityTest {
    private val directory = Files.createTempDirectory("checkpoint-signing").toFile()
    private val folder = SessionCheckpointStore.defaultDirectory(directory)
    private val store = SessionCheckpointStore(folder)
    private val proofs get() = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records

    @Test
    fun newCheckpointRecordsBothPublicKeys() = runTest {
        checkpoint()
        val row = Json.parseToJsonElement(file().readText()).jsonObject.getValue("records").jsonArray.single().jsonObject
        assertEquals(
            JsonObject(mapOf(
                "ownerPublicKeyHex" to JsonPrimitive("03" + "44".repeat(32)),
                "eventSigningPublicKeyHex" to JsonPrimitive("02" + "33".repeat(32)),
            )),
            row["signingIdentity"],
        )
    }

    @Test
    fun changedOwnerPermanentlyStopsOnlyThatProof() = runTest {
        val before = checkpoint()
        val id = store.proofIds().single()
        val replacement = FakeSensingCryptography(ownerPublicKeyResult = replacementKey())
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val resumed = coordinator(replacement, engine, registry)
        resumed.drainPendingSubmissionsOnForeground()
        runCurrent()
        assertUnsigned(replacement, before)
        joinPromotedVectorEvent(resumed, engine, registry)
        detect(engine)
        val second = assertNotNull(resumed.currentProofId)
        assertNotEquals(id, second)
        resumed.leaveEvent()
        runCurrent()
        resumed.dispose()
        assertEquals(second, proofs.single().proofId)

        val original = FakeSensingCryptography()
        recover(original)
        assertEquals(0, signCount(original))
        assertEquals(listOf(id), store.proofIds())
        assertContentEquals(before, file().readBytes())
    }

    @Test
    fun changedEventKeySurvivesFailureAfterTheMarkerRename() = runTest {
        val before = checkpoint()
        val replacement = FakeSensingCryptography(eventSigningPublicKeyResult = replacementKey())
        var syncAttempted = false
        withFolderSync({ target ->
            if (target == folder) {
                syncAttempted = true
                throw IOException("folder sync failed after rename")
            }
        }) { recover(replacement) }
        assertUnsigned(replacement, before)
        assertTrue(syncAttempted)
        // An unreadable marker still forbids signing, even without its contents.
        val marker = folder.listFiles()!!.single { it.extension == "key-mismatch" }
        marker.writeBytes(byteArrayOf())
        val original = FakeSensingCryptography()
        recover(original)
        assertUnsigned(original, before)
    }

    @Test
    fun disposalDuringKeyReadDoesNotLetASecondRecoverySignTheProof() = runTest {
        val before = checkpoint()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replacing = object : FakeSensingCryptography() {
            override fun eventSigningPublicKey(eventCode: String): ByteArray {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                return replacementKey()
            }
        }
        val executor = Executors.newSingleThreadExecutor()
        executor.asCoroutineDispatcher().use { dispatcher ->
            val first = coordinator(replacing, dispatcher = dispatcher)
            val original = FakeSensingCryptography()
            try {
                first.drainPendingSubmissionsOnForeground()
                assertTrue(entered.await(10, TimeUnit.SECONDS))
                first.dispose()
                // The original attempt still owns the proof while its read is in progress.
                recover(original)
                assertEquals(0, signCount(original))
            } finally {
                release.countDown()
                executor.submit {}.get(10, TimeUnit.SECONDS)
                first.dispose()
            }
            assertUnsigned(replacing, before)
            recover(original)
            assertUnsigned(original, before)
        }
    }

    @Test
    fun failedMarkerWriteIsRetriedBeforeTheSameProcessCanSign() = runTest {
        val before = checkpoint()
        val marker = File(folder, store.proofIds().single().toString() + ".key-mismatch")
        val owner = SessionCheckpointRuntimeOwner()
        val replacement = object : FakeSensingCryptography() {
            override fun eventSigningPublicKey(eventCode: String): ByteArray {
                // A directory at the destination prevents the atomic rename.
                check(marker.mkdir())
                return replacementKey()
            }
        }
        val first = coordinator(replacement, owner = owner)
        first.drainPendingSubmissionsOnForeground()
        runCurrent()
        first.dispose()
        assertUnsigned(replacement, before)
        assertTrue(marker.isDirectory && marker.delete())
        val original = FakeSensingCryptography()
        val second = coordinator(original, owner = owner)
        second.drainPendingSubmissionsOnForeground()
        runCurrent()
        second.dispose()
        assertUnsigned(original, before)
        assertTrue(marker.isFile)
        recover(original)
        assertUnsigned(original, before)
    }

    @Test
    fun changeBetweenRecordingAndLastFlushCannotReplaceTheCapturedPair() = runTest {
        val crypto = SwitchingCrypto()
        val live = record(crypto)
        crypto.changed = true
        live.leaveEvent()
        runCurrent()
        live.dispose()
        assertEquals(0, signCount(crypto))
        val before = file().readBytes()
        val original = FakeSensingCryptography()
        recover(original)
        assertUnsigned(original, before)
    }

    @Test
    fun transientReadFailureRetriesWithTheOriginalPair() = runTest {
        val before = checkpoint()
        val unavailable = SwitchingCrypto().apply { unavailable = true }
        recover(unavailable)
        assertUnsigned(unavailable, before)
        val original = FakeSensingCryptography()
        recover(original)
        assertEquals(1, signCount(original))
        assertEquals(7L, proofs.single().eninStart)
        assertTrue(store.proofIds().isEmpty())
    }

    @Test
    fun missingAtCaptureCannotBecomeALegacyCheckpoint() = runTest {
        val crypto = SwitchingCrypto().apply { unavailable = true }
        val live = record(crypto)
        crypto.unavailable = false
        live.checkpointSession()
        simulateCheckpointProcessDeath(directory)
        val before = file().readBytes()
        val recovered = FakeSensingCryptography()
        recover(recovered)
        assertUnsigned(recovered, before)
    }

    @Test
    fun partialOrNullIdentityNeverFallsBackToLegacySigning() = runTest {
        checkpoint()
        for (bad in listOf(JsonNull, JsonObject(mapOf("ownerPublicKeyHex" to JsonPrimitive("00"))))) {
            rewrite { JsonObject(it + ("signingIdentity" to bad)) }
            val before = file().readBytes()
            val crypto = FakeSensingCryptography()
            recover(crypto)
            assertUnsigned(crypto, before)
        }
    }

    @Test
    fun legacyBindingRejectsAReplacementEvenIfTheOriginalKeyReturns() = runTest {
        val before = legacyCheckpointWithBinding()
        val replacement = FakeSensingCryptography(eventSigningPublicKeyResult = replacementKey())
        recover(replacement)
        assertUnsigned(replacement, before)
        val original = FakeSensingCryptography()
        recover(original)
        assertUnsigned(original, before)
    }

    @Test
    fun existingSignatureWithAnotherOwnerKeepsTheLegacyCheckpointAndStopsRecovery() = runTest {
        val before = legacyCheckpointWithBinding()
        val checkpoint = assertNotNull(store.load(store.proofIds().single()))
        val original = FakeSensingCryptography()
        val signed = SelfProofRecord(
            proofId = checkpoint.proofId, eventCode = checkpoint.eventCode,
            eventIdHash = EventIdHash.compute(checkpoint.eventCode),
            eventSigningPublicKey = original.eventSigningPublicKey(checkpoint.eventCode),
            eninStart = checkpoint.eninStart, eninEnd = checkpoint.eninEnd,
            ownerPublicKey = replacementKey(), signature = SensingRecoverableSignature(ByteArray(32), ByteArray(32), 0),
        )
        SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).add(signed)
        val stored = proofs.single()

        recover(original)
        assertEquals(0, signCount(original))
        assertEquals(listOf(stored), proofs)
        val snapshots = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
        assertEquals(3, snapshots.snapshot(checkpoint.proofId)?.observationCount)
        assertContentEquals(before, file().readBytes())
        assertTrue(File(folder, checkpoint.proofId.toString() + ".key-mismatch").isFile)
    }

    @Test
    fun matchingLegacyBindingStillSignsTheRecordedRange() = runTest {
        val before = legacyCheckpointWithBinding()
        val backup = file()
        val original = FakeSensingCryptography()
        recover(original)
        assertEquals(1, signCount(original))
        assertEquals(7L to 7L, proofs.single().let { it.eninStart to it.eninEnd })
        assertTrue(store.proofIds().isEmpty())

        // A restart after writing the signature but before deleting the backup.
        backup.writeBytes(before)
        recover(original)
        assertEquals(1, signCount(original))
        assertTrue(store.proofIds().isEmpty())
    }

    private fun TestScope.legacyCheckpointWithBinding(): ByteArray {
        checkpoint()
        rewrite { JsonObject(it - "signingIdentity") }
        val before = file().readBytes()
        val original = FakeSensingCryptography()
        val checkpoint = assertNotNull(store.load(store.proofIds().single()))
        BindingRecordStore(BindingRecordStore.defaultFile(directory)).add(
            BindingRecord(
                proofId = checkpoint.proofId, eventCode = checkpoint.eventCode, walletAddress = "wallet",
                eventSigningPublicKey = original.eventSigningPublicKey(checkpoint.eventCode),
                ownerPublicKey = original.ownerPublicKey(), chainId = 1L, nonce = ByteArray(32),
                issuedAt = "2026-01-01T00:00:00Z", walletSignatureHex = "00",
                deviceSignature = SensingRecoverableSignature(ByteArray(32), ByteArray(32), 0),
            ),
        )
        return before
    }

    private fun TestScope.record(crypto: FakeSensingCryptography): EventJoinCoordinator {
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(crypto, engine, registry)
        joinPromotedVectorEvent(live, engine, registry)
        detect(engine)
        assertNotNull(live.currentProofId)
        return live
    }

    private fun detect(engine: FakeEventJoinEngine) {
        repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "device-$it") }
    }

    private fun TestScope.checkpoint(): ByteArray {
        record(FakeSensingCryptography()).checkpointSession()
        simulateCheckpointProcessDeath(directory)
        return file().readBytes()
    }

    private fun TestScope.recover(crypto: FakeSensingCryptography) {
        val recovery = coordinator(crypto)
        recovery.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovery.dispose()
    }

    private fun assertUnsigned(crypto: FakeSensingCryptography, before: ByteArray) {
        assertEquals(0, signCount(crypto))
        assertTrue(proofs.isEmpty())
        assertContentEquals(before, file().readBytes())
        val snapshots = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
        assertEquals(3, snapshots.snapshot(store.proofIds().single())?.observationCount)
    }

    private fun signCount(crypto: FakeSensingCryptography) =
        crypto.calls.count { it is FakeSensingCryptography.Call.SignSelfProof }

    private fun file() = File(folder, store.proofIds().single().toString() + ".json")

    private fun rewrite(change: (JsonObject) -> JsonObject) {
        val root = Json.parseToJsonElement(file().readText()).jsonObject
        val row = root.getValue("records").jsonArray.single().jsonObject
        file().writeText(JsonObject(root + ("records" to JsonArray(listOf(change(row))))).toString())
    }

    private fun TestScope.coordinator(
        crypto: FakeSensingCryptography,
        engine: FakeEventJoinEngine = FakeEventJoinEngine(),
        registry: FakeNearbyEventRegistry = FakeNearbyEventRegistry(),
        owner: SessionCheckpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
        dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
    ) = EventJoinCoordinator(
        engine = engine,
        nearbyRegistry = registry,
        nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + testScheduler.currentTime },
        coroutineScope = backgroundScope,
        sensingCryptography = crypto,
        selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
        bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
        ledgerFilesDir = directory,
        checkpointRuntimeOwner = owner,
        checkpointDispatcher = dispatcher,
    )

    private class SwitchingCrypto : FakeSensingCryptography() {
        var changed = false
        var unavailable = false
        override fun eventSigningPublicKey(eventCode: String): ByteArray {
            if (unavailable) throw IOException("temporary read failure")
            return if (changed) replacementKey() else super.eventSigningPublicKey(eventCode)
        }
    }

    private companion object {
        fun replacementKey() = byteArrayOf(2) + ByteArray(32) { 1 }
    }
}
