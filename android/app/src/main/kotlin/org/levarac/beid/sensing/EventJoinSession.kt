package org.levarac.beid.sensing

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.event.NearbyEventSearchOutcome
import org.levarac.beid.shared.sigil.SigilInput

/**
 * A nearby beacon candidate. Its name is an unauthenticated B005 announcement;
 * the optional ID and period exist only after the shared reducer accepts the
 * OPEN definition, its hash binding, and the operator lookup route.
 */
data class NearbyEventCard(
    val beaconDisplayName: String?,
    val eventIdHex: String? = null,
    /**
     * The event's validity window **for rendering only**, and never the
     * authority for whether this event may be joined (beid#374).
     *
     * The join decision reads
     * [org.levarac.parallax.discovery.NearbyEventCandidate.definitionValidFromEpochSeconds]
     * — the window the registry promotion retained — and re-checks it at the
     * moment of the tap. These two are not copies of one value that happen to
     * be spelled twice: **this one can be absent while the authoritative one
     * is present**, because it is published only for a candidate the card list
     * currently considers joinable and is dropped once it lapses. A reader
     * reaching here for a join check therefore gets `null` and concludes there
     * is no window, while the real one is sitting on the candidate. A silent
     * absence reads as a legitimate empty case, which is what makes it worse
     * than a wrong value.
     *
     * Named `display…` so that reaching for it in a decision is visibly wrong
     * at the call site rather than merely plausible.
     */
    val displayValidFromEpochSeconds: Long? = null,
    val displayValidUntilEpochSeconds: Long? = null,
    /** Stable B005 candidate identity; unlike list position, it survives reordering. */
    val eventCodeHashHex: String,
    /**
     * Why this card is not joinable yet, for the status surface only
     * (beid#584).
     *
     * Not a second joinability rule: [eventIdHex] stays the one answer to
     * "may this be tapped", and this says only what the screen should tell
     * the user while that answer is null. Before beid#584 there was nothing
     * to say — a candidate whose registry read had failed and a candidate
     * whose read had not returned yet both rendered as "Checking", so a
     * permanent failure was indistinguishable from a slow success and the
     * Pixel sat at "Waiting for event verification" for over an hour with no
     * hint that anything had gone wrong.
     */
    val verification: NearbyEventCardVerification = NearbyEventCardVerification.CHECKING,
    /** Shared `radioVerifiedEventName` of a joinable candidate; unlike [beaconDisplayName], signed and checked. */
    val verifiedEventName: String? = null,
)

/**
 * The status a nearby card shows while it is not joinable.
 *
 * [CHECKING] and [RETRYING] differ in what has already happened, not in what
 * the app is doing next: both are waiting on a registry resolution, but
 * [RETRYING] has at least one failed resolution behind it.
 */
enum class NearbyEventCardVerification {
    /** No resolution has failed for this candidate yet. */
    CHECKING,

    /** A registry read failed; the bounded retry schedule is still running. */
    RETRYING,

    /** The operator lookup answered that this event code is not registered. */
    NOT_REGISTERED,

    /** Registry-verified and inside its validity window: the card is joinable. */
    READY,
}

data class ScanSessionMetrics(
    val firstSightingAt: Instant? = null,
    val mutualDeviceCount: Int = 0,
    val detectedDeviceCount: Int = 0,
    val windowCount: Int = 0,
    /** What the counts come from, for the window bars. `null` before the first evaluation. */
    val aggregate: SessionAggregate? = null,
)

/**
 * What the last explicit Stop left behind, for Now and the Sensing details page.
 * In memory only. `shared/` decides which of the three it is (`stopOutcome`).
 */
sealed interface ScanStopResult {
    /** The stored Record, or `null` when there is none to open. */
    val recordId: UUID?

    /** The name of the event that was left, when its verified definition had one. */
    val eventName: String?

    /** The Record is stored and signed. */
    data class Sealed(override val recordId: UUID, override val eventName: String?) : ScanStopResult

    /** An ordinary Stop. [recordId] is set only if a Record is stored. */
    data class Stopped(override val recordId: UUID?, override val eventName: String?) : ScanStopResult

    /** A Record was due but is not stored. */
    data class NoRecordSaved(override val eventName: String?) : ScanStopResult {
        override val recordId: UUID? get() = null
    }
}

/** The live session's Record, cheap enough to publish on every detection. */
data class LiveRecordStatus(
    val firstSightingAt: Instant? = null,
    /** Can turn `true` later than the first detection: a failed first save is tried again. */
    val recordIsStored: Boolean = false,
)

private val noScanStopResult = MutableStateFlow<ScanStopResult?>(null).asStateFlow()

private val emptyLiveRecordStatus = MutableStateFlow(LiveRecordStatus()).asStateFlow()

