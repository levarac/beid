package org.levarac.beid.ui.screens

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.BluetoothPermissionState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SealedSession
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.event.NearbyEventSearchOutcome

/** A sealed Stop of a session with three devices, heard from 09:41 to 10:20 UTC. It evaluates to no windows. */
internal fun sealedStop(recordId: UUID, eventName: String?, eventCode: String = "ABC123") = ScanStopResult.Sealed(
    recordId,
    eventName,
    SealedSession(
        eventCode = eventCode,
        detectedDeviceCount = 3,
        firstDetectionAt = Instant.parse("2026-12-23T09:41:00Z"),
        lastDetectionAt = Instant.parse("2026-12-23T10:20:00Z"),
        evaluateMetrics = { ScanSessionMetrics() },
    ),
)

/** Shared test double for [EventJoinSession] — no real `Activity`/`BarnardEngine` involved. */
internal class FakeEventJoinSession(
    initial: EventJoinUiState = EventJoinUiState.Idle,
    nearbyEventCards: List<NearbyEventCard> = emptyList(),
    nearbyEventsOmitted: Boolean = false,
    initialBluetoothPermissionState: BluetoothPermissionState = BluetoothPermissionState.Granted,
    override val currentProofId: UUID? = null,
    initialScanStopResult: ScanStopResult? = null,
    override val reportSending: ReportSending? = null,
) : EventJoinSession {
    /** Every join the session was asked for, in order. */
    val joins = mutableListOf<String>()

    private val mutableState = MutableStateFlow(initial)
    override val state: StateFlow<EventJoinUiState> = mutableState.asStateFlow()
    private val mutableNearbyEventCards = MutableStateFlow(nearbyEventCards)
    override val nearbyEventCards: StateFlow<List<NearbyEventCard>> = mutableNearbyEventCards.asStateFlow()
    private val mutableSearchOutcome = MutableStateFlow(NearbyEventSearchOutcome.SEARCHING)
    override val nearbyEventSearchOutcome: StateFlow<NearbyEventSearchOutcome> =
        mutableSearchOutcome.asStateFlow()
    private val mutableNearbyEventsOmitted = MutableStateFlow(nearbyEventsOmitted)
    override val nearbyEventsOmitted: StateFlow<Boolean> = mutableNearbyEventsOmitted.asStateFlow()
    private val mutableRadarPeers = MutableStateFlow<List<SensingRadarPeerSignal>>(emptyList())
    override val radarPeers: StateFlow<List<SensingRadarPeerSignal>> = mutableRadarPeers.asStateFlow()

    override val stopResultPending = MutableStateFlow(false)
    private val mutableScanStopResult = MutableStateFlow(initialScanStopResult)
    override val scanStopResult: StateFlow<ScanStopResult?> = mutableScanStopResult.asStateFlow()

    /** What [finishStopScreen] leaves; the current result unless a test says its Record is gone. */
    var resultAfterFinishing: ScanStopResult? = null

    override fun clearScanStopResult() {
        mutableScanStopResult.value = null
    }

    var finishStopScreenCalls: Int = 0
        private set

    override fun finishStopScreen() {
        finishStopScreenCalls += 1
        resultAfterFinishing?.let { mutableScanStopResult.value = it }
    }

    fun emitScanStopResult(result: ScanStopResult?) {
        mutableScanStopResult.value = result
    }

    /** An explicit Stop in the coordinator's order: what it left behind, and then Idle. */
    fun stopWith(result: ScanStopResult) {
        emitScanStopResult(result)
        emit(EventJoinUiState.Idle)
    }

    private val mutableLiveRecordStatus = MutableStateFlow(LiveRecordStatus())
    override val liveRecordStatus: StateFlow<LiveRecordStatus> = mutableLiveRecordStatus.asStateFlow()

    fun emitLiveRecordStatus(status: LiveRecordStatus) {
        mutableLiveRecordStatus.value = status
    }

    private val mutableScanSessionMetrics = MutableStateFlow({ ScanSessionMetrics() })
    override val scanSessionMetrics: StateFlow<() -> ScanSessionMetrics> = mutableScanSessionMetrics.asStateFlow()

    fun emitScanSessionMetrics(evaluate: () -> ScanSessionMetrics) {
        mutableScanSessionMetrics.value = evaluate
    }

    /** Settable so a test can change the runtime answer the next refresh reads. */
    override var bluetoothPermissionState: BluetoothPermissionState = initialBluetoothPermissionState

    /** Every radio state the host forwarded, in order. */
    val bluetoothRadioChanges = mutableListOf<Boolean>()

    override fun refreshBluetoothPermissionState(): BluetoothPermissionState = bluetoothPermissionState

    override fun onBluetoothRadioChanged(isOn: Boolean) {
        bluetoothRadioChanges += isOn
    }

    var joinedCode: String? = null
        private set
    var joinedNearbyEventCodeHashHex: String? = null
        private set
    var openedAppSettings: Boolean = false
        private set
    var signalLostSimulated: Boolean = false
        private set
    var sensingResumed: Boolean = false
        private set
    var permissionRequested: Boolean = false
        private set
    var nearbyEventDiscoveryStartCalls: Int = 0
        private set
    var leaveEventCallCount: Int = 0
        private set

    override fun joinEvent(code: String) {
        joinedCode = code
        joins += code
    }

    override fun joinNearbyEvent(eventCodeHashHex: String) {
        joinedNearbyEventCodeHashHex = eventCodeHashHex
        joins += eventCodeHashHex
        stateOnNearbyJoin?.let(::emit)
    }

    /** The state a nearby join puts the session in; null leaves it as it is, like a join the session ignores. */
    var stateOnNearbyJoin: EventJoinUiState? = null

    override fun openAppSettings() {
        openedAppSettings = true
    }

    override fun requestBluetoothPermission(onResult: (BluetoothPermissionState) -> Unit) {
        permissionRequested = true
        onResult(bluetoothPermissionState)
    }

    override fun startNearbyEventDiscovery() {
        nearbyEventDiscoveryStartCalls += 1
    }

    var nearbyEventDiscoveryStopCalls: Int = 0
        private set

    override fun stopNearbyEventDiscovery() {
        nearbyEventDiscoveryStopCalls += 1
    }

    override fun simulateSignalLost() {
        signalLostSimulated = true
    }

    override fun resumeSensing() {
        sensingResumed = true
    }

    override fun leaveEvent() {
        leaveEventCallCount += 1
    }

    fun emit(next: EventJoinUiState) {
        mutableState.value = next
    }

    private val radarLastHeardAtMillis = HashMap<String, Long>()

    override fun radarPeerLastHeardAtMillis(displayId: String): Long? = radarLastHeardAtMillis[displayId]

    /** Publishes [peers], each last heard at [heardAtMillis] (wall clock, as Barnard stamps). */
    fun emitRadarPeers(peers: List<SensingRadarPeerSignal>, heardAtMillis: Long = System.currentTimeMillis()) {
        peers.forEach { hearRadarPeer(it.displayId, heardAtMillis) }
        mutableRadarPeers.value = peers
    }

    /** An RSSI-only refresh: moves lastHeard without publishing, as the coordinator does. */
    fun hearRadarPeer(displayId: String, atMillis: Long) {
        radarLastHeardAtMillis[displayId] = maxOf(radarLastHeardAtMillis[displayId] ?: atMillis, atMillis)
    }

    fun emitNearbyEventCards(cards: List<NearbyEventCard>) {
        mutableNearbyEventCards.value = cards
    }

    fun emitSearchOutcome(outcome: NearbyEventSearchOutcome) {
        mutableSearchOutcome.value = outcome
    }

    fun clearJoinedNearbyEvent() {
        joinedNearbyEventCodeHashHex = null
    }
}
