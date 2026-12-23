package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.wireProofRecording
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A file another app version wrote: left in place, never moved aside or overwritten. */
private const val FROM_ANOTHER_VERSION = """{"schemaVersion":99,"records":[]}"""

@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinCoordinatorCheckpointInvariantsTest {
    @Test
    fun finalizationReplacesTheProofRecordFileOnce() = proofRecordWriteCount(missingRow = false)

    @Test
    fun recoveryOfAMissingRowReplacesTheProofRecordFileOnce() = proofRecordWriteCount(missingRow = true)

    private fun proofRecordWriteCount(missingRow: Boolean) = runTest {
        val directory = Files.createTempDirectory("checkpoint-proof-write-count").toFile()
        val moves = java.util.concurrent.atomic.AtomicInteger()
        val file = object : File(ProofRecordStore.defaultFile(directory).path) {
            override fun toPath(): java.nio.file.Path {
                moves.incrementAndGet()
                return super.toPath()
            }
        }
        val owner = SessionCheckpointRuntimeOwner()
        val records = ProofRecordStore(file)
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry, checkpointRuntimeOwner = owner)
        wireProofRecording(live, ProofRecordingBridge(records))
        try {
            if (missingRow) {
                val runtime = AggregationRuntime()
                runtime.recordObservation(7, "peer", "device")
                val checkpoint = org.levarac.beid.persistence.SessionCheckpoint(
                    java.util.UUID(0, 1), "event", 7, 7, runtime.snapshotAggregate()())
                SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).persist(checkpoint)
                moves.set(0)
                live.drainPendingSubmissionsOnForeground()
                runCurrent()
            } else {
                joinPromotedVectorEvent(live, engine, registry)
                repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
                moves.set(0)
                live.leaveEvent()
            }
            assertEquals(1, moves.get(), "signature persistence must replace the proof-record file once")
            assertTrue(records.recordsFlow.value.single().hasSelfProof)
            assertTrue(ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.single().hasSelfProof)
            assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
        } finally {
            live.dispose()
        }
    }

    @Test
    fun overlappingRecoveryPreservesNewProofRowsAndPeerUpdates() = runTest {
        val directory = Files.createTempDirectory("checkpoint-shared-proof-rows").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry, FakeSensingCryptography(selfProofSignatureResult = null))
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        val bridge = ProofRecordingBridge(records)
        wireProofRecording(live, bridge)
        joinPromotedVectorEvent(live, engine, registry)
        repeat(3) { engine.emitDetection(enin = 7, rpid = "old-$it", detectedDisplayId = "old-$it") }
        val oldId = records.records.single().id
        live.leaveEvent()

        // A second Activity loads its collection before the first Activity's next writes.
        val recovery = coordinator(directory)
        wireProofRecording(recovery, ProofRecordingBridge(ProofRecordStore(ProofRecordStore.defaultFile(directory))))
        try {
            bridge.onPeersVerifiedChanged(oldId, 17)
            joinPromotedVectorEvent(live, engine, registry)
            repeat(4) { engine.emitDetection(enin = 8, rpid = "new-$it", detectedDisplayId = "new-$it") }
            val newId = records.records.single { it.id != oldId }.id
            bridge.onPeersVerifiedChanged(newId, 23)
            recovery.drainPendingSubmissionsOnForeground()
            runCurrent()

            val durable = ProofRecordStore(ProofRecordStore.defaultFile(directory))
            assertEquals(setOf(oldId, newId), durable.records.map { it.id }.toSet(),
                "recovery must not rewrite a stale collection over a newer proof")
            assertEquals(17, durable.recordForId(oldId)?.peersVerified)
            assertEquals(23, durable.recordForId(newId)?.peersVerified)
            assertTrue(durable.recordForId(oldId)?.hasSelfProof == true)
        } finally {
            live.dispose()
            recovery.dispose()
        }
    }

    @Test
    fun damagedCheckpointIsMovedAsideAndANewOneIsStoredOnLeave() = damagedCheckpointIsMovedAside(false)

    @Test
    fun damagedCheckpointIsMovedAsideAndANewOneIsStoredOnDispose() = damagedCheckpointIsMovedAside(true)

    /**
     * The running session keeps its data in memory: the final flush moves the
     * damaged checkpoint aside and stores a new one. Signing fails here, so
     * finalization leaves that new checkpoint in place, and a second process
     * owner restores the session from it alone, which proves it was stored.
     */
    private fun damagedCheckpointIsMovedAside(dispose: Boolean) = runTest {
        val damaged = "corrupt checkpoint"
        val directory = Files.createTempDirectory("checkpoint-damaged-live").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry, FakeSensingCryptography(selfProofSignatureResult = null))
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(live, ProofRecordingBridge(records))
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        val recovered = try {
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
            live.checkpointSession()
            val proofId = checkpoints.proofIds().single()
            val file = File(SessionCheckpointStore.defaultDirectory(directory), "$proofId.json")
            file.writeText(damaged)
            engine.emitDetection(enin = 9, rpid = "last", detectedDisplayId = "last")
            if (dispose) live.dispose() else live.leaveEvent()

            val kept = SessionCheckpointStore.defaultDirectory(directory).listFiles().orEmpty()
                .filter { it.name.startsWith("$proofId.json.corrupt-") }
            assertEquals(damaged, kept.single().readText(), "the damaged checkpoint must be kept under another name")
            assertEquals(listOf(proofId), checkpoints.proofIds(), "the new checkpoint must be stored and retained")
            val stored = assertNotNull(checkpoints.load(proofId))
            assertEquals(9L, stored.eninEnd)
            assertEquals(4, stored.aggregate.observationCount)
            assertTrue(SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.isEmpty())

            // A second process owner has only the stored checkpoint to go on.
            coordinator(directory, checkpointRuntimeOwner = SessionCheckpointRuntimeOwner()).also {
                it.drainPendingSubmissionsOnForeground()
                runCurrent()
            }
        } finally {
            live.dispose()
        }
        try {
            val signed = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.single()
            assertEquals(7L, signed.eninStart)
            assertEquals(9L, signed.eninEnd)
            assertEquals(4, SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
                .snapshot(signed.proofId)?.observationCount)
            assertTrue(checkpoints.proofIds().isEmpty(), "restored and read back, so the checkpoint is removed")
        } finally {
            recovered.dispose()
        }
    }

    @Test
    fun unsupportedCheckpointFallsBackToMemoryOnLeave() =
        unreadableCheckpointFallsBackToMemory("""{"schemaVersion":99,"records":[]}""", false)

    @Test
    fun unsupportedCheckpointFallsBackToMemoryOnDispose() =
        unreadableCheckpointFallsBackToMemory("""{"schemaVersion":99,"records":[]}""", true)

    private fun unreadableCheckpointFallsBackToMemory(unreadable: String, dispose: Boolean) = runTest {
        val directory = Files.createTempDirectory("checkpoint-unreadable-live").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry)
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(live, ProofRecordingBridge(records))
        try {
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
            live.checkpointSession()
            val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
            val proofId = checkpoints.proofIds().single()
            val file = File(SessionCheckpointStore.defaultDirectory(directory), "$proofId.json")
            file.writeText(unreadable)
            engine.emitDetection(enin = 9, rpid = "last", detectedDisplayId = "last")
            if (dispose) live.dispose() else live.leaveEvent()
            assertEquals(unreadable, file.readText(), "unreadable recovery input must remain untouched")
            val signed = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.single()
            assertEquals(proofId, signed.proofId)
            assertEquals(7L, signed.eninStart)
            assertEquals(9L, signed.eninEnd)
            assertEquals(4, SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
                .snapshot(proofId)?.observationCount)
            assertTrue(records.recordsFlow.value.single().hasSelfProof)
        } finally {
            live.dispose()
        }
    }

    @Test
    fun overlappingCoordinatorsKeepBothFinalizedRecordsAndAggregates() = runTest {
        val directory = Files.createTempDirectory("checkpoint-shared-stores").toFile()
        val firstEngine = FakeEventJoinEngine()
        val secondEngine = FakeEventJoinEngine()
        val firstRegistry = FakeNearbyEventRegistry()
        val secondRegistry = FakeNearbyEventRegistry()
        val first = coordinator(directory, firstEngine, firstRegistry)
        val second = coordinator(directory, secondEngine, secondRegistry)
        try {
            joinPromotedVectorEvent(first, firstEngine, firstRegistry)
            repeat(3) { firstEngine.emitDetection(enin = 7, rpid = "first-$it", detectedDisplayId = "first-$it") }
            joinPromotedVectorEvent(second, secondEngine, secondRegistry)
            repeat(4) { secondEngine.emitDetection(enin = 8, rpid = "second-$it", detectedDisplayId = "second-$it") }
            first.checkpointSession()
            second.checkpointSession()
            val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
            val ids = checkpoints.proofIds().toSet()
            assertEquals(2, ids.size)
            first.leaveEvent()
            second.leaveEvent()
            assertEquals(ids, SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.map { it.proofId }.toSet())
            val snapshots = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
            assertEquals(ids, snapshots.records.map { it.proofId }.toSet())
            assertEquals(listOf(3, 4), ids.map { snapshots.snapshot(it)!!.observationCount }.sorted())
            assertTrue(checkpoints.proofIds().isEmpty())
        } finally {
            first.dispose()
            second.dispose()
        }
    }

    @Test
    fun suspendedSelfProofStoreStillPersistsAggregateAndRetainsCheckpointUntilReadBack() = runTest {
        val directory = Files.createTempDirectory("checkpoint-suspended-proof-store").toFile()
        val proofFile = SelfProofRecordStore.defaultFile(directory)
        proofFile.writeText(FROM_ANOTHER_VERSION)
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry)
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(live, ProofRecordingBridge(records))
        joinPromotedVectorEvent(live, engine, registry)
        repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
        live.checkpointSession()
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        val proofId = checkpoints.proofIds().single()
        live.leaveEvent()
        live.dispose()
        assertEquals(3, SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))
            .snapshot(proofId)?.observationCount, "aggregate persistence must precede the suspended self-proof store")
        assertEquals(FROM_ANOTHER_VERSION, proofFile.readText())
        assertTrue(SelfProofRecordStore(proofFile).records.isEmpty())
        assertEquals(listOf(proofId), checkpoints.proofIds(), "a no-op add is not a durable signed record")
        assertFalse(records.recordsFlow.value.single().hasSelfProof)

        assertTrue(proofFile.delete())
        val recovered = coordinator(directory, checkpointRuntimeOwner = SessionCheckpointRuntimeOwner())
        try {
            recovered.drainPendingSubmissionsOnForeground()
            runCurrent()
            assertEquals(proofId, SelfProofRecordStore(proofFile).records.single().proofId)
            assertTrue(checkpoints.proofIds().isEmpty(), "read-back plus a saved aggregate permits removal")
        } finally {
            recovered.dispose()
        }
    }

    @Test
    fun anotherCoordinatorSkipsALiveProofUntilItsOwnerAttemptsFinalization() = runTest {
        val directory = Files.createTempDirectory("checkpoint-live-owner").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry, FakeSensingCryptography(selfProofSignatureResult = null))
        joinPromotedVectorEvent(live, engine, registry)
        repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
        live.checkpointSession()
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        val proofId = checkpoints.proofIds().single()
        val cryptography = FakeSensingCryptography()
        val otherActivity = coordinator(directory, cryptography = cryptography)
        try {
            repeat(2) {
                otherActivity.drainPendingSubmissionsOnForeground()
                runCurrent()
            }
            assertTrue(cryptography.calls.isEmpty(), "another Activity must not sign a live proof")
            assertTrue(SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.isEmpty())
            assertEquals(listOf(proofId), checkpoints.proofIds())

            engine.emitDetection(enin = 8, rpid = "four", detectedDisplayId = "four")
            live.checkpointSession()
            assertEquals(8L, checkpoints.load(proofId)?.eninEnd, "the live session must continue")
            live.leaveEvent() // No signature: ownership must still end after this attempt.
            assertEquals(listOf(proofId), checkpoints.proofIds())
            otherActivity.drainPendingSubmissionsOnForeground()
            runCurrent()
            val record = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.single()
            assertEquals(proofId, record.proofId)
            assertEquals(7L, record.eninStart)
            assertEquals(8L, record.eninEnd)
            assertEquals(1, cryptography.calls.count { it is FakeSensingCryptography.Call.SignSelfProof })
            assertTrue(checkpoints.proofIds().isEmpty())
        } finally {
            live.dispose()
            otherActivity.dispose()
        }
    }

    @Test
    fun checkpointEncoderRejectsInvertedRangeWithoutReplacingDurableBytes() = runTest {
        val directory = Files.createTempDirectory("checkpoint-inverted-encoder").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry)
        try {
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
            live.checkpointSession()
            val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
            val proofId = checkpoints.proofIds().single()
            val durable = checkpoints.load(proofId)!!
            val file = File(SessionCheckpointStore.defaultDirectory(directory), "$proofId.json")
            val bytes = file.readBytes()
            assertFailsWith<IllegalArgumentException> {
                checkpoints.persist(durable.copy(eninEnd = 6))
            }
            assertTrue(bytes.contentEquals(file.readBytes()), "rejected ranges must leave durable bytes untouched")
            assertEquals(7L, checkpoints.load(proofId)?.eninEnd)
        } finally {
            live.dispose()
        }
    }

    @Test
    fun checkpointAndSignatureEndRemainAtTheMaximumObservedEnin() = runTest {
        val directory = Files.createTempDirectory("checkpoint-monotonic-range").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry)
        try {
            joinPromotedVectorEvent(live, engine, registry)
            repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "peer-$it") }
            live.checkpointSession()
            val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
            val proofId = checkpoints.proofIds().single()
            for (enin in listOf(9L, 6L, 8L)) {
                engine.emitDetection(enin = enin, rpid = "peer-$enin", detectedDisplayId = "peer-$enin")
                live.checkpointSession()
                val checkpoint = assertNotNull(runCatching { checkpoints.load(proofId) }.getOrNull(),
                    "every encoded checkpoint must remain loadable after backward observations")
                assertEquals(7L, checkpoint.eninStart)
                assertEquals(9L, checkpoint.eninEnd, "checkpoint range must not move backward")
            }
            live.leaveEvent()
            val record = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.single()
            assertEquals(7L, record.eninStart)
            assertEquals(9L, record.eninEnd)
            assertTrue(checkpoints.proofIds().isEmpty())
        } finally {
            live.dispose()
        }
    }

    private fun TestScope.coordinator(
        directory: File,
        engine: FakeEventJoinEngine = FakeEventJoinEngine(),
        registry: FakeNearbyEventRegistry = FakeNearbyEventRegistry(),
        cryptography: FakeSensingCryptography = FakeSensingCryptography(),
        checkpointRuntimeOwner: SessionCheckpointRuntimeOwner = ProcessSessionCheckpointRuntimeOwner,
    ) = EventJoinCoordinator(
        engine = engine,
        nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + testScheduler.currentTime },
        coroutineScope = backgroundScope,
        nearbyRegistry = registry,
        sensingCryptography = cryptography,
        selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
        bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
        ledgerFilesDir = directory,
        checkpointDispatcher = StandardTestDispatcher(testScheduler),
        checkpointRuntimeOwner = checkpointRuntimeOwner,
    )
}