private val emptyRadarPeers = MutableStateFlow<List<SensingRadarPeerSignal>>(emptyList()).asStateFlow()

private val emptyScanSessionMetrics = MutableStateFlow<() -> ScanSessionMetrics>({ ScanSessionMetrics() }).asStateFlow()

/**
 * The narrow surface [EventJoinViewModel][org.levarac.beid.ui.screens.EventJoinViewModel]
 * needs from a join session — [EventJoinCoordinator]'s production
 * implementation, or a fake in tests. Exists because [EventJoinCoordinator]
 * itself requires a real `Activity` and eagerly constructs a real
 * `BarnardEngine`, which makes it unconstructable in a plain JVM test. This
 * interface deliberately excludes `onRequestPermissionsResult`/`dispose`/
 * engine construction — those stay Activity-lifecycle glue, called directly
 * by `MainActivity`, not a ViewModel concern.
 */
interface EventJoinSession {
    val state: StateFlow<EventJoinUiState>

    /** The permission to send observations (beid#951); `null` in a session that sends nothing. */
    val reportSending: ReportSending? get() = null

    /** Live identity and stored presence are re-read when confirming a scan close. */
    val currentProofId: UUID? get() = null
    fun hasStoredProof(proofId: UUID): Boolean = false
    /** O(1) snapshots; shared aggregation is evaluated only while 05e is visible. */
    val scanSessionMetrics: StateFlow<() -> ScanSessionMetrics> get() = emptyScanSessionMetrics

    /** Updated on every detection without evaluating the aggregate; empty outside a session. */
    val liveRecordStatus: StateFlow<LiveRecordStatus> get() = emptyLiveRecordStatus

    /**
     * What the last explicit Stop left behind. Published just before [state]
     * returns to [EventJoinUiState.Idle], and cleared by the next join just after
     * [state] leaves rest, so no reader sees "at rest" without the matching result.
     */
    val scanStopResult: StateFlow<ScanStopResult?> get() = noScanStopResult

    /** Forgets [scanStopResult]. */
    fun clearScanStopResult() = Unit

    /** The stop screen is done. A sealed Record that is gone by now becomes an ordinary Stop. */
    fun finishStopScreen() = Unit

    /**
     * beid#722: the stored Sigil input of record [proofId], decoded by shared
     * and memoized, or `null` (draw the neutral ring). Read-only: hand it to
     * `layoutSigil` only. The windows it draws equal the record's
     * `SessionAggregate.windowCount` (iOS `observedWindowCount`).
     */
    fun sigilInput(proofId: UUID): SigilInput? = null

    /**
     * beid#722: the in-progress record's Sigil, or `null` before a Proof
     * exists or when shared cannot build one. Main thread only. Its window
     * count is [ScanSessionMetrics.windowCount] of the same session.
     */
    fun liveSigilInput(): SigilInput? = null

    /**
     * beid#722: every peer detected in the live session, sorted by normalized
     * display id, with its smoothed dBm or `null` (unmeasured). Display only,
     * in memory only; empty outside a session.
     */
    val radarPeers: StateFlow<List<SensingRadarPeerSignal>> get() = emptyRadarPeers

    /**
     * iOS #855/#901: when the radar peer [displayId] (normalized) was last
     * heard in the live session, in wall-clock epoch milliseconds, or `null`.
     * Main thread only. Display only; it moves on RSSI samples without a
     * [radarPeers] republish, so the radar reads it on its own one-second tick.
     */
    fun radarPeerLastHeardAtMillis(displayId: String): Long? = null

    /** The latest native permission answer used by onboarding navigation. */
    val bluetoothPermissionState: BluetoothPermissionState

    /** Every nearby candidate is displayable; only cards with an Event ID are joinable. */
    val nearbyEventCards: StateFlow<List<NearbyEventCard>>

    /**
     * Whether the surface should still be searching or should now offer the
     * paste rescue route (beid#463).
     *
     * Separate from [nearbyEventCards] because it is not a function of them
     * alone: a search that has found nothing joinable for twenty seconds and
     * one that started two seconds ago look identical in the card list, and
     * only one of them means the participant is stuck.
     */
    val nearbyEventSearchOutcome: StateFlow<NearbyEventSearchOutcome>

    /**
     * Whether Barnard dropped nearby events it could not keep
     * (`additionalEventsOmitted`; the SDK holds 32 hashes).
     *
     * Surfaced because **a silent absence reads as a legitimate empty case**:
     * a participant looking at the card list concludes "that is what is
     * nearby", and it is not. Never a count — the SDK reports that it dropped
     * events, never how many, and an invented denominator would be the same
     * defect one step along (beid#450).
     */
    val nearbyEventsOmitted: StateFlow<Boolean>

