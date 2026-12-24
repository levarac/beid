package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.wireProofRecording
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * beid#1114: the event record is tried again after a failed write, at the
 * next change of its number of people and at the session end.
 *
 * Every test drives the production wiring from the Bluetooth callback. A
 * folder in the place of the record file makes the real write fail.
 * Robolectric is here only for the system log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ProofRecordWriteFailureTest {
    private val recordFile = newTempRecordFile("proof-records")
    private val store = ProofRecordStore(recordFile)
    private val engine = FakeEventJoinEngine()
    private val registry = FakeNearbyEventRegistry()
    private var savedBytes: ByteArray? = null
    private var clockReads = 0

    @Test
    fun aFailedFirstWriteIsMadeUpForAtTheNextChangeOfTheNumberOfPeople() = runTest {
        val coordinator = recordingCoordinator()

        blockWrites()
        startRecording()
        assertTrue(store.records.isEmpty(), "the first write must have failed")
        assertIs<ScanPhase.Recording>(coordinator.phase())
        unblockWrites()
        detect(4)

        val saved = ProofRecordStore(recordFile).records.single()
        assertEquals(coordinator.currentProofId, saved.id)
        assertEquals(coordinator.peersVerified(), saved.peersVerified)
        assertEquals(COLLECTED_AT, saved.createdAt, "the record keeps the time of its collection")

        detect(5)
        assertEquals(coordinator.peersVerified(), ProofRecordStore(recordFile).records.single().peersVerified)
    }

    /** beid#1164: the record is then in the file and in the store, although its save has failed. */
    @Test
    fun aRecordWhoseFolderCouldNotBeWrittenIsNotAddedASecondTime() {
        val bridge = ProofRecordingBridge(store)
        val proofId = UUID.randomUUID()
        withFolderSync({ if (it == recordFile.parentFile) throw IOException("folder not written") }) {
            bridge.onProofCollected(proofId, ScanEventSession("event"), peersVerified = 3)
        }

        bridge.onPeersVerifiedChanged(proofId, 4)

        assertEquals(4, ProofRecordStore(recordFile).records.single().peersVerified)
    }

    @Test
    fun aRecordingWhoseEveryRecordWriteFailsStillEndsAndTheNextOneIsSaved() = runTest {
        val coordinator = recordingCoordinator()

        val writes = FailedWriteCount(store.serialization).also { store.serialization = it }
        blockWrites()
        startRecording()
        assertEquals(1, writes.failed, "the first save")
        detect(4)
        assertEquals(2, writes.failed, "again at the change of the number of people")
        assertIs<ScanPhase.Recording>(coordinator.phase())
        coordinator.leaveEvent()

        // The last retry, then the self-proof step rebuilding the missing record.
        assertEquals(4, writes.failed, "again at the session end")
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertTrue(store.records.isEmpty())
        assertEquals(1, warnings().size, "one warning for the whole session")

        unblockWrites()
        joinPromotedVectorEvent(coordinator, engine, registry)
        startRecording()
        assertEquals(coordinator.currentProofId, store.records.single().id, "the lost record must not come back")
    }

    @Test
    fun aFailedFirstWriteIsMadeUpForAtTheSessionEnd() = runTest {
        val coordinator = recordingCoordinator()

        blockWrites()
        startRecording()
        val peers = coordinator.peersVerified()
        unblockWrites()
        coordinator.leaveEvent()

        val saved = ProofRecordStore(recordFile).records.single()
        assertEquals(peers, saved.peersVerified)
        assertEquals(COLLECTED_AT, saved.createdAt, "not the time of the self-proof")
        assertTrue(saved.hasSelfProof)
    }

    @Test
    fun aFailedLaterUpdateIsMadeUpForAtTheSessionEnd() = runTest {
        val coordinator = recordingCoordinator()
        startRecording()
        val peersAtStart = coordinator.peersVerified()

        blockWrites()
        detect(4)
        val newest = coordinator.peersVerified()
        assertEquals(peersAtStart + 1, newest)
        assertEquals(peersAtStart, store.records.single().peersVerified, "the update must have failed")
        unblockWrites()
        coordinator.leaveEvent()

        assertEquals(newest, ProofRecordStore(recordFile).records.single().peersVerified)
    }

    @Test
    fun aRecordThatFailsForTheFirstTimeAtTheSessionEndIsLogged() = runTest {
        val coordinator = recordingCoordinator()
        startRecording()
        detect(4)
        assertEquals(emptyList(), warnings())

        blockWrites()
        coordinator.leaveEvent()

        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertEquals(false, store.records.single().hasSelfProof, "only the signature update must have failed")
        assertTrue("kind=event_record" in warnings().single())
    }

    @Test
    fun aFailedSignatureUpdateDuringTheRecordingDoesNotLeaveTheBridge() {
        val bridge = ProofRecordingBridge(store)
        val proofId = UUID.randomUUID()
        bridge.onProofCollected(proofId, ScanEventSession("event"), peersVerified = 3)

        blockWrites()
        bridge.onProofSignatureStateChanged(proofId, hasSelfProof = false, hasBinding = true)

        assertEquals(false, store.records.single().hasBinding)
    }

    private fun TestScope.recordingCoordinator(): EventJoinCoordinator {
        val coordinator = EventJoinCoordinator(
            engine = engine,
            nearbyRegistry = registry,
            nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS },
            coroutineScope = backgroundScope,
            sensingCryptography = FakeSensingCryptography(),
            selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("self-proofs")),
            bindingRecordStore = BindingRecordStore(newTempRecordFile("binding-records")),
        )
        wireProofRecording(
            coordinator,
            ProofRecordingBridge(store, now = { COLLECTED_AT.plusSeconds(60L * clockReads++) }),
        )
        joinPromotedVectorEvent(coordinator, engine, registry)
        return coordinator
    }

    private fun startRecording() = (1..3).forEach(::detect)

    private fun detect(device: Int) =
        engine.emitDetection(enin = device.toLong(), rpid = "peer-$device", detectedDisplayId = "device-$device")

    private fun EventJoinCoordinator.phase(): ScanPhase = assertIs<EventJoinUiState.Sensing>(state.value).phase

    private fun EventJoinCoordinator.peersVerified(): Int = assertIs<ScanPhase.Recording>(phase()).peersVerified

    private fun warnings(): List<String> = ShadowLog.getLogsForTag("BeidRecordWrites").map { it.msg }

    private fun blockWrites() {
        savedBytes = if (recordFile.exists()) recordFile.readBytes().also { check(recordFile.delete()) } else null
        check(recordFile.mkdir())
        File(recordFile, "occupied").writeText("force atomic replacement failure")
    }

    private fun unblockWrites() {
        check(recordFile.deleteRecursively())
        savedBytes?.let(recordFile::writeBytes)
    }

    /** Counts the store calls that fail. A call takes this lock again inside itself, and counts once. */
    private class FailedWriteCount(private val production: StoreWriteSerialization) : StoreWriteSerialization {
        var failed = 0
        private var depth = 0

        override fun <T> serialized(action: () -> T): T {
            depth++
            return try {
                production.serialized(action)
            } catch (error: IOException) {
                if (depth == 1) failed++
                throw error
            } finally {
                depth--
            }
        }
    }

    private companion object {
        val COLLECTED_AT: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
