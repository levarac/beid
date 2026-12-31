package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.wireProofRecording
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Written by another app version: left in place until repaired, never moved aside. */
private const val UNREADABLE_CHECKPOINT = """{"schemaVersion":99,"records":[]}"""

@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinCoordinatorSessionCheckpointTest {
    @Test
    fun recoveryRaisesAnIncompleteDeviceCountWithoutReducingANewerCount() = runTest {
        for ((saved, expected) in listOf(1 to 3, 4 to 4)) {
            val directory = Files.createTempDirectory("checkpoint-devices").toFile()
            val first = recording(directory)
            runCurrent()
            val file = ProofRecordStore.defaultFile(directory)
            val id = assertNotNull(first.currentProofId)
            ProcessSessionCheckpointRuntimeOwner.proofRecordStore(file).updatePeersVerified(id, saved)
            assertEquals(saved, ProofRecordStore(file).records.single().peersVerified)
            simulateCheckpointProcessDeath(directory)

            coordinator(directory).drainPendingSubmissionsOnForeground()
            runCurrent()

            assertEquals(expected, ProofRecordStore(file).records.single().peersVerified)
            assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
        }
    }

    @Test
    fun recordingCheckpointRecoversTheSameRecordAndFinalizesOnlyOnce() = runTest {
        val directory = Files.createTempDirectory("session-checkpoint").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val first = coordinator(directory, engine, registry)
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(first, ProofRecordingBridge(records))
        joinPromotedVectorEvent(first, engine, registry)
        engine.emitDetection(enin = 7, rpid = "aa", detectedDisplayId = "device-1")
        engine.emitDetection(enin = 7, rpid = "bb", detectedDisplayId = "device-2")
        engine.emitDetection(enin = 7, rpid = "cc", detectedDisplayId = "device-3")
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertIs<ScanPhase.Recording>((first.state.value as EventJoinUiState.Sensing).phase)
        val proofId = records.records.single().id
        assertTrue(SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.isEmpty())

        // No leave/dispose: the process disappeared after its recording checkpoint.
        engine.onEvent = null
        simulateCheckpointProcessDeath(directory)
        val recovered = coordinator(directory)
        val reloadedRecords = ProcessSessionCheckpointRuntimeOwner.proofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(recovered, ProofRecordingBridge(reloadedRecords))
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()

        val selfProof = assertNotNull(
            SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records.singleOrNull(),
            "a new coordinator must recover the checkpoint without graceful teardown",
        )
        assertEquals(proofId, selfProof.proofId)
        assertEquals(NearbyEventPromotionFixture.EVENT_ID_HEX, selfProof.eventCode)
        assertEquals(7L, selfProof.eninStart)
        assertEquals(7L, selfProof.eninEnd)
        assertTrue(reloadedRecords.records.single().hasSelfProof)
        val aggregate = SessionAggregateSnapshotStore(
            SessionAggregateSnapshotStore.defaultFile(directory),
        ).snapshot(proofId)
        assertEquals(3, aggregate?.observationCount)
        assertEquals(3, aggregate?.deviceCount)
        assertEquals(1, aggregate?.windowCount)

        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.leaveEvent()
        recovered.dispose()
        val relaunched = coordinator(directory)
        relaunched.drainPendingSubmissionsOnForeground()
        runCurrent()
        relaunched.leaveEvent()
        relaunched.dispose()
        assertEquals(listOf(selfProof), SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)).records)
        assertEquals(1, ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.size)
        assertEquals(1, SessionAggregateSnapshotStore(
            SessionAggregateSnapshotStore.defaultFile(directory),
        ).records.size)
    }

    /** beid#1115: the time of the relaunch must not become the time of the event. */
    @Test
    fun aRecordRebuiltFromALeftOverCheckpointIsDatedWithTheStartOfItsFirstWindow() = runTest {
        val directory = Files.createTempDirectory("session-checkpoint-date").toFile()
        val recordFile = ProofRecordStore.defaultFile(directory)
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        // Not wired to a record store, so the record of this session is never saved.
        val first = coordinator(directory, engine, registry)
        joinPromotedVectorEvent(first, engine, registry)
        val firstWindow = NearbyEventPromotionFixture.ENIN
        engine.emitDetection(enin = firstWindow, rpid = "aa", detectedDisplayId = "device-1")
        engine.emitDetection(enin = firstWindow, rpid = "bb", detectedDisplayId = "device-2")
        engine.emitDetection(enin = firstWindow, rpid = "cc", detectedDisplayId = "device-3")
        engine.emitDetection(enin = firstWindow + 1, rpid = "dd", detectedDisplayId = "device-4")
        val proofId = assertNotNull(first.currentProofId)
        first.checkpointSession()
        engine.onEvent = null
        simulateCheckpointProcessDeath(directory)
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        assertEquals(listOf(proofId), checkpoints.proofIds())
        assertTrue(!recordFile.exists(), "the checkpoint must be the only trace of the session")

        // The relaunch is one day later, so its time cannot pass for the event's.
        val recovered = coordinator(directory, clockOffsetMillis = 86_400_000L)
        wireProofRecording(recovered, ProofRecordingBridge(ProofRecordStore(recordFile)))
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()

        val record = ProofRecordStore(recordFile).records.single()
        assertEquals(proofId, record.id)
        // Window 6,000,000 of 300 seconds each since 1970.
        assertEquals(Instant.parse("2027-01-15T08:00:00Z"), record.createdAt)
        assertNotEquals(selfProofs(directory).records.single().signedAt, record.createdAt)
        assertTrue(record.hasSelfProof)
        assertTrue(checkpoints.proofIds().isEmpty(), "the checkpoint is removed once the record is saved")
        recovered.dispose()
    }

    @Test
    fun foregroundDoesNotSealRecordingAndCheckpointsKeepTheLatestEvidence() = runTest {
        val directory = Files.createTempDirectory("active-checkpoint").toFile()
        val engine = FakeEventJoinEngine()
        val first = recording(directory, engine)
        first.checkpointSession()
        first.drainPendingSubmissionsOnForeground()
        runCurrent()
        assertIs<ScanPhase.Recording>((first.state.value as EventJoinUiState.Sensing).phase)
        assertTrue(selfProofs(directory).records.isEmpty())

        engine.emitDetection(enin = 8, rpid = "dd", detectedDisplayId = "device-4")
        engine.emitDetection(enin = 8, rpid = "dd", detectedDisplayId = "device-4")
        first.checkpointSession()
        engine.onEvent = null
        simulateCheckpointProcessDeath(directory)
        val recovered = coordinator(directory)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        val record = selfProofs(directory).records.single()
        assertEquals(7L, record.eninStart)
        assertEquals(8L, record.eninEnd)
        val aggregate = snapshots(directory).snapshot(record.proofId)
        assertEquals(5, aggregate?.observationCount, "preserve every shared observation, including repeated detections")
        assertEquals(4, aggregate?.deviceCount)
        assertEquals(2, aggregate?.windowCount)
        recovered.dispose()
    }

    @Test
    fun staleCheckpointAfterGracefulFinalizationDoesNotSignAgainOrReplaceTheFinalAggregate() = runTest {
        val directory = Files.createTempDirectory("stale-checkpoint").toFile()
        val engine = FakeEventJoinEngine()
        val first = recording(directory, engine)
        val checkpointFile = SessionCheckpointStore.defaultDirectory(directory).listFiles()!!.single()
        val earlierCheckpoint = checkpointFile.readBytes()
        engine.emitDetection(enin = 8, rpid = "dd", detectedDisplayId = "device-4")
        first.dispose()
        runCurrent()
        val record = selfProofs(directory).records.single()
        assertEquals(8L, record.eninEnd)

        // Model a crash between final-artifact persistence and checkpoint removal.
        checkpointFile.writeBytes(earlierCheckpoint)
        val cryptography = FakeSensingCryptography()
        val recovered = coordinator(directory, cryptography = cryptography)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        assertEquals(listOf(record), selfProofs(directory).records)
        assertTrue(cryptography.calls.none { it is FakeSensingCryptography.Call.SignSelfProof })
        assertEquals(4, snapshots(directory).snapshot(record.proofId)?.observationCount)
        assertEquals(listOf(record.proofId), SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds(),
            "a conflicting aggregate must retain recovery input")
    }

    @Test
    fun finishedUnsignedRecordKeepsItsAggregateAndCheckpointForSignatureRetry() = runTest {
        val directory = Files.createTempDirectory("unsigned-finished-aggregate").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val first = coordinator(directory, engine, registry, FakeSensingCryptography(selfProofSignatureResult = null))
        val records = ProofRecordStore(ProofRecordStore.defaultFile(directory))
        wireProofRecording(first, ProofRecordingBridge(records))
        joinPromotedVectorEvent(first, engine, registry)
        repeat(3) { engine.emitDetection(enin = 7, rpid = "peer-$it", detectedDisplayId = "device-$it") }
        val proofId = records.records.single().id

        first.leaveEvent()
        runCurrent()
        first.dispose()
        assertTrue(selfProofs(directory).records.isEmpty())
        assertEquals(listOf(proofId), SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds())
        val aggregate = assertNotNull(snapshots(directory).snapshot(proofId), "finished metrics must not depend on signing")
        assertEquals(3, aggregate.observationCount)
        assertEquals(3, aggregate.deviceCount)
        assertEquals(1, aggregate.windowCount)

        val recovered = coordinator(directory)
        wireProofRecording(recovered, ProofRecordingBridge(ProofRecordStore(ProofRecordStore.defaultFile(directory))))
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        assertEquals(proofId, selfProofs(directory).records.single().proofId)
        assertEquals(1, ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.size)
        assertEquals(3, snapshots(directory).snapshot(proofId)?.observationCount)
        assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
    }

    @Test
    fun failedSignatureKeepsTheCheckpointForTheNextCoordinator() = runTest {
        val directory = Files.createTempDirectory("unsigned-checkpoint").toFile()
        recording(directory)
        simulateCheckpointProcessDeath(directory)
        val unavailable = coordinator(directory, cryptography = FakeSensingCryptography(selfProofSignatureResult = null))
        unavailable.drainPendingSubmissionsOnForeground()
        runCurrent()
        unavailable.dispose()
        runCurrent()
        assertTrue(selfProofs(directory).records.isEmpty())
        assertEquals(1, SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().size)

        val recovered = coordinator(directory)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        val record = selfProofs(directory).records.single()
        assertEquals(3, snapshots(directory).snapshot(record.proofId)?.observationCount)
        assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
    }

    @Test
    fun failedAggregatePersistenceRetainsRecoveryInputWithoutDuplicatingTheSignedRecord() = runTest {
        val directory = Files.createTempDirectory("aggregate-checkpoint-retry").toFile()
        recording(directory)
        simulateCheckpointProcessDeath(directory)
        val aggregateFile = SessionAggregateSnapshotStore.defaultFile(directory)
        assertTrue(aggregateFile.mkdir(), "block the final aggregate store with a directory")
        val blocked = coordinator(directory)
        blocked.drainPendingSubmissionsOnForeground()
        runCurrent()
        blocked.dispose()
        runCurrent()
        val record = selfProofs(directory).records.single()
        assertEquals(1, SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().size)

        assertTrue(aggregateFile.delete())
        val cryptography = FakeSensingCryptography()
        val recovered = coordinator(directory, cryptography = cryptography)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        assertEquals(listOf(record), selfProofs(directory).records)
        assertTrue(cryptography.calls.none { it is FakeSensingCryptography.Call.SignSelfProof })
        assertEquals(3, snapshots(directory).snapshot(record.proofId)?.observationCount)
        assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
    }

    /** beid#1164: in the other order, a power loss could keep the deletion and lose the record. */
    @Test
    fun leavingDeletesTheCheckpointOnlyAfterTheRecordAndItsFolderAreWritten() = runTest {
        val directory = Files.createTempDirectory("checkpoint-folder-order").toFile()
        val live = recording(directory)
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        val seen = mutableListOf<Pair<Boolean, Boolean>>()

        withFolderSync({ folder ->
            if (folder == directory) {
                val record = ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.single()
                seen += record.hasSelfProof to checkpoints.proofIds().isNotEmpty()
            }
        }) {
            live.leaveEvent()
            runCurrent()
        }

        assertEquals(true to true, seen.firstOrNull { (signed, _) -> signed },
            "when the folder is written, the final record must be renamed and the checkpoint must still exist")
        assertTrue(checkpoints.proofIds().isEmpty())
        live.dispose()
    }

    @Test
    fun aRecordWhoseFolderCannotBeWrittenKeepsTheCheckpointAndTheNextLaunchLeavesOneRecord() = runTest {
        val directory = Files.createTempDirectory("checkpoint-folder-failure").toFile()
        val live = recording(directory)
        val checkpoints = SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory))
        val proofId = checkpoints.proofIds().single()

        // Everything before the signed record is written, so that its own failure is the only one.
        withFolderSync({
            if (it == directory && ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.single().hasSelfProof) {
                throw IOException("folder not written")
            }
        }) {
            live.leaveEvent()
            runCurrent()
        }
        live.dispose()
        assertTrue(ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.single().hasSelfProof, "the renamed file stays")
        val saved = selfProofs(directory).records.single()
        assertEquals(listOf(proofId), checkpoints.proofIds())

        // Storage objects of its own, as after a real relaunch.
        val cryptography = FakeSensingCryptography()
        val relaunched = coordinator(
            directory, cryptography = cryptography, checkpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
        )
        relaunched.drainPendingSubmissionsOnForeground()
        runCurrent()
        relaunched.dispose()
        assertEquals(listOf(saved), selfProofs(directory).records)
        assertTrue(cryptography.calls.none { it is FakeSensingCryptography.Call.SignSelfProof })
        val record = ProofRecordStore(ProofRecordStore.defaultFile(directory)).records.single()
        assertEquals(proofId, record.id)
        assertTrue(record.hasSelfProof)
        assertEquals(3, snapshots(directory).snapshot(proofId)?.observationCount)
        assertTrue(checkpoints.proofIds().isEmpty())
    }

    @Test
    fun unreadableCheckpointIsPreservedAndCanBeRetriedAfterRepair() = runTest {
        val directory = Files.createTempDirectory("corrupt-session-checkpoint").toFile()
        recording(directory)
        simulateCheckpointProcessDeath(directory)
        val file = SessionCheckpointStore.defaultDirectory(directory).listFiles()!!.single()
        val valid = file.readBytes()
        file.writeText(UNREADABLE_CHECKPOINT)
        val recovered = coordinator(directory)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        assertEquals(UNREADABLE_CHECKPOINT, file.readText())
        assertTrue(selfProofs(directory).records.isEmpty())

        file.writeBytes(valid)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        val record = selfProofs(directory).records.single()
        assertEquals(3, snapshots(directory).snapshot(record.proofId)?.observationCount)
        assertTrue(!file.exists())
    }

    @Test
    fun aSessionThatNeverReachedRecordingHasNoCheckpointToRecover() = runTest {
        val directory = Files.createTempDirectory("unconfirmed-checkpoint").toFile()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val first = coordinator(directory, engine, registry, eventConfirmThreshold = 3)
        joinPromotedVectorEvent(first, engine, registry)
        engine.emitDetection(enin = 7, rpid = "aa", detectedDisplayId = "device-1")
        assertIs<ScanPhase.EventFound>(assertIs<EventJoinUiState.Sensing>(first.state.value).phase)
        first.checkpointSession()
        first.dispose()
        val recovered = coordinator(directory)
        recovered.drainPendingSubmissionsOnForeground()
        runCurrent()
        recovered.dispose()
        assertTrue(selfProofs(directory).records.isEmpty())
        assertTrue(snapshots(directory).records.isEmpty())
        assertTrue(SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds().isEmpty())
    }

    private fun TestScope.recording(directory: File, engine: FakeEventJoinEngine = FakeEventJoinEngine()): EventJoinCoordinator {
        val registry = FakeNearbyEventRegistry()
        val first = coordinator(directory, engine, registry)
        wireProofRecording(first, ProofRecordingBridge(ProofRecordStore(ProofRecordStore.defaultFile(directory))))
        joinPromotedVectorEvent(first, engine, registry)
        engine.emitDetection(enin = 7, rpid = "aa", detectedDisplayId = "device-1")
        engine.emitDetection(enin = 7, rpid = "bb", detectedDisplayId = "device-2")
        engine.emitDetection(enin = 7, rpid = "cc", detectedDisplayId = "device-3")
        assertIs<ScanPhase.Recording>((first.state.value as EventJoinUiState.Sensing).phase)
        first.checkpointSession()
        return first
    }

    private fun selfProofs(directory: File) = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory))
    private fun snapshots(directory: File) = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(directory))

    private fun TestScope.coordinator(
        directory: File,
        engine: FakeEventJoinEngine = FakeEventJoinEngine(),
        registry: FakeNearbyEventRegistry = FakeNearbyEventRegistry(),
        cryptography: FakeSensingCryptography = FakeSensingCryptography(),
        clockOffsetMillis: Long = 0L,
        checkpointRuntimeOwner: SessionCheckpointRuntimeOwner = ProcessSessionCheckpointRuntimeOwner,
        eventConfirmThreshold: Int = BeidConfig.eventConfirmThreshold,
    ) = EventJoinCoordinator(
        engine = engine,
        nowEpochMillis = {
            NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + clockOffsetMillis + testScheduler.currentTime
        },
        coroutineScope = backgroundScope,
        nearbyRegistry = registry,
        sensingCryptography = cryptography,
        selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
        bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
        ledgerFilesDir = directory,
        checkpointDispatcher = StandardTestDispatcher(testScheduler),
        checkpointRuntimeOwner = checkpointRuntimeOwner,
        eventConfirmThreshold = eventConfirmThreshold,
    )
}

/** Process death destroys live ownership as well as the old Activity instance. */
internal fun simulateCheckpointProcessDeath(directory: File) {
    SessionCheckpointStore(SessionCheckpointStore.defaultDirectory(directory)).proofIds()
        .forEach(ProcessSessionCheckpointProofs::remove)
}