    /** Starts passive nearby-event discovery when the EventJoin surface becomes active. */
    fun startNearbyEventDiscovery()

    /**
     * Ends passive nearby-event discovery when Now stops being the visible,
     * active surface (iOS #795 `stopNearbyEventDiscovery()` from
     * `updateHomeStandby`). Never stops a joined session's scan: the caller
     * only invokes it while no join is in flight and nothing is sensing.
     */
    fun stopNearbyEventDiscovery()

    fun joinEvent(code: String)

    /**
     * Joins the nearby candidate with this event-code hash (beid#374).
     *
     * Takes the hash rather than the Event ID on purpose. The hash is the
     * stable candidate identity — see [NearbyEventCard.eventCodeHashHex] — so
     * the session re-reads the *current* candidate and re-checks it at the
     * moment of the tap, instead of joining an Event ID that a click closure
     * captured when the list was built. A candidate's tier can fall between
     * render and tap, and a card's `enabled` flag is a display projection,
     * never the authority for whether a join may proceed.
     */
    fun joinNearbyEvent(eventCodeHashHex: String)

    fun openAppSettings()

    /**
     * Triggers the real Android runtime-permission flow for BLE
     * (BLUETOOTH_SCAN/CONNECT/ADVERTISE) — the same underlying
     * `engine.requestPermissions` call [joinEvent] makes — so onboarding's
     * "Continue" CTA (`BluetoothPermissionScreen`) actually produces
     * the OS prompt its copy promises, instead of being purely cosmetic.
     *
     * The callback receives the real runtime result. A failed request remains
     * [BluetoothPermissionState.NotDetermined], so onboarding does not advance
     * until the OS or Barnard reports a user-visible answer.
     */
    fun requestBluetoothPermission(onResult: (BluetoothPermissionState) -> Unit)

    /** Replaces the current permission UI after recreation; null releases that UI. */
    fun bindBluetoothPermissionResult(onResult: ((BluetoothPermissionState) -> Unit)?) = Unit

    /**
     * Re-reads the runtime permission (Settings may have changed it while the
     * app was away) and returns the new [bluetoothPermissionState].
     */
    fun refreshBluetoothPermissionState(): BluetoothPermissionState = bluetoothPermissionState

    /** The host's live radio power state, forwarded on every change. */
    fun onBluetoothRadioChanged(isOn: Boolean) = Unit

    /**
     * Manual trigger for `RECORDING -> SIGNAL_LOST` (beid#120) — Android has
     * no real BLE signal-loss *detection* yet, only this explicit action,
     * mirroring iOS's `SensingCoordinator.simulateSignalLost()`. A no-op
     * unless the current [EventJoinUiState.Sensing] phase is
     * [ScanPhase.Recording].
     */
    fun simulateSignalLost()

    /**
     * Resumes `SIGNAL_LOST -> RECORDING` in place — never a restart, so
     * nothing already recorded is discarded. Mirrors iOS's
     * `SensingCoordinator.resumeSensing()`. A no-op unless the current
     * [EventJoinUiState.Sensing] phase is [ScanPhase.SignalLost].
     */
    fun resumeSensing()

    /**
     * Leaves the currently-joined event after the sensing UI's Stop flow has
     * applied its confirmation policy. Mirrors iOS's `SensingCoordinator.leaveEvent()`
     * (`engine.leaveEvent()` + resetting `joinedEventCode`), adapted for this
     * session's richer local state (a [ScanPhase] and device-accounting
     * bookkeeping iOS's simple `joinedEventCode: String?` doesn't carry): the
     * production implementation calls the SDK's `leaveEvent()` and then
     * resets native bookkeeping back to [EventJoinUiState.Idle] so the UI
     * reflects "no active session" afterward.
     */
    fun leaveEvent()

    /**
     * Whether this session's Recording-phase entrance ceremony
     * ("Recording started") has already been shown — mirrors iOS's
     * `SensingCoordinator.recordingCeremonyShown`
     * (`ios/Beid/Sensing/SensingCoordinator.swift`). `false` for a fresh
     * session; set once via [markRecordingCeremonyShown] and never reset by
     * [resumeSensing] — a signal-lost → resume cycle must not replay the
     * ceremony, only a genuinely new session (a fresh [joinEvent]/
     * [joinNearbyEvent]) resets it.
     */
    val recordingCeremonyShown: Boolean

    /**
     * Marks [recordingCeremonyShown] `true` — called once the UI signals
     * the entrance ceremony has been shown for this session's Recording
     * phase, mirroring iOS's `RecordingView.onAppear` calling
     * `sensing.markRecordingCeremonyShown()`.
     */
    fun markRecordingCeremonyShown()
}
