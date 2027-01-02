package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ClosedUnsignedWindowStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.persistence.SigilPresenceStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.shared.report.addWindowObservationDraftRpid
import org.levarac.beid.shared.report.createWindowObservationDraft
import org.levarac.beid.wireProofRecording

@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinMainThreadTest {
    @Test
    fun aQueuedStopPublishesTheSignedResultUnlessCleared() = runTest {
        for (clear in listOf(false, true)) {
            val engine = FakeEventJoinEngine()
            val registry = FakeNearbyEventRegistry()
            val live = coordinator(temporaryDirectory(), engine, registry, signer())
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(7, "peer-$it", "peer-$it") }
            val id = assertNotNull(live.currentProofId)
            live.leaveEvent()
            assertNull(live.scanStopResult.value)
            assertTrue(live.stopResultPending.value)
            if (clear) live.clearScanStopResult()
            runCurrent()
            assertFalse(live.stopResultPending.value)
            if (clear) {
                assertNull(live.scanStopResult.value)
            } else {
                assertEquals(id, assertIs<ScanStopResult.Sealed>(live.scanStopResult.value).recordId)
            }
            live.dispose()
        }
    }

    @Test
    fun stopReturnsWithOnlyTheBackupWrittenAndEveryLaterWriteIsRecoverable() = runTest {
        val directory = temporaryDirectory()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry, signer())
        joinPromotedVectorEvent(live, engine, registry)
        val enin = NearbyEventPromotionFixture.ENIN
        fun detect(index: Int) {
            engine.emitDetection(enin, "01" + index.toString().repeat(32), "c0ffee0$index", "01" + "10".repeat(16))
        }
        (1..3).forEach(::detect)
        val id = assertNotNull(live.currentProofId)
        live.checkpointSession()
        detect(4)
        val draft = assertNotNull(WindowObservationDraftStore(WindowObservationDraftStore.defaultFile(directory)).load())
        val images = mutableListOf(copyOfDisk(directory))
        withFolderSync({ folder ->
            if (folder == directory || folder.parentFile == directory) images += copyOfDisk(directory)
        }) {
            live.leaveEvent()
            assertEquals(EventJoinUiState.Idle, live.state.value)
            assertEquals(2, images.size, "only the final backup belongs on the caller")
            assertEquals(4, checkpoints(directory).load(id)?.aggregate?.observationCount)
            live.dispose()
            runCurrent()
        }
        assertTrue(images.size >= 8, "backup, window, ledger, sigil, aggregate, self-proof and collection")
        assertEquals(1, SigilPresenceStore(SigilPresenceStore.defaultFile(directory)).records.size)
        assertTrue(checkpoints(directory).proofIds().isEmpty())
        images += copyOfDisk(directory)
        images.forEachIndexed { index, image ->
            val restored = coordinator(image, crypto = signer())
            restored.drainPendingSubmissionsOnForeground()
            runCurrent()
            val row = ProofRecordStore(ProofRecordStore.defaultFile(image)).records.single()
            assertEquals(id, row.id)
            assertTrue(row.hasSelfProof)
            val proof = SelfProofRecordStore(SelfProofRecordStore.defaultFile(image)).records.single()
            assertEquals(id, proof.proofId)
            assertEquals(enin, proof.eninEnd)
            val windows = image.resolve("canonical-observations-v1").listFiles().orEmpty().filter { it.extension == "cose" }
            assertTrue(windows.single().name.startsWith(draft.windowId + "--"), "lost or duplicated window after write $index")
            val aggregate = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(image))
            assertEquals(if (index == 0) 3 else 4, aggregate.snapshot(id)?.observationCount)
            assertTrue(checkpoints(image).proofIds().isEmpty())
            restored.dispose()
        }
    }

    @Test
    fun explicitStopBacksUpBeforeReturningEvenIfExpiryIsWaitingForDetections() = runTest {
        for (alreadyExpiring in listOf(false, true)) {
            val directory = temporaryDirectory()
            val engine = FakeEventJoinEngine()
            val registry = FakeNearbyEventRegistry()
            var now = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
            val crypto = FakeSensingCryptography()
            val live = coordinator(directory, engine, registry, crypto, clock = { now })
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(7, "peer-$it", "peer-$it") }
            val id = assertNotNull(live.currentProofId)
            now += 86_400_000L
            if (alreadyExpiring) live.reconcileRecordingPeriod()
            var backups = 0
            withFolderSync({ if (it == SessionCheckpointStore.defaultDirectory(directory)) backups++ }) {
                live.leaveEvent()
                assertEquals(3, checkpoints(directory).load(id)?.aggregate?.observationCount)
                live.leaveEvent()
                assertEquals(1, backups)
                if (alreadyExpiring) engine.emitDetection(8, "fourth", "fourth")
                runCurrent()
            }
            assertEquals(if (alreadyExpiring) 2 else 1, backups, "only a new detection needs another backup")
            val aggregate = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
            assertEquals(if (alreadyExpiring) 4 else 3, aggregate.snapshot(id)?.observationCount)
            assertEquals(1, crypto.calls.count { it is FakeSensingCryptography.Call.SignSelfProof })
            assertTrue(checkpoints(directory).proofIds().isEmpty())
            live.dispose()
        }
    }

    @Test
    fun finalWindowDoesNotAskAgainAfterARefusalOrClearTheNextJoinsAnswer() = runTest {
        for (nextJoin in listOf(false, true)) {
            val directory = temporaryDirectory()
            val engine = FakeEventJoinEngine()
            val registry = FakeNearbyEventRegistry()
            val owner = WindowObservationRuntimeOwner(sendingEnabled = true)
            val live = coordinator(directory, engine, registry, signer(), owner = owner)
            val sending = assertNotNull(live.reportSending)
            try {
                sending.answerAtJoin(allows = false)
                joinPromotedVectorEvent(live, engine, registry)
                repeat(3) {
                    engine.emitDetection(NearbyEventPromotionFixture.ENIN, "01" + "11".repeat(16),
                        "peer-$it", "01" + "10".repeat(16))
                }
                live.leaveEvent()
                // A second answer can arrive before the old close has run.
                if (nextJoin) sending.answerAtJoin(allows = false)
                runCurrent()
                assertEquals(1, directory.resolve("canonical-observations-v1").listFiles().orEmpty().size)
                assertFalse(sending.choice.value.isAsking, "the delayed close belongs to the refused session")
                if (nextJoin) joinPromotedVectorEvent(live, engine, registry)
                live.drainPendingSubmissionsOnForeground()
                runCurrent()
                assertEquals(!nextJoin, sending.choice.value.isAsking, "only the next session's answer applies now")
            } finally {
                live.dispose()
            }
        }
    }

    @Test
    fun joinReturnsWhileRecoveryStillOwnsTheWindowAndStartsOnlyAfterwards() = runTest {
        val directory = temporaryDirectory()
        val empty = assertNotNull(createWindowObservationDraft(
            "00112233-4455-6677-8899-aabbccddeeff", 7, "event", "21".repeat(32),
            "22".repeat(32), "ab".repeat(32), "01" + "10".repeat(16), "02" + "33".repeat(32),
        ).draft)
        val draft = assertNotNull(addWindowObservationDraftRpid(empty, "01" + "11".repeat(16)).draft)
        WindowObservationDraftStore(WindowObservationDraftStore.defaultFile(directory)).persist(draft)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val crypto = object : FakeSensingCryptography() {
            override fun eventSigningPublicKey(eventCode: String): ByteArray {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS))
                return super.eventSigningPublicKey(eventCode)
            }
        }
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        val live = coordinator(directory, engine, registry, crypto, Dispatchers.IO)
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            promoteVectorCandidate(engine, registry)
            watchdog.schedule({ release.countDown() }, 3, TimeUnit.SECONDS)
            live.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
            runCurrent()
            assertEquals(1L, release.count, "joining waited for the recovery lock")
            assertEquals(0, engine.joinEventCalls)
            release.countDown()
            waitFor { engine.joinEventCalls == 1 }
            assertIs<EventJoinUiState.Sensing>(live.state.value)
            assertNull(live.currentProofId)
            val closed = ClosedUnsignedWindowStore(ClosedUnsignedWindowStore.defaultDirectory(directory))
            val recovered = closed.loadAll().single().draft
            assertEquals(draft.windowId, recovered.windowId)
            assertEquals(draft.observedRpidAt(0), recovered.observedRpidAt(0))
        } finally {
            release.countDown()
            watchdog.shutdownNow()
            live.dispose()
        }
    }

    @Test
    fun anotherJoinCanRecordWhileThePreviousProofIsSigningEvenAcrossProcessDeath() = runTest {
        val directory = temporaryDirectory()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val crypto = object : FakeSensingCryptography() {
            override fun signSelfProof(
                eventIdHash: ByteArray, eventSigningPublicKey: ByteArray, eninStart: Long, eninEnd: Long,
            ): SensingRecoverableSignature? {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS))
                return super.signSelfProof(eventIdHash, eventSigningPublicKey, eninStart, eninEnd)
            }
        }
        val live = coordinator(directory, engine, registry, crypto, Dispatchers.IO)
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        try {
            joinPromotedVectorEvent(live, engine, registry)
            waitFor { engine.joinEventCalls == 1 }
            engine.emitDetection(7, "aa", "first")
            engine.emitDetection(7, "bb", "second")
            engine.emitDetection(7, "cc", "third")
            val old = assertNotNull(live.currentProofId)
            watchdog.schedule({ release.countDown() }, 8, TimeUnit.SECONDS)
            live.leaveEvent()
            runCurrent()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val overlapping = coordinator(directory)
            overlapping.drainPendingSubmissionsOnForeground()
            runCurrent()
            assertTrue(SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.isEmpty())
            overlapping.dispose()
            joinPromotedVectorEvent(live, engine, registry)
            waitFor { engine.joinEventCalls == 2 }
            assertNull(live.currentProofId)
            engine.emitDetection(8, "dd", "fourth")
            engine.emitDetection(8, "ee", "fifth")
            engine.emitDetection(8, "ff", "sixth")
            val next = assertNotNull(live.currentProofId)
            assertTrue(next != old)
            live.checkpointSession()
            assertEquals(1L, release.count, "new recording had to wait for the previous signature")
            val image = copyOfDisk(directory)
            release.countDown()
            waitFor { old !in ProcessSessionCheckpointProofs }
            val proofs = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records
            assertEquals(old, proofs.single().proofId)
            assertEquals(next, live.currentProofId)
            assertEquals(listOf(next), checkpoints(directory).proofIds())
            live.dispose()
            waitFor { next !in ProcessSessionCheckpointProofs }

            val restored = coordinator(image)
            restored.drainPendingSubmissionsOnForeground()
            runCurrent()
            val recovered = SelfProofRecordStore(SelfProofRecordStore.defaultFile(image)).records
            assertEquals(mapOf(old to 7L, next to 8L), recovered.associate { it.proofId to it.eninEnd })
            val snapshots = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(image))
            for (id in listOf(old, next)) assertEquals(3, snapshots.snapshot(id)?.observationCount)
            assertTrue(checkpoints(image).proofIds().isEmpty())
            restored.dispose()
        } finally {
            release.countDown()
            watchdog.shutdownNow()
            live.dispose()
        }
    }

    private fun TestScope.waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            runCurrent()
            Thread.sleep(5)
        }
        assertTrue(condition())
    }

    private fun signer() = object : FakeSensingCryptography(
        eventSigningPublicKeyResult =
            "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798".fixtureHexBytes(),
    ) {
        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private fun temporaryDirectory() = Files.createTempDirectory("event-join-main").toFile()
    private fun copyOfDisk(source: File) = temporaryDirectory().also { check(source.copyRecursively(it)) }
    private fun checkpoints(directory: File) = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))

    private fun TestScope.coordinator(
        directory: File,
        engine: FakeEventJoinEngine = FakeEventJoinEngine(),
        registry: FakeNearbyEventRegistry = FakeNearbyEventRegistry(),
        crypto: FakeSensingCryptography = FakeSensingCryptography(),
        dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        owner: WindowObservationRuntimeOwner = WindowObservationRuntimeOwner(),
        clock: () -> Long = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS },
    ) = EventJoinCoordinator(
        engine = engine,
        nowEpochMillis = clock,
        coroutineScope = backgroundScope,
        nearbyRegistry = registry,
        sensingCryptography = crypto,
        selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
        bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
        ledgerFilesDir = directory,
        windowObservationRuntimeOwner = owner,
        sigilPresenceStore = SigilPresenceStore(SigilPresenceStore.defaultFile(directory)),
        checkpointDispatcher = dispatcher,
        checkpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
    ).also { wireProofRecording(it, ProofRecordingBridge(ProofRecordStore(ProofRecordStore.defaultFile(directory)))) }
}
