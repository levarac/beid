package org.levarac.beid.sensing

import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.beid.shared.sensing.ArrivalStage
import org.levarac.beid.persistence.FirstRingsStore
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.wireProofRecording

/**
 * What an explicit Stop leaves behind, and what is known about the Record
 * before it. Every test drives the production wiring from the Bluetooth
 * callback. A folder in the place of the record file makes a real write fail.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinCoordinatorStopResultTest {
    @get:org.junit.Rule val pictures = org.junit.rules.TemporaryFolder()
    private val recordFile = newTempRecordFile("proof-records")
    private val records = ProofRecordStore(recordFile)
    private val selfProofs = SelfProofRecordStore(newTempRecordFile("self-proofs"))
    private val nearbyRegistry = FakeNearbyEventRegistry()
    private var savedBytes: ByteArray? = null

    /** Moves the wall clock without running any timer, as a sleeping phone does. */
    private var clockJumpMillis = 0L

    @Test fun admissionStartsTheOpeningAndItSettlesWithoutAView() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = coordinator(engine)
        joinPromotedVectorEvent(coordinator, engine, nearbyRegistry)
        advanceTimeBy(75_000)
        assertNull(coordinator.opening.state.value)
        engine.completePermissionRequest(FakeEventJoinEngine.GRANTED)
        assertEquals(ArrivalStage.LOOKING, coordinator.opening.state.value?.stage)
        engine.detect(1)
        val id = assertNotNull(coordinator.currentProofId)
        clockJumpMillis = -5_000
        advanceTimeBy(2_000)
        coordinator.handleSignalStrength(-50, "device-1", 1)
        advanceTimeBy(27_999)
        assertEquals(ArrivalStage.CREATED, coordinator.opening.state.value?.stage)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(ArrivalStage.FINISHED, coordinator.opening.state.value?.stage)
        val frame = assertNotNull(coordinator.opening.picture.value).second
        assertFalse(frame.dots.single().hollow)
        assertEquals(3, frame.rings.size)
        assertEquals(frame, coordinator.opening.load(id))
        coordinator.opening.acknowledge()
        engine.detect(2)
        assertEquals(id, coordinator.currentProofId)
        assertEquals(2, records.records.single().peersVerified)
        coordinator.leaveEvent()
        assertNull(coordinator.opening.state.value)
        assertEquals(frame, coordinator.opening.load(id))
        assertSealed(id, coordinator)
    }

    @Test fun aFailedPictureDoesNotPreventARecordOrItsSignature() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        File(pictures.root, "first-rings-v1").writeText("blocked")
        engine.detect(1)
        val id = assertNotNull(coordinator.currentProofId)
        coordinator.leaveEvent()
        runCurrent()
        assertSealed(id, coordinator)
        assertEquals(id, selfProofs.records.single().proofId)
        assertNull(coordinator.opening.load(id))
        assertEquals(1, coordinator.opening.picture.value?.second?.rings?.size)
    }

    // MARK: - each result

    @Test
    fun aStoredAndSignedRecordIsSealed() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        val recordId = assertNotNull(coordinator.currentProofId)

        coordinator.leaveEvent()

        assertSealed(recordId, coordinator)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    @Test
    fun aStoredButUnsignedRecordIsAnOrdinaryStopThatNamesItsRecord() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine, FakeSensingCryptography(selfProofSignatureResult = null))
        engine.detect(1)
        val recordId = assertNotNull(coordinator.currentProofId)

        coordinator.leaveEvent()

        assertEquals(ScanStopResult.Stopped(recordId, EVENT_NAME), coordinator.scanStopResult.value)
    }

    @Test
    fun aRecordThatCouldNeverBeStoredIsReportedAsNotSavedAlthoughItWasSigned() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        blockRecordWrites()
        engine.detect(1)

        coordinator.leaveEvent()

        assertEquals(1, selfProofs.records.size, "the signature alone must not count as a saved Record")
        assertEquals(ScanStopResult.NoRecordSaved(EVENT_NAME), coordinator.scanStopResult.value)
        assertNull(coordinator.scanStopResult.value?.recordId)
        assertNull(coordinator.opening.picture.value)
    }

    /** The return value of the finalizer is null here, although the signature is stored. */
    @Test
    fun aRecordWhoseLastUpdateFailedAfterSigningIsStillSealed() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        val recordId = assertNotNull(coordinator.currentProofId)
        blockRecordWrites()

        coordinator.leaveEvent()

        assertFalse(records.records.single().hasSelfProof, "the save after signing must have failed")
        assertSealed(recordId, coordinator)
    }

    // MARK: - what a sealed result carries

    /** Closing the session clears its counts, windows and times, so the result needs its own. */
    @Test
    fun aSealedResultKeepsTheNumbersAndTheWindowsOfTheSessionThatEnded() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        val joinedCode = assertNotNull(engine.getCurrentEventCode())
        engine.emitDetection(100, "peer-a", "device-1", timestampMs = 1_800_000_010_000)
        engine.emitDetection(100, "peer-b", "device-2", timestampMs = 1_800_000_020_000)
        engine.emitDetection(102, "peer-c", "device-1", timestampMs = 1_800_000_630_000)

        coordinator.leaveEvent()

        val session = assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value).session
        assertEquals(joinedCode, session.eventCode)
        assertEquals(2, session.detectedDeviceCount)
        val aggregate = assertNotNull(session.evaluateMetrics().aggregate)
        assertEquals(2, aggregate.windowCount)
        assertEquals(100L to 2, aggregate.windowAt(0)?.let { it.windowIndex to it.peerCount })
        assertEquals(102L to 1, aggregate.windowAt(1)?.let { it.windowIndex to it.peerCount })
        assertNull(coordinator.scanSessionMetrics.value().aggregate, "the live values are gone")
    }

    /** The range is by radio time. The live clock starts when the first detection is delivered. */
    @Test
    fun aSealedResultCarriesTheFirstAndTheLastDetectionWhateverTheirOrder() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.emitDetection(1, "peer-a", "device-1", timestampMs = 1_800_000_500_000)
        engine.emitDetection(1, "peer-b", "device-2", timestampMs = 1_800_000_000_250)
        engine.emitDetection(1, "peer-c", "device-3", timestampMs = 1_800_000_100_000)

        coordinator.leaveEvent()

        val session = assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value).session
        assertEquals(Instant.parse("2027-01-15T08:00:00.250Z"), session.firstDetectionAt)
        assertEquals(Instant.parse("2027-01-15T08:08:20Z"), session.lastDetectionAt)
    }

    @Test
    fun aLaterSessionDoesNotChangeWhatAnEarlierResultCarries() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        coordinator.leaveEvent()
        val earlier = assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value).session

        joinPromotedVectorEvent(coordinator, engine, nearbyRegistry)
        engine.detect(7)
        engine.detect(8)

        assertEquals(1, earlier.detectedDeviceCount)
        assertEquals(1, earlier.evaluateMetrics().aggregate?.windowCount)
    }

    // MARK: - a Stop with no Record due

    @Test
    fun stoppingBeforeAnyDetectionIsAnOrdinaryStopWithoutARecord() = runTest {
        val coordinator = joinedCoordinator(FakeEventJoinEngine())

        coordinator.leaveEvent()

        assertEquals(ScanStopResult.Stopped(null, EVENT_NAME), coordinator.scanStopResult.value)
    }

    /** An earlier session comes first, so a name that was left over from it would show. */
    @Test
    fun stoppingWhileThePermissionIsAskedForNamesNoEvent() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine)
        coordinator.joinEvent("another-event")
        assertEquals(EventJoinUiState.RequestingPermission, coordinator.state.value)

        coordinator.leaveEvent()

        assertEquals(ScanStopResult.Stopped(null, null), coordinator.scanStopResult.value)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    @Test
    fun stoppingWhileTheRegistryIsReadNamesNoEvent() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine, FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.HOLDS))
        coordinator.joinEvent("another-event")
        engine.completePermissionRequest(FakeEventJoinEngine.GRANTED)
        assertEquals(EventJoinUiState.VerifyingRegistry, coordinator.state.value)

        coordinator.leaveEvent()

        assertEquals(ScanStopResult.Stopped(null, null), coordinator.scanStopResult.value)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    // MARK: - nothing to stop

    @Test
    fun leavingWhenIdleSetsNoResultAndKeepsAnOlderOne() = runTest {
        val coordinator = coordinator(FakeEventJoinEngine())
        coordinator.leaveEvent()
        assertNull(coordinator.scanStopResult.value)

        val engine = FakeEventJoinEngine(permissionResult = null)
        val stopped = sealedCoordinator(engine)
        val older = assertIs<ScanStopResult.Sealed>(stopped.scanStopResult.value)
        stopped.leaveEvent()
        assertEquals<ScanStopResult?>(older, stopped.scanStopResult.value)
    }

    @Test
    fun leavingAfterAFailedJoinSetsNoResult() = runTest {
        val refused = coordinator(FakeEventJoinEngine(), joinRegistry = FakeEventJoinRegistry())
        refused.joinEvent("unknown-event")
        runCurrent()
        assertIs<EventJoinUiState.JoinFailed>(refused.state.value)
        refused.leaveEvent()
        assertNull(refused.scanStopResult.value)
    }

    @Test
    fun leavingAfterADeniedPermissionSetsNoResult() = runTest {
        val denied = coordinator(FakeEventJoinEngine(DENIED))
        denied.joinEvent("any-event")
        assertEquals(EventJoinUiState.PermissionDenied, denied.state.value)
        denied.leaveEvent()
        assertNull(denied.scanStopResult.value)
    }

    @Test
    fun leavingAfterAJoinWithoutBluetoothSetsNoResult() = runTest {
        val refused = coordinator(FakeEventJoinEngine(FakeEventJoinEngine.CANNOT_ADVERTISE).apply { isBluetoothOn = false })
        refused.joinEvent("any-event")
        assertEquals(BLUETOOTH_OFF, refused.state.value)
        refused.leaveEvent()
        assertNull(refused.scanStopResult.value)
    }

    @Test
    fun leavingWithoutAnOwnerKeySetsNoResult() = runTest {
        val engine = FakeEventJoinEngine()
        val withoutKey = joinedCoordinator(
            engine,
            object : FakeSensingCryptography() {
                override fun ownerPublicKey(): ByteArray =
                    throw OwnerKeyUnavailableException(OwnerKeyStorageFailure.TEMPORARILY_UNAVAILABLE)
            },
        )
        assertIs<EventJoinUiState.OwnerKeyUnavailable>(withoutKey.state.value)
        withoutKey.leaveEvent()
        assertNull(withoutKey.scanStopResult.value)
    }

    @Test
    fun disposingALiveSessionIsNotAStop() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)

        coordinator.dispose()

        assertEquals(1, selfProofs.records.size, "the Record itself is still finished")
        assertNull(coordinator.scanStopResult.value)
    }

    // MARK: - a Stop after the registered period has ended

    /** The Stop finds the end itself. The session closes a moment later, and that close answers the Stop. */
    @Test
    fun aStopThatFindsThePeriodOverStillReportsWhatItLeft() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        val recordId = assertNotNull(coordinator.currentProofId)
        val changes = recordChanges(coordinator)
        clockJumpMillis = PAST_THE_PERIOD

        coordinator.leaveEvent()
        assertNull(coordinator.scanStopResult.value, "the session is still taking in queued detections")
        runCurrent()

        assertSealed(recordId, coordinator)
        assertEquals(listOf("result Sealed", "state Idle"), changes)
    }

    /** The late callback ends the period first. A detection still queued then creates the Record. */
    @Test
    fun aStopWhileAnEndedSessionClosesReportsARecordFromAQueuedDetection() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        clockJumpMillis = PAST_THE_PERIOD
        engine.emitDetection(1, "late", "late", timestampMs = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + PAST_THE_PERIOD)
        assertNull(coordinator.currentProofId, "a detection from after the period does not count")

        coordinator.leaveEvent()
        engine.detect(1)
        val recordId = assertNotNull(coordinator.currentProofId)
        runCurrent()

        assertSealed(recordId, coordinator)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    @Test
    fun aStopAfterThePeriodWithoutARecordIsAnOrdinaryStop() = runTest {
        val coordinator = joinedCoordinator(FakeEventJoinEngine())
        clockJumpMillis = PAST_THE_PERIOD

        coordinator.leaveEvent()
        runCurrent()

        assertEquals(ScanStopResult.Stopped(null, EVENT_NAME), coordinator.scanStopResult.value)
    }

    @Test
    fun thePeriodEndingByItselfIsNotAStop() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        clockJumpMillis = PAST_THE_PERIOD

        coordinator.reconcileRecordingPeriod()
        runCurrent()

        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertEquals(1, selfProofs.records.size, "the Record itself is still finished")
        assertNull(coordinator.scanStopResult.value)
    }

    // MARK: - the order of the two flows

    @Test
    fun theResultIsPublishedBeforeTheStateReturnsToIdle() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        engine.detect(1)
        val changes = recordChanges(coordinator)

        coordinator.leaveEvent()

        assertEquals(listOf("result Sealed", "state Idle"), changes)
    }

    @Test
    fun aNewJoinLeavesRestBeforeItClearsTheResult() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine)
        val changes = recordChanges(coordinator)

        coordinator.joinEvent("another-event")

        assertEquals(listOf("state RequestingPermission", "result null"), changes)
    }

    @Test
    fun aNewNearbyJoinLeavesRestBeforeItClearsTheResult() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine)
        val changes = recordChanges(coordinator)

        coordinator.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)

        assertEquals(listOf("state RequestingPermission", "result null"), changes)
    }

    @Test
    fun aRefusedJoinAfterAStopLeavesTheResultCleared() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine, FakeEventJoinRegistry())

        coordinator.joinEvent("unknown-event")
        engine.completePermissionRequest(FakeEventJoinEngine.GRANTED)
        runCurrent()

        assertIs<EventJoinUiState.JoinFailed>(coordinator.state.value)
        assertNull(coordinator.scanStopResult.value)
    }

    // MARK: - after the Stop

    @Test
    fun finishingTheStopScreenKeepsAResultWhoseRecordIsStored() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine)
        val sealed = assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value)

        coordinator.finishStopScreen()

        assertEquals<ScanStopResult?>(sealed, coordinator.scanStopResult.value)
    }

    @Test
    fun finishingTheStopScreenForgetsARecordThatIsGone() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val coordinator = sealedCoordinator(engine)
        assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value)
        // Nothing in the app deletes a Record yet, so an empty store takes the place of the old one.
        wireProofRecording(coordinator, ProofRecordingBridge(ProofRecordStore(newTempRecordFile("empty-records"))))

        coordinator.finishStopScreen()

        assertEquals(ScanStopResult.Stopped(null, EVENT_NAME), coordinator.scanStopResult.value)
    }

    @Test
    fun finishingTheStopScreenLeavesTheOtherResultsAlone() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        coordinator.finishStopScreen()
        assertNull(coordinator.scanStopResult.value)
        blockRecordWrites()
        engine.detect(1)
        coordinator.leaveEvent()

        coordinator.finishStopScreen()

        assertEquals(ScanStopResult.NoRecordSaved(EVENT_NAME), coordinator.scanStopResult.value)
    }

    @Test
    fun clearingForgetsTheResult() = runTest {
        val coordinator = sealedCoordinator(FakeEventJoinEngine(permissionResult = null))
        assertNotNull(coordinator.scanStopResult.value)

        coordinator.clearScanStopResult()

        assertNull(coordinator.scanStopResult.value)
    }

    // MARK: - the live Record

    @Test
    fun aFirstSaveThatFailsAndThenSucceedsTurnsTheLiveRecordToStored() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)
        assertEquals(LiveRecordStatus(null, false), coordinator.liveRecordStatus.value)

        blockRecordWrites()
        engine.detect(1)
        assertEquals(LiveRecordStatus(FIRST_SIGHTING, false), coordinator.liveRecordStatus.value)

        unblockRecordWrites()
        advanceTimeBy(60_000)
        engine.detect(2)
        assertEquals(LiveRecordStatus(FIRST_SIGHTING, true), coordinator.liveRecordStatus.value)

        coordinator.leaveEvent()
        assertEquals(LiveRecordStatus(null, false), coordinator.liveRecordStatus.value)
    }

    @Test
    fun theLiveRecordIsStoredFromTheFirstDetectionWhenItsSaveSucceeds() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = joinedCoordinator(engine)

        engine.detect(1)

        assertEquals(LiveRecordStatus(FIRST_SIGHTING, true), coordinator.liveRecordStatus.value)
    }

    // MARK: - helpers

    private fun assertSealed(recordId: UUID, coordinator: EventJoinCoordinator) {
        val sealed = assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value)
        assertEquals(recordId, sealed.recordId)
        assertEquals(EVENT_NAME, sealed.eventName)
    }

    /** Every later change of the two flows, in the order a collector on the main thread sees them. */
    private fun TestScope.recordChanges(coordinator: EventJoinCoordinator): List<String> {
        val changes = mutableListOf<String>()
        val immediate = UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(immediate) {
            coordinator.state.drop(1).collect { changes += "state ${it.javaClass.simpleName}" }
        }
        backgroundScope.launch(immediate) {
            coordinator.scanStopResult.drop(1).collect { changes += "result ${it?.javaClass?.simpleName}" }
        }
        return changes
    }

    /** One session joined, recorded and stopped. [engine] must hold its permission answers. */
    private fun TestScope.sealedCoordinator(
        engine: FakeEventJoinEngine,
        joinRegistry: EventJoinRegistry? = null,
    ): EventJoinCoordinator {
        val coordinator = coordinator(engine, joinRegistry = joinRegistry)
        joinPromotedVectorEvent(coordinator, engine, nearbyRegistry)
        engine.completePermissionRequest(FakeEventJoinEngine.GRANTED)
        engine.detect(1)
        assertIs<ScanPhase.Recording>(assertIs<EventJoinUiState.Sensing>(coordinator.state.value).phase)
        coordinator.leaveEvent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        return coordinator
    }

    private fun TestScope.joinedCoordinator(
        engine: FakeEventJoinEngine,
        cryptography: FakeSensingCryptography = FakeSensingCryptography(),
    ): EventJoinCoordinator = coordinator(engine, cryptography).also {
        joinPromotedVectorEvent(it, engine, nearbyRegistry)
    }

    private fun TestScope.coordinator(
        engine: FakeEventJoinEngine,
        cryptography: FakeSensingCryptography = FakeSensingCryptography(),
        joinRegistry: EventJoinRegistry? = null,
    ): EventJoinCoordinator = EventJoinCoordinator(
        engine = engine,
        nearbyRegistry = nearbyRegistry,
        joinRegistry = joinRegistry,
        nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + testScheduler.currentTime + clockJumpMillis },
        coroutineScope = backgroundScope,
        openingClock = { testScheduler.currentTime },
        firstRingsStore = FirstRingsStore(pictures.root),
        pictureDispatcher = UnconfinedTestDispatcher(testScheduler),
        sensingCryptography = cryptography,
        selfProofRecordStore = selfProofs,
        bindingRecordStore = BindingRecordStore(newTempRecordFile("binding-records")),
    ).also { wireProofRecording(it, ProofRecordingBridge(records)) }

    private fun FakeEventJoinEngine.detect(device: Int) =
        emitDetection(enin = device.toLong(), rpid = "peer-$device", detectedDisplayId = "device-$device")

    private fun blockRecordWrites() {
        savedBytes = if (recordFile.exists()) recordFile.readBytes().also { check(recordFile.delete()) } else null
        check(recordFile.mkdir())
        File(recordFile, "occupied").writeText("force atomic replacement failure")
    }

    private fun unblockRecordWrites() {
        check(recordFile.deleteRecursively())
        savedBytes?.let(recordFile::writeBytes)
    }

    private companion object {
        const val EVENT_NAME = "Barnard Relay Conformance Event 0123456789 abcdefghijklmno"
        /** The vector event is registered for less than another hour. */
        const val PAST_THE_PERIOD = 3_600_000L
        val BLUETOOTH_OFF = EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)
        val FIRST_SIGHTING: Instant = Instant.parse("2027-01-15T08:00:00Z")
        val DENIED = BarnardPermissionResult.Granted(
            FakeEventJoinEngine.GRANTED.status.copy(
                missingPermissions = listOf("android.permission.BLUETOOTH_SCAN"),
                canScan = false,
                canAdvertise = false,
            ),
        )
    }
}
