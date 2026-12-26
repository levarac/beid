package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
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
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.shared.report.createWindowObservationDraft
import org.levarac.beid.wireProofRecording

@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinMainThreadTest {
    @Test
    fun stopReturnsWithOnlyTheBackupWrittenAndEveryLaterWriteIsRecoverable() = runTest {
        val directory = temporaryDirectory()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val live = coordinator(directory, engine, registry)
        joinPromotedVectorEvent(live, engine, registry)
        engine.emitDetection(7, "aa", "first")
        engine.emitDetection(7, "bb", "second")
        engine.emitDetection(7, "cc", "third")
        val id = assertNotNull(live.currentProofId)
        live.checkpointSession()
        engine.emitDetection(8, "dd", "fourth")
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
        assertTrue(images.size >= 5, "backup, aggregate, self-proof and collection must all reach disk")
        assertTrue(checkpoints(directory).proofIds().isEmpty())
        images += copyOfDisk(directory)
        images.forEachIndexed { index, image ->
            val restored = coordinator(image)
            restored.drainPendingSubmissionsOnForeground()
            runCurrent()
            val row = ProofRecordStore(ProofRecordStore.defaultFile(image)).records.single()
            assertEquals(id, row.id)
            assertTrue(row.hasSelfProof)
            val proof = SelfProofRecordStore(SelfProofRecordStore.defaultFile(image)).records.single()
            assertEquals(id, proof.proofId)
            assertEquals(if (index == 0) 7L else 8L, proof.eninEnd)
            val aggregate = SessionAggregateSnapshotStore(SessionAggregateSnapshotStore.defaultFile(image))
            assertEquals(if (index == 0) 3 else 4, aggregate.snapshot(id)?.observationCount)
            assertTrue(checkpoints(image).proofIds().isEmpty())
            restored.dispose()
        }
    }

    @Test
    fun joinReturnsWhileRecoveryStillOwnsTheWindowAndStartsOnlyAfterwards() = runTest {
        val directory = temporaryDirectory()
        val draft = assertNotNull(createWindowObservationDraft(
            "00112233-4455-6677-8899-aabbccddeeff", 7, "event", "21".repeat(32),
            "22".repeat(32), "ab".repeat(32), "01" + "10".repeat(15), "02" + "33".repeat(32),
        ).draft)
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
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (engine.joinEventCalls == 0 && System.nanoTime() < deadline) {
                runCurrent()
                Thread.sleep(5)
            }
            assertEquals(1, engine.joinEventCalls)
            assertIs<EventJoinUiState.Sensing>(live.state.value)
            assertNull(live.currentProofId)
            val closed = ClosedUnsignedWindowStore(ClosedUnsignedWindowStore.defaultDirectory(directory))
            assertEquals(draft.windowId, closed.loadAll().single().draft.windowId)
        } finally {
            release.countDown()
            watchdog.shutdownNow()
            live.dispose()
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
    ) = EventJoinCoordinator(
        engine = engine,
        nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS },
        coroutineScope = backgroundScope,
        nearbyRegistry = registry,
        sensingCryptography = crypto,
        selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
        bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
        ledgerFilesDir = directory,
        checkpointDispatcher = dispatcher,
        checkpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
    ).also { wireProofRecording(it, ProofRecordingBridge(ProofRecordStore(ProofRecordStore.defaultFile(directory)))) }
}
