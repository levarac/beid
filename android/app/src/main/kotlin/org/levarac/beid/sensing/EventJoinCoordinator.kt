package org.levarac.beid.sensing

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEngine
import org.levarac.barnard.BarnardEvent
import org.levarac.barnard.BarnardEventInfoEnvelopeV2Event
import org.levarac.barnard.BarnardRegistryAgreement
import org.levarac.barnard.BarnardRelayDecision
import org.levarac.barnard.BarnardRelayDecisionEvent
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.parallax.discovery.NearbyEventCandidates
import org.levarac.parallax.discovery.RegistryVerifiedJoinContext
import org.levarac.parallax.discovery.nearbyCandidateJoinEligibility
import org.levarac.parallax.discovery.operatorLookupJoinEligibility
import org.levarac.parallax.registry.EventDefinitionContext
import org.levarac.parallax.registry.RegistryClient
import org.levarac.beid.shared.sensing.RecordingPeriod
import org.levarac.beid.shared.sensing.DetectionSpan
import org.levarac.beid.persistence.BindingRecord
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SelfProofRecord
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SigilPresenceStore
import org.levarac.beid.persistence.SigilPresenceStoreException
import org.levarac.beid.shared.sensing.StopOutcome
import org.levarac.beid.shared.sensing.normalizedDisplayIdOrNull
import org.levarac.beid.shared.sensing.stopOutcome
import org.levarac.beid.shared.sigil.SigilInput
import org.levarac.beid.persistence.SessionCheckpoint
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.BuildConfig
import org.levarac.beid.registry.RegistryDependencies
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.NearbyEventSearchOutcome
import org.levarac.beid.shared.event.RESCUE_ENTRY_DELAY_SECONDS
import org.levarac.beid.shared.event.nearbyEventSearchOutcome as searchOutcomeFor
import org.levarac.beid.shared.event.eventJoinFailureReasonForJoinEligibility
import org.levarac.beid.shared.event.eventJoinFailureReasonForRegistryErrorCode
import org.levarac.beid.shared.event.normalizedEventCodeOrNull

/**
 * UI-facing state for [EventJoinCoordinator]. Mirrors the shape of iOS's
 * `SensingCoordinator` phases (`ios/Beid/Sensing/SensingCoordinator.swift`).
 * [Sensing] carries the native [ScanPhase] driven by
 * `org.levarac.beid.shared.sensing` (beid#116/#120) once the event join
 * succeeds — see [EventJoinCoordinator]'s detection handling.
 */
sealed class EventJoinUiState {
    data object Idle : EventJoinUiState()
    data object RequestingPermission : EventJoinUiState()

    /**
     * Permission is granted and this host's own registry read for the
     * requested event is in flight (beid#374). Nothing has been joined yet:
     * no [ScanPhase] has moved, no event signing key has been used, and the
     * relay gate is shut. Reaching [Sensing] from here requires a
     * [RegistryVerifiedJoinContext]; every other outcome, including a read that
     * never answers before the user leaves the surface, ends at [JoinFailed].
     */
    data object VerifyingRegistry : EventJoinUiState()
    data class Sensing(val phase: ScanPhase) : EventJoinUiState()
    data object PermissionDenied : EventJoinUiState()

    /** Nothing was joined although no permission is missing: the phone cannot use Bluetooth as a join needs it. */
    data class BluetoothUnavailable(val reason: BluetoothUnavailableReason) : EventJoinUiState()
    data class OwnerKeyUnavailable(val reason: OwnerKeyStorageFailure) : EventJoinUiState()
    /**
     * Nothing was joined, and [reason] says what a participant can do about it
     * (beid#463). Carried on the state rather than looked up separately so the
     * refusal and its explanation cannot drift apart: there is no moment where
     * the surface knows a join failed and does not yet know why.
     */
    data class JoinFailed(val reason: EventJoinFailureReason) : EventJoinUiState()
}

enum class BluetoothUnavailableReason {
    TURNED_OFF,

    /** The radio is on, but this phone cannot both scan and advertise. */
    NOT_SUPPORTED,
}

/**
 * Maps a resolved [BarnardPermissionResult] to the [EventJoinUiState] it
 * produces when the request did not end in a full grant. Callers are
 * expected to handle the "granted with full scan+advertise capability"
 * case themselves before reaching here (it carries side effects — starting
 * the join — that this pure function must not perform), so a fully-granted
 * [BarnardPermissionResult.Granted] is out of this function's contract.
 *
 * [BarnardPermissionResult.Failed] (SDK-reported `E_NO_ACTIVITY` or
 * `E_PERMISSION_REQUEST_IN_PROGRESS`, per decompiled Barnard 0.3.0) is a
 * caller/lifecycle failure, never a permission denial, so it maps to
 * [EventJoinUiState.JoinFailed] rather than [EventJoinUiState.PermissionDenied]
 * (see issue #127).
 *
 * Barnard also reports a phone as unable to advertise while Bluetooth is off,
 * so only a missing permission is a denial. [isBluetoothOn] must be read when
 * the result arrives: an older "on" would call the phone itself unsuitable.
 */
fun mapPermissionResultToState(result: BarnardPermissionResult, isBluetoothOn: Boolean): EventJoinUiState = when (result) {
    is BarnardPermissionResult.Granted -> when {
        result.status.missingPermissions.isNotEmpty() -> EventJoinUiState.PermissionDenied
        !isBluetoothOn -> EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)
        else -> EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.NOT_SUPPORTED)
    }
    // UNKNOWN, not a guess: an SDK caller/lifecycle failure is neither a
    // network problem nor anything about the event, and the honest
    // classification for it is that none of the named reasons apply.
    is BarnardPermissionResult.Failed -> EventJoinUiState.JoinFailed(EventJoinFailureReason.UNKNOWN)
}

/**
 * Wraps Barnard through [BarnardEventJoinEngine] (permission request →
 * `joinEvent` → `startAuto`)
 * behind the native [ScanPhase] state machine driven by
 * `org.levarac.beid.shared.sensing` (beid#116/#120) — the Android
 * counterpart of iOS's `SensingCoordinator`, scoped to this app's one
 * screen. This adapter holds no threshold or transition-graph logic of its
 * own; every phase decision is a single call into [applyPhaseDecision] or
 * one of the explicit-action functions in `ScanPhase.kt`.
 */
class EventJoinCoordinator internal constructor(
    private val engine: EventJoinEngine,
    private val nowEpochMillis: () -> Long,
    private val coroutineScope: CoroutineScope,
    private val registryClient: RegistryClient? = null,
    private val sensingCryptography: SensingCryptography,
    selfProofRecordStore: SelfProofRecordStore,
    bindingRecordStore: BindingRecordStore,
    private val randomSource: OwnerKeyRandomSource = SecureRandomOwnerKeySource(),
    ledgerFilesDir: File? = null,
    sessionAggregateSnapshotStore: SessionAggregateSnapshotStore? = null,
    injectedWindowAccumulator: WindowObservationAccumulator? = null,
    private val windowObservationRuntimeOwner: WindowObservationRuntimeOwner? = null,
    /**
     * Discovery's registry seam, injected only by tests. Production derives it
     * from [registryClient]; a test needs it because reaching
     * `REGISTRY_VERIFIED` -- the tier the relay gate requires -- means
     * answering a real lookup, and there is no other way in.
     */
    nearbyRegistry: NearbyEventRegistry? = null,
    /**
     * The join gate's registry seam (beid#374), injected only by tests.
     * Production derives it from [registryClient]. Separate from
     * [nearbyRegistry] on purpose — see [EventJoinRegistry].
    */
    joinRegistry: EventJoinRegistry? = null,
    private val joinDiagnostics: (String) -> Unit = ::logRuntimeDiagnostic,
    initialBluetoothPermissionState: BluetoothPermissionState = BluetoothPermissionState.NotDetermined,
    /** Re-reads the runtime permission for [refreshBluetoothPermissionState]; null keeps the cached answer. */
    private val readBluetoothPermissionState: (() -> BluetoothPermissionState)? = null,
    private val checkpointDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val afterLeave: (() -> Unit) -> Unit = { it() },
    checkpointPersistence: ((SessionCheckpoint) -> Unit)? = null,
    private val checkpointRuntimeOwner: SessionCheckpointRuntimeOwner = ProcessSessionCheckpointRuntimeOwner,
    private val eventConfirmThreshold: Int = BeidConfig.eventConfirmThreshold,
    /** Read by MainActivity to hand the Records screens the same store (beid#722 wiring). */
    internal val sigilPresenceStore: SigilPresenceStore? = null,
    private val sigilPresenceTokenSource: SigilPresenceTokenSource = SecureRandomSigilPresenceTokenSource(),
) : EventJoinSession {
    constructor(context: Context) : this(
        engine = BarnardEventJoinEngine(context),
        nowEpochMillis = System::currentTimeMillis,
        coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        registryClient = RegistryDependencies.createClient(),
        sensingCryptography = BarnardSensingCryptography(context.applicationContext),
        selfProofRecordStore = ProcessSessionCheckpointRuntimeOwner.selfProofStore(
            SelfProofRecordStore.defaultFile(context.filesDir),
        ),
        bindingRecordStore = ProcessSessionCheckpointRuntimeOwner.bindingStore(BindingRecordStore.defaultFile(context.filesDir)),
        ledgerFilesDir = context.filesDir,
        windowObservationRuntimeOwner = ProcessWindowObservationRuntimeOwner,
        afterLeave = { resume -> Handler(Looper.getMainLooper()).post { resume() } },
        initialBluetoothPermissionState = currentBluetoothPermissionState(context),
        readBluetoothPermissionState = context.applicationContext.let { app -> { currentBluetoothPermissionState(app) } },
        sigilPresenceStore = SigilPresenceStore.forDevice(context),
    )

    // Only in-memory sessions lack a durable runtime. The app always
    // supplies its storage directory and runs transitions on IO.
    private val boundaryDispatcher = if (ledgerFilesDir == null) Dispatchers.Unconfined else checkpointDispatcher
    private val selfProofRecordStore = checkpointRuntimeOwner.selfProofStore(selfProofRecordStore.file, selfProofRecordStore)
    private val bindingRecordStore = checkpointRuntimeOwner.bindingStore(bindingRecordStore.file, bindingRecordStore)
    private var proofRecordStore: ProofRecordStore? = null
    private var proofRecordingBridge: ProofRecordingBridge? = null
    private val proofRecordsFile = ledgerFilesDir?.let(ProofRecordStore::defaultFile)
    internal val checkpointSerialization = checkpointRuntimeOwner.serializationForFile(this.selfProofRecordStore.file)
    internal fun sharedProofRecordingBridge(bridge: ProofRecordingBridge): ProofRecordingBridge =
        bridge.shared(checkpointRuntimeOwner).also {
            proofRecordStore = it.proofRecordStore
            proofRecordingBridge = it
        }
    internal val sessionAggregateSnapshotStore = sessionAggregateSnapshotStore?.let {
        checkpointRuntimeOwner.aggregateStore(it.file, it)
    } ?: ledgerFilesDir?.let {
        checkpointRuntimeOwner.aggregateStore(SessionAggregateSnapshotStore.defaultFile(it))
    }

    private val accounting = ScanDeviceAccounting()
    private var aggregationRuntime = AggregationRuntime()

    /**
     * beid#722: this session's in-memory display id -> token map, bound to
     * [aggregationRuntime]'s observations. Never persisted, never logged;
     * replaced together with [aggregationRuntime] in [resetSessionState].
     */
    private var sigilPresence = SigilPresenceRuntime(aggregationRuntime, sigilPresenceTokenSource)
    private val sessionCheckpointStore = ledgerFilesDir?.let {
        checkpointRuntimeOwner.checkpointStore(SessionCheckpointStore.defaultDirectory(it))
    }
    private val sessionCheckpointWriter = sessionCheckpointStore?.let { store ->
        SessionCheckpointWriter(
            scope = coroutineScope,
            dispatcher = checkpointDispatcher,
            persist = checkpointPersistence ?: store::persist,
            preparePersist = { checkpoint ->
                checkpointPersistence?.let { persist -> { persist(checkpoint) } } ?: store.preparePersist(checkpoint)
            },
            onFailure = { logSessionCheckpointFailure("write", it) },
            serialization = checkpointRuntimeOwner.serialization(SessionCheckpointStore.defaultDirectory(requireNotNull(ledgerFilesDir))),
        )
    }

    internal fun sessionAggregateSnapshot(proofId: UUID) = sessionAggregateSnapshotStore?.snapshot(proofId)

    /**
     * beid#722 (iOS `sigilInput(forProofId:)`): the stored Sigil input for
     * [proofId], or `null`, which every caller draws as the neutral ring (no
     * row, an unreadable row, a session that could not be encoded, or no
     * store). Memoized per proofId by [SigilPresenceStore]; read-only.
     */
    override fun sigilInput(proofId: UUID): SigilInput? = sigilPresenceStore?.sigilInput(proofId)

    /**
     * beid#722 (iOS `liveSigilInput`): the in-progress record's Sigil, built
     * from this session's observations by the same shared builder that writes
     * the stored row at session end, so the live and the sealed Sigil cannot
     * disagree. `null` until the recording threshold creates a Proof, and
     * whenever shared cannot build one. Main thread only: it reads the live
     * observation input the detection path appends to.
     */
    override fun liveSigilInput(): SigilInput? {
        if (activeProofId == null) return null
        return sigilPresence.liveInput()
    }

    /**
     * beid#722 (iOS `SensingView.radarPeers`): every peer detected in this
     * session, keyed by normalized display id and sorted, with its coalesced
     * signal strength or `null` (unmeasured). Display only and in memory
     * only; cleared in [resetSessionState].
     */
    private val _radarPeers = MutableStateFlow<List<SensingRadarPeerSignal>>(emptyList())
    override val radarPeers: StateFlow<List<SensingRadarPeerSignal>> = _radarPeers.asStateFlow()

    /** Published, coalesced dBm per node (iOS `nodeSignalStrengths`); an absent key is unmeasured. */
    private var nodeSignalStrengths: Map<String, Double> = emptyMap()

    /** Live smoothed dBm per node, updated on every usable sample (iOS `smoothedNodeSignalDbm`). */
    private val smoothedNodeSignalDbm = HashMap<String, Double>()

    /** Barnard event timestamp of the last [nodeSignalStrengths] republish, or `null` this session. */
    private var lastNodeSignalPublishAtMillis: Long? = null

    /**
     * iOS `detectedLastHeardAt` (#855/#901): when each detected peer was last
     * heard, on Barnard's wall-clock event timestamps. Never published: an
     * update would otherwise republish [radarPeers] on every RSSI sample.
     * The radar reads it through [radarPeerLastHeardAtMillis] on its own
     * one-second tick and on every [radarPeers] change, as iOS's
     * `TimelineView` reads the unpublished dictionary.
     */
    private val radarLastHeard = RadarPeerLastHeard()

    /** Main thread only. Display only: see [radarLastHeard]. */
    override fun radarPeerLastHeardAtMillis(displayId: String): Long? = radarLastHeard[displayId]

    /**
     * The registry this join gate reads. `null` means the deployment has no
     * registry configured at all, which is a refusal like any other: an event
     * this host cannot verify must not be joined.
     */
    private val eventJoinRegistry: EventJoinRegistry? =
        joinRegistry ?: registryClient?.let(::RegistryClientEventJoinRegistry)
    private val nearbyDiscovery = NearbyEventDiscoverySession(
        nowEpochMillis = nowEpochMillis,
        coroutineScope = coroutineScope,
        registry = nearbyRegistry ?: registryClient?.let(::RegistryClientNearbyEventRegistry),
        log = joinDiagnostics,
    )

    private val _state = MutableStateFlow<EventJoinUiState>(EventJoinUiState.Idle)
    override val state: StateFlow<EventJoinUiState> = _state.asStateFlow()
    private var currentBluetoothPermissionState = initialBluetoothPermissionState

    /** Assumed on until the host reports otherwise; see [onBluetoothRadioChanged]. */
    private var bluetoothRadioOn = true
    private var standbyPausedForRadio = false
    private var bluetoothPermissionResultHandler: ((BluetoothPermissionState) -> Unit)? = null
    private var undeliveredBluetoothPermissionResult: BluetoothPermissionState? = null
    override val bluetoothPermissionState: BluetoothPermissionState
        get() = currentBluetoothPermissionState
    override val nearbyEventCards: StateFlow<List<NearbyEventCard>> = nearbyDiscovery.cards

    private val _nearbyEventSearchOutcome =
        MutableStateFlow(NearbyEventSearchOutcome.SEARCHING)
    override val nearbyEventSearchOutcome: StateFlow<NearbyEventSearchOutcome> =
        _nearbyEventSearchOutcome.asStateFlow()

    /**
     * Derived from the discovery snapshot rather than tracked separately, so
     * there is one source of truth for it: `NearbyEventCandidates` already
     * carries the flag, and a second copy updated by hand is how it would
     * drift out of step with the cards it belongs to.
     */
    override val nearbyEventsOmitted: StateFlow<Boolean> =
        nearbyDiscovery.candidates
            .map { it.additionalEventsOmitted }
            .stateIn(coroutineScope, SharingStarted.Eagerly, false)

    /**
     * When the current radio search began, by this session's own clock, or
     * `null` while no search is running (beid#463).
     *
     * Set once per search rather than per scan restart: a participant standing
     * in the same doorway is having one experience, and restarting the timer
     * under them would keep the rescue route permanently just out of reach.
     */
    private var nearbyDiscoveryStartedAtEpochMillis: Long? = null

    /**
     * Everything watching for the rescue threshold, as one cancellable job.
     *
     * It holds two children. One wakes at the threshold, needed because the
     * rule is a function of elapsed time and nothing else moves at that
     * instant — a search that finds nothing produces no card updates, so
     * without it the outcome would only be recomputed on an event that by
     * definition never arrives. The other follows the card list, so a
     * candidate that resolves late withdraws a standing offer.
     *
     * One job rather than two fields so that ending a search cannot cancel
     * half of it. The card collector in particular has to die with the search:
     * it is started per search, and leaving it running would add another
     * collector on every stop-start cycle.
     */
    private var rescueEntryJob: Job? = null
    val nearbyEventCandidates: StateFlow<NearbyEventCandidates> = nearbyDiscovery.candidates

    /**
     * Everything barnard's relay verifier is allowed to read, republished on
     * the main thread whenever discovery state or the joined event moves.
     *
     * `@Volatile` because the verifier runs inline on whichever thread the
     * GATT read arrived on. The value is immutable, so a verifier either sees
     * the previous gate state or the next one, never a half-built one.
     */
    @Volatile
    private var relayGateState = ParticipantRelayGateState(
        candidates = nearbyDiscovery.candidates.value,
        verifiedDefinitionsByHash = emptyMap(),
        joinedEventIdHex = null,
    )

    /** The relay verifier, configured on join and cleared on every stop. */
    private val relayVerifier = ParticipantRelayVerifier { relayGateState }

    /** The joined event id in the snapshot read by the relay verifier. */
    internal val publishedRelayGateJoinedEventIdHexForTesting: String?
        get() = relayGateState.joinedEventIdHex

    /** Repeating 30-second wake-up that runs the relay's lease decisions. */
    private var relayCadenceJob: Job? = null

    /**
     * The most recent spec 134 decision, for visibility only. It never feeds a
     * card, a tally, or a phase: hop counts and relay volume say nothing about
     * an event (spec 134, "Security and abuse considerations").
     */
    internal var lastRelayDecision: ParticipantRelayDecision? = null
        private set

    /** Source of truth for the current [ScanPhase] — mirrors [_state]'s payload once `Sensing` is reached. */
    private var scanPhase: ScanPhase = ScanPhase.Idle
    private var scanEventSession = ScanEventSession(UNKNOWN_EVENT_CODE)
    private var discoveryOnlyScanOwned = false
    @Volatile private var disposed = false

    /**
     * Identity of the join verification currently allowed to finish (beid#374).
     * A completion whose owner is no longer this value belongs to a superseded
     * attempt — the user left the event, disposed the session, or started
     * another join while the read was outstanding — and must not join
     * anything. Cleared, never reused, so a late answer can only be discarded.
     */
    private var joinVerificationOwner: Any? = null
    private var windowObservationRuntime by mutableStateOf<WindowObservationRuntime?>(null)
    override val reportSending: ReportSending? get() = windowObservationRuntime?.reportSending
    private var windowAccumulator = injectedWindowAccumulator
    private var pendingWindowDirectory = ledgerFilesDir?.takeIf { injectedWindowAccumulator == null }

    private fun openWindowStorage() {
        val directory = pendingWindowDirectory ?: return
        val runtime = try {
            (windowObservationRuntimeOwner ?: WindowObservationRuntimeOwner()).acquire(
                filesDir = directory,
                cryptography = sensingCryptography,
                nowEpochSeconds = { nowEpochMillis() / 1_000.0 },
                eventJoinRegistry = eventJoinRegistry,
            )
        } catch (error: IOException) {
            // Never replace an unreadable ledger with an empty one.
            logWindowRecoveryFailure(error)
            return
        }
        pendingWindowDirectory = null
        windowAccumulator = runtime.accumulator
        windowObservationRuntime = runtime
        runtime.reportSending.follow(state)
        runtime.startRecovery(boundaryDispatcher)
    }

    /**
     * Set the instant this session's [ScanPhase] first confirms into
     * [ScanPhase.Recording] (a "Proof" exists from that point on) — mirrors
     * iOS's `activeProofId`. `null` means no self-proof/binding is due at
     * session end: the session never reached `Recording`.
     */
    @Volatile private var activeProofId: UUID? = null
    private var firstSightingAt: java.time.Instant? = null

    override val currentProofId: UUID? get() = activeProofId
    private fun hasStoredProof(proofId: UUID): Boolean = proofRecordStore?.recordForId(proofId) != null
    private val _scanSessionMetrics = MutableStateFlow<() -> ScanSessionMetrics>({ ScanSessionMetrics() })
    override val scanSessionMetrics: StateFlow<() -> ScanSessionMetrics> = _scanSessionMetrics.asStateFlow()

    private val _liveRecordStatus = MutableStateFlow(LiveRecordStatus())
    override val liveRecordStatus: StateFlow<LiveRecordStatus> = _liveRecordStatus.asStateFlow()
    private val _scanStopResult = MutableStateFlow<ScanStopResult?>(null)
    override val scanStopResult: StateFlow<ScanStopResult?> = _scanStopResult.asStateFlow()

    private val _stopResultPending = MutableStateFlow(false)
    override val stopResultPending = _stopResultPending.asStateFlow()
    private var pendingStop: Job? = null

    override fun clearScanStopResult() {
        pendingStop = null
        _scanStopResult.value = null
        _stopResultPending.value = false
    }

    override fun finishStopScreen() {
        val sealed = _scanStopResult.value as? ScanStopResult.Sealed ?: return
        if (!hasStoredProof(sealed.recordId)) _scanStopResult.value = ScanStopResult.Stopped(null, sealed.eventName)
    }

    /** Wallet connect+binding lifecycle for the currently recording event — see [EventBindingState]. */
    private val _bindingState = MutableStateFlow<EventBindingState>(EventBindingState.None)
    val bindingStateFlow: StateFlow<EventBindingState> = _bindingState.asStateFlow()
    var bindingState: EventBindingState
        get() = _bindingState.value
        private set(value) { _bindingState.value = value }

    /** Fixed once per binding attempt and reused across the wallet signature and the later owner-key wallet-ack — see [beginBinding]. */
    private var pendingBindingMessage: BindingMessage? = null
    /** Lets the external wallet caller invalidate late SDK callbacks when the session ends. */
    internal var onBindingAttemptInvalidated: (() -> Unit)? = null

    /**
     * Fired exactly once per session, the instant [scanPhase] first confirms
     * into [ScanPhase.Recording] and this session's `Proof` identity
     * ([activeProofId]) is created — mirrors iOS's `onProofCollected`
     * (`ios/Beid/Sensing/SensingCoordinator.swift`). Carries the just-created
     * [activeProofId], the recording session's `eventCode`, and the
     * `peersVerified` count at the moment of confirmation.
     *
     * **Why this exact position (immediately after [activeProofId] is
     * assigned in [onPhaseDecided], before any other side effect) matters:**
     * The collection row is persisted by this callback before the first
     * recording checkpoint. Subsequent detections and Activity backgrounding
     * checkpoint its self-proof range and shared aggregate without signing or
     * ending the live session. Foreground recovery can then finalize that same
     * proof identity after a process death, like iOS's checkpoint path.
     *
     * **Threading, verified (not assumed):** always Android's main thread.
     * This fires from [onPhaseDecided], called from [handleDetection],
     * called from [handleBarnardEvent] — which is [engine]'s `onEvent`
     * (Barnard's `BarnardEngine.onEvent`, `org.levarac.barnard` 0.5.0). No
     * contract for this is documented anywhere in this repository or in
     * barnard's shipped artifact; the answer below comes from disassembling
     * the actual resolved `barnard-0.5.0.aar`'s `classes.jar` in this
     * project's Gradle cache (`javap -p -c org.levarac.barnard.BarnardEngine`):
     * `BarnardEngine` constructs `private val mainHandler =
     * Handler(Looper.getMainLooper())` once in its constructor, and every one
     * of its `emit*` methods (`emitState`, `emitConstraint`, `emitError`,
     * `emitEventInfoHint`, `emitDetection`, `emitRssiUpdate` — the
     * `BarnardEvent.Detection` case this hook cares about included) posts the
     * actual `onEvent.invoke(...)` call through `mainHandler.post { ... }`
     * before returning, regardless of which underlying thread triggered the
     * emit (BLE/GATT callback threads are never the main thread). This is a
     * different callback source than `RegistryClient`, whose completion
     * callbacks run on `Dispatchers.Default` and needed the
     * `coroutineScope.launch { }` wrapping fixed in `1c7db20` — do not assume
     * the two share a dispatcher just because both are Barnard-adjacent.
     */
    var onProofCollected: ((proofId: UUID, session: ScanEventSession, peersVerified: Int) -> Unit)? = null

    /**
     * Fired every time [scanPhase] stays [ScanPhase.Recording] across a
     * detection but its `peersVerified` count changes — mirrors iOS's
     * `onPeersVerifiedChanged`. Never fires on the detection that first
     * confirms `Recording` ([onProofCollected] owns that transition), and
     * never fires while [scanPhase] is anything other than `Recording`
     * both before and after the detection (`EventFound`/`Sensing`/`Idle`/
     * `SignalLost` transitions are excluded by construction — see
     * [onPhaseDecided]).
     *
     * **Threading:** identical guarantee to [onProofCollected] — this also
     * fires from [onPhaseDecided]/[handleDetection]/[handleBarnardEvent],
     * i.e. always on Android's main thread per the verified `BarnardEngine`
     * `mainHandler.post` contract documented on [onProofCollected]'s doc
     * comment; see there for the evidence.
     */
    var onPeersVerifiedChanged: ((proofId: UUID, peersVerified: Int) -> Unit)? = null

    /**
     * Fired whenever this session's self-proof and/or binding on-device
     * record changes existence — from [finalizeSelfProofIfNeeded] right
     * after a self-proof is persisted, and from [completeBinding] right
     * after a binding is persisted. Both booleans are recomputed from the
     * stores this class already holds ([selfProofRecordStore]/
     * [bindingRecordStore]), never from a second store instance over the
     * same file — a second instance would silently miss the other
     * instance's writes, since the underlying `JsonRecordFileStore` loads
     * once at construction.
     *
     * **Threading, verified per call site (not assumed):**
     * - Foreground checkpoint recovery invokes this on the checkpoint worker.
     *   Its store writes stay off main, and ProofRecordingBridge publishes the
     *   recovered record through the thread-safe ProofRecordStore.recordsFlow.
     * - [leaveEvent] and [dispose] hand a frozen session to the
     *   process-owned finalizer. It publishes on the worker, like recovery.
     * - [completeBinding] is called from [WalletBindingFlow]. The pinned
     *   MetaMask SDK invokes request callbacks inline from an AIDL response
     *   stub, so `MetaMaskSdkTransport` explicitly marshals every production
     *   result onto Android's main looper before the flow reaches this method.
     */
    var onProofSignatureStateChanged: ((proofId: UUID, hasSelfProof: Boolean, hasBinding: Boolean) -> Unit)? = null

    init {
        engine.onEvent = ::handleBarnardEvent
        // Definitions are written before the snapshot that reflects them is
        // emitted, so collecting the snapshot picks up both together.
        coroutineScope.launch {
            nearbyDiscovery.candidates.collect { republishRelayGateState(candidates = it) }
        }
        // Relaunch recovery reads storage and, since beid#372, asks the
        // Keystore to sign what it recovers. It ran inside the accumulator's
        // constructor until that PR moved it here. It must not: a signing key
        // can refuse in ways that persist across launches and cannot be
        // prompted for, and the durable draft that triggers it is still on
        // disk every time, so a constructor that signs turns one unusable
        // window into an app that never starts. Off the main thread and
        // outside construction, the same refusal costs one window.
        openWindowStorage()
    }

    /**
     * Rebuilds the immutable value the relay verifier reads. Called on the
     * main thread only.
     */
    private fun republishRelayGateState(
        candidates: NearbyEventCandidates = relayGateState.candidates,
        joinedEventIdHex: String? = relayGateState.joinedEventIdHex,
    ) {
        relayGateState = ParticipantRelayGateState(
            candidates = candidates,
            verifiedDefinitionsByHash = nearbyDiscovery.verifiedDefinitionsByHash(),
            joinedEventIdHex = joinedEventIdHex,
        )
    }

    /**
     * Turns relay on for this session. Called only once permissions are
     * granted for both Scan and Advertise: a device that cannot advertise
     * cannot re-broadcast anything, and offering to would be a lie.
     */
    private fun startParticipantRelay() {
        engine.configureParticipantRelay(relayVerifier)
        relayCadenceJob?.cancel()
        relayCadenceJob = coroutineScope.launch {
            while (true) {
                delay(RELAY_DECISION_BOUNDARY_MILLIS)
                if (stopIfExpired()) return@launch
                engine.advanceParticipantRelay()
            }
        }
    }

    /**
     * Turns relay off. Idempotent, and called from every exit: leaving the
     * event, ending the session, a permission refusal, and disposal. Passing
     * a null verifier is what makes barnard drop the lease, the density
     * handles and the cached envelope.
     */
    private fun stopParticipantRelay() {
        relayCadenceJob?.cancel()
        relayCadenceJob = null
        engine.configureParticipantRelay(null)
        republishRelayGateState(joinedEventIdHex = null)
    }

    override fun withdrawJoinLookup() {
        if (disposed || _state.value != EventJoinUiState.VerifyingRegistry) return
        joinVerificationOwner = null
        endSession(EventJoinUiState.Idle)
    }

    /**
     * Manual event-code join. Asks for permission first and only then reads
     * the registry, because a device that may not scan or advertise cannot
     * take part whatever the registry says, and asking the network about an
     * event the user will not be able to join spends a lookup for nothing.
     *
     * The read is the boundary (beid#374): nothing native starts until it
     * produces a [RegistryVerifiedJoinContext]. A code the operator lookup cannot
     * route, an Event ID whose definition does not verify, a read that is
     * still outstanding, and a deployment with no registry configured all end
     * at [EventJoinUiState.JoinFailed] with no join, no key use and no sensing.
     */
    override fun joinEvent(code: String) {
        if (!canBeginJoin(replaceLookup = true)) return
        joinVerificationOwner = null
        leaveRestForJoin()
        engine.requestPermissions { result ->
            if (disposed || scanPhase != ScanPhase.Idle || _state.value != EventJoinUiState.RequestingPermission) {
                return@requestPermissions
            }
            if (result is BarnardPermissionResult.Granted && result.status.canScan && result.status.canAdvertise) {
                verifyThenJoin(eventCode = code)
            } else {
                stopParticipantRelay()
                endSession(mapPermissionResultToState(result, engine.isBluetoothOn))
            }
        }
    }

    /**
     * The state leaves rest before the last result is cleared. In the other
     * order Home would see "at rest, nothing stopped" and start discovery again.
     */
    private fun leaveRestForJoin() {
        _state.value = EventJoinUiState.RequestingPermission
        clearScanStopResult()
    }

    /** Every way out of a join or a session. A "no" to sending ends with it (beid#951). */
    private fun endSession(state: EventJoinUiState) {
        _state.value = state
        reportSending?.sessionEnded()
    }

    private fun canBeginJoin(replaceLookup: Boolean = false): Boolean =
        !disposed &&
            scanPhase == ScanPhase.Idle &&
            _state.value !is EventJoinUiState.RequestingPermission &&
            (replaceLookup || _state.value !is EventJoinUiState.VerifyingRegistry) &&
            _state.value !is EventJoinUiState.Sensing

    /**
     * Nearby-card join. Same boundary as [joinEvent], one step shorter: the
     * candidate already carries the registry's canonical Event ID, so there is
     * nothing to route. The shared issuer re-checks the live candidate; its
     * matching retained definition supplies the window submission settings
     * without another registry read.
     *
     * The Event ID is passed to `BarnardEngine.joinEvent` verbatim, as it
     * always has been on this path, so it is also this session's event code.
     */
    override fun joinNearbyEvent(eventCodeHashHex: String) {
        if (!canBeginJoin()) return
        leaveRestForJoin()
        engine.requestPermissions { result ->
            if (disposed || scanPhase != ScanPhase.Idle || _state.value != EventJoinUiState.RequestingPermission) {
                return@requestPermissions
            }
            if (result is BarnardPermissionResult.Granted && result.status.canScan && result.status.canAdvertise) {
                // Issued from the candidate as it stands at this moment, not
                // from what a click closure remembered, and with no second
                // registry read: discovery already performed that read to
                // promote this candidate. The shared issuer re-checks now that
                // the promotion still holds and that the definition's window
                // contains this instant. The refresh comes first, as on iOS:
                // the card's last signal can become too old while the
                // permission dialog is open. One clock reading serves both, so
                // a signal cannot expire between the refresh and the check.
                val checkedAtEpochMillis = nowEpochMillis()
                nearbyDiscovery.refresh(checkedAtEpochMillis)
                val nowEpochSeconds = checkedAtEpochMillis / 1_000L
                val context = RegistryVerifiedJoinContext.fromNearbyCandidate(
                    candidates = nearbyDiscovery.candidates.value,
                    eventCodeHashHex = eventCodeHashHex,
                    nowEpochSeconds = nowEpochSeconds,
                )
                if (context == null) {
                    refuseJoinWithoutVerification(
                        eventJoinFailureReasonForJoinEligibility(
                            nearbyCandidateJoinEligibility(
                                candidates = nearbyDiscovery.candidates.value,
                                eventCodeHashHex = eventCodeHashHex,
                                nowEpochSeconds = nowEpochSeconds,
                            ),
                        ),
                    )
                    return@requestPermissions
                }
                prepareWindow(context) {
                    val now = nowEpochMillis()
                    nearbyDiscovery.refresh(now)
                    val current = RegistryVerifiedJoinContext.fromNearbyCandidate(
                        nearbyDiscovery.candidates.value, eventCodeHashHex, now / 1_000L,
                    )
                    if (current == null || current.joinCode != context.joinCode) {
                        refuseJoinWithoutVerification(eventJoinFailureReasonForJoinEligibility(
                            nearbyCandidateJoinEligibility(nearbyDiscovery.candidates.value, eventCodeHashHex, now / 1_000L),
                        ))
                        return@prepareWindow
                    }
                    val evidence = nearbyDiscovery.evidenceForJoin(eventCodeHashHex, current)
                    beginVerifiedJoin(current, evidence?.definitionContext, evidence?.recordingValidUntil)
                    admission?.takeUnless { it.stopped }?.let { readCoverage(it, nowEpochMillis()) }
                }
            } else {
                stopParticipantRelay()
                endSession(mapPermissionResultToState(result, engine.isBluetoothOn))
            }
        }
    }

    /** A refusal decided before any registry read was started. */
    private fun refuseJoinWithoutVerification(
        reason: EventJoinFailureReason,
        eventIdHex: String? = null,
    ) {
        joinVerificationOwner = null
        emitJoinStageDiagnostic(
            joinDiagnostics,
            eventIdHex = eventIdHex,
            stage = "admission",
            outcome = "rejected_${reason.name.lowercase()}",
        )
        stopParticipantRelay()
        endSession(EventJoinUiState.JoinFailed(reason))
    }

    /**
     * Runs the registry read that has to succeed before anything is joined.
     *
     * Both completions are re-entered through [coroutineScope] because
     * `RegistryClient` answers on `Dispatchers.Default` while everything this
     * class mutates is confined to the main thread — the same wrapping the
     * observation-context read has carried since `1c7db20`, kept here rather
     * than removed now that the read decides the join instead of annotating it.
     */
    private fun verifyThenJoin(eventCode: String) {
        val registry = eventJoinRegistry
        val owner = Any()
        joinVerificationOwner = owner
        if (normalizedEventCodeOrNull(eventCode) == null) {
            emitJoinStageDiagnostic(
                joinDiagnostics, eventIdHex = null,
                stage = "registry_resolution", outcome = "rejected_invalid_code",
            )
            refuseJoin(owner, EventJoinFailureReason.VERIFICATION_FAILED)
            return
        }
        if (registry == null) {
            // A deployment with nothing to ask is broken for everyone here and
            // is not improved by finding a network, so it is not reported as a
            // network failure however much it looks like one from the outside.
            emitJoinStageDiagnostic(
                joinDiagnostics, eventIdHex = null,
                stage = "registry_resolution", outcome = "rejected_no_registry",
            )
            refuseJoin(owner, EventJoinFailureReason.VERIFICATION_FAILED)
            return
        }
        _state.value = EventJoinUiState.VerifyingRegistry
        emitJoinStageDiagnostic(
            joinDiagnostics, eventIdHex = null,
            stage = "registry_lookup", outcome = "started", attempt = 1,
        )
        registry.resolveEventId(eventCode) { eventIdHex, errorCode ->
            coroutineScope.launch {
                if (!isCurrentJoinVerification(owner)) return@launch
                val reason = eventJoinFailureReasonForRegistryErrorCode(errorCode)
                emitJoinStageDiagnostic(
                    joinDiagnostics, eventIdHex = eventIdHex, stage = "registry_lookup",
                    outcome = if (eventIdHex != null) "success" else "rejected_${reason.name.lowercase()}",
                    attempt = 1,
                )
                if (eventIdHex == null) {
                    refuseJoin(owner, reason)
                    return@launch
                }
                verifyDefinitionThenJoin(registry, eventCode, eventIdHex, owner)
            }
        }
    }

    private fun verifyDefinitionThenJoin(
        registry: EventJoinRegistry,
        eventCode: String,
        eventIdHex: String,
        owner: Any,
    ) {
        val useTimeEpochSeconds = nowEpochMillis() / 1_000L
        emitJoinStageDiagnostic(
            joinDiagnostics, eventIdHex = eventIdHex,
            stage = "registry_resolution", outcome = "started", attempt = 1,
        )
        registry.resolveEventDefinition(eventIdHex, useTimeEpochSeconds) { resolution, errorCode ->
            coroutineScope.launch {
                if (!isCurrentJoinVerification(owner)) return@launch
                val reason = eventJoinFailureReasonForRegistryErrorCode(errorCode)
                emitJoinStageDiagnostic(
                    joinDiagnostics, eventIdHex = eventIdHex, stage = "registry_resolution",
                    outcome = if (resolution != null) "success" else "rejected_${reason.name.lowercase()}",
                    attempt = 1,
                )
                if (resolution == null) {
                    refuseJoin(owner, reason, eventIdHex = eventIdHex)
                    return@launch
                }
                // Evidence shape (b). This host decides *when* to ask, never
                // whether the answer is good enough: the definition verifying,
                // open admission, validity at use time and — beid#463 — the
                // resolved Event ID actually being the one the pasted code
                // names are all decided in `shared/`, so both platforms answer
                // identically. The clock is read now, after the answer: the
                // event's period can end while the request is open.
                val answeredAtEpochSeconds = nowEpochMillis() / 1_000L
                val context = RegistryVerifiedJoinContext.fromOperatorLookup(
                    joinCode = eventCode,
                    resolution = resolution,
                    nowEpochSeconds = answeredAtEpochSeconds,
                )
                if (context == null) {
                    // Asked rather than assumed. The gate refuses a verified
                    // definition for several different reasons and they are not
                    // interchangeable to the person holding the phone: an
                    // operator that answered with a different event is a
                    // problem with the code they were handed, and telling them
                    // the network failed would send them to fix the wrong thing.
                    refuseJoin(
                        owner,
                        eventJoinFailureReasonForJoinEligibility(
                            operatorLookupJoinEligibility(
                                joinCode = eventCode,
                                resolution = resolution,
                                nowEpochSeconds = answeredAtEpochSeconds,
                            ),
                        ),
                        eventIdHex = eventIdHex,
                    )
                    return@launch
                }
                prepareWindow(context) {
                    val now = nowEpochMillis() / 1_000L
                    val current = RegistryVerifiedJoinContext.fromOperatorLookup(eventCode, resolution, now)
                    if (current == null) {
                        refuseJoinWithoutVerification(eventJoinFailureReasonForJoinEligibility(
                            operatorLookupJoinEligibility(eventCode, resolution, now),
                        ), eventIdHex)
                        return@prepareWindow
                    }
                    beginVerifiedJoin(current, recordingUntil = resolution.recordingValidUntil)
                }
            }
        }
    }

    /** Queue behind recovery without taking the accumulator monitor on main.
     * The candidate or operator answer must still authorize admission when we resume. */
    private fun prepareWindow(context: RegistryVerifiedJoinContext, admit: () -> Unit) {
        val runtime = windowObservationRuntime
        if (runtime == null) {
            joinVerificationOwner = null
            admit()
            return
        }
        val owner = Any()
        joinVerificationOwner = owner
        runtime.transitions.submit(boundaryDispatcher) {
            val ready = try {
                runtime.beginEvent(context.joinCode)
            } catch (error: Exception) {
                logWindowRecoveryFailure(error)
                false
            }
            coroutineScope.launch {
                if (disposed || joinVerificationOwner !== owner) return@launch
                joinVerificationOwner = null
                if (ready) admit() else refuseJoinWithoutVerification(EventJoinFailureReason.VERIFICATION_FAILED)
            }
        }
    }

    private fun isCurrentJoinVerification(owner: Any): Boolean =
        !disposed && joinVerificationOwner === owner && _state.value == EventJoinUiState.VerifyingRegistry

    /**
     * The one refusal. Every way a join can fail to prove itself lands here so
     * the surface cannot be left waiting on an answer that will never come.
     */
    private fun refuseJoin(owner: Any, reason: EventJoinFailureReason, eventIdHex: String? = null) {
        if (disposed || joinVerificationOwner !== owner) return
        joinVerificationOwner = null
        emitJoinStageDiagnostic(
            joinDiagnostics,
            eventIdHex = eventIdHex,
            stage = "admission",
            outcome = "rejected_${reason.name.lowercase()}",
        )
        stopParticipantRelay()
        endSession(EventJoinUiState.JoinFailed(reason))
    }

    /**
     * The whole native join sequence, and the only place it exists.
     *
     * Taking [RegistryVerifiedJoinContext] rather than a `String` is what makes
     * beid#374's boundary a compile-time one: joining, using the event signing
     * key, recording and relaying are reachable only through this method, and
     * this method cannot be called with an event code that has not been
     * through the registry.
     *
     * The relay gate opens here, together with the join, for the reason it
     * previously opened on a late callback: this is the point where the joined
     * event has a canonical ID that came from this host's own authenticated
     * registry read. That ID is now known before the join rather than after
     * it, so the window where the session was joined but unnameable is gone.
     */
    private fun beginVerifiedJoin(
        context: RegistryVerifiedJoinContext,
        definition: EventDefinitionContext? = context.definition,
        recordingUntil: Long? = null,
    ) {
        // Verify and cache the owner key before collecting anything that needs
        // a self-proof. The production provider uses this verified keypair for
        // all subsequent signatures, without another storage read.
        try {
            sensingCryptography.ownerPublicKey()
        } catch (error: OwnerKeyUnavailableException) {
            emitJoinStageDiagnostic(
                joinDiagnostics,
                eventIdHex = context.eventIdHex,
                stage = "admission",
                outcome = "rejected_owner_key_unavailable",
            )
            stopParticipantRelay()
            endSession(EventJoinUiState.OwnerKeyUnavailable(error.failure))
            return
        }
        emitJoinStageDiagnostic(
            joinDiagnostics,
            eventIdHex = context.eventIdHex,
            stage = "admission",
            outcome = "admitted",
        )
        val period = RecordingPeriod(
            context.eventIdHex, context.definitionValidFromEpochSeconds, context.definitionValidUntilEpochSeconds,
        ).extending(context.eventIdHex, context.definitionValidFromEpochSeconds,
            recordingUntil ?: context.definitionValidUntilEpochSeconds)
        admission = Admission(
            period, nowEpochMillis(),
            WindowObservationContext(
                eventCode = context.joinCode,
                eventIdHex = context.eventIdHex,
                eventDefinitionDigestHex = context.definitionHashHex,
                definitionPeriod = context.definitionValidFromEpochSeconds..context.definitionValidUntilEpochSeconds,
                // Both join paths derive settings from the definition verified
                // for this join. The writer persists them when the window opens.
                submissionConfiguration = definition?.let {
                    org.levarac.parallax.submission.createSubmissionOperatorConfigurationFromEventDefinition(it)
                },
            ),
        )
        val prepared = windowObservationRuntime
        if (prepared == null) openSessionWindows() else prepared.updateContext(admission?.windowContext)
        engine.joinAndStart(context)
        discoveryOnlyScanOwned = false
        startParticipantRelay()
        republishRelayGateState(joinedEventIdHex = context.eventIdHex)
        startSensing(
            ScanEventSession(
                eventCode = context.joinCode,
                eventName = context.eventName,
                eventIdHex = context.eventIdHex,
            ),
        )
        reconcileRecordingPeriod(onResume = false)
    }

    private fun withWindowAccumulator(action: WindowObservationAccumulator.() -> Unit) {
        val accumulator = windowAccumulator ?: return
        windowObservationRuntime?.afterRecovery { accumulator.action() } ?: accumulator.action()
    }

    private fun openSessionWindows() {
        openWindowStorage()
        val context = admission?.windowContext ?: return
        val runtime = windowObservationRuntime ?: return
        runtime.afterRecovery {
            runtime.beginEvent(context.eventCode)
            runtime.updateContext(context)
        }
    }

    private class Admission(var period: RecordingPeriod, joinedAt: Long, val windowContext: WindowObservationContext) {
        var lastWindowAttempt: Long? = null
        var nextRead = period.nextReadAfterJoin(joinedAt)
        var stopped = false
        /** A Stop that finds the period over leaves the close to the expiry job, which then answers it. */
        var stopRequested = false
        var stopBackupAttempted = false
        var wake: Job? = null
    }

    private var admission: Admission? = null
    private var detectionSpan: DetectionSpan? = null

    // Registry callbacks can arrive off the main thread. Apply verified coverage
    // under the same lock as the expiry decision, even if the UI thread is asleep.
    private fun readCoverage(owner: Admission, now: Long) {
        val registry = eventJoinRegistry ?: return
        val period = synchronized(owner) { owner.period }
        if (period.hasEnded(now / 1000L)) return
        registry.resolveEventDefinition(period.eventId, now / 1000L) { answer, _ ->
            if (answer == null || !answer.isSuccess) return@resolveEventDefinition
            val context = answer.context ?: return@resolveEventDefinition
            val until = answer.recordingValidUntil ?: return@resolveEventDefinition
            synchronized(owner) {
                val old = owner.period
                if (owner.stopped) return@resolveEventDefinition
                owner.period = old.applyingReply(
                    context.eventIdHex, context.validFrom.value, until, nowEpochMillis() / 1000L
                )
                if (owner.period === old) return@resolveEventDefinition
            }
            coroutineScope.launch {
                if (admission !== owner) return@launch
                val updated = synchronized(owner) { owner.period }
                owner.nextRead = updated.nextReadAfterJoin(nowEpochMillis())
                reconcileRecordingPeriod(onResume = false)
            }
        }
    }

    internal fun reconcileRecordingPeriod(onResume: Boolean = true) {
        val owner = admission ?: return
        owner.wake?.cancel()
        val now = nowEpochMillis()
        val period = synchronized(owner) {
            if (owner.stopped) return
            if (owner.period.hasEnded(now / 1000L)) owner.stopped = true
            owner.period
        }
        if (owner.stopped) {
            engine.stopAutomaticOperation()
            stopParticipantRelay()
            // Barnard posts detections to the main queue. Let callbacks already
            // posted before the radio stopped enter the record before sealing it.
            coroutineScope.launch {
                kotlinx.coroutines.yield()
                if (admission === owner) finishLeaving(owner.stopRequested)
            }
            return
        }
        val due = owner.nextRead?.let { now >= it } == true
        if (due) owner.nextRead = null
        val next = owner.nextRead ?: if (period.validUntil < Long.MAX_VALUE / 1000L) {
            (period.validUntil + 1) * 1000L
        } else Long.MAX_VALUE
        owner.wake = coroutineScope.launch {
            delay(next - now)
            if (admission === owner) reconcileRecordingPeriod(onResume = false)
        }
        if (due || (onResume && now / 1000L >= period.refreshAt)) readCoverage(owner, now)
    }

    // A main-queue callback can beat the delayed timer after sleep or a clock jump.
    private fun stopIfExpired(): Boolean {
        val owner = admission ?: return false
        if (owner.stopped) return true
        val expired = synchronized(owner) { owner.period.hasEnded(nowEpochMillis() / 1000L) }
        if (!expired) return false
        reconcileRecordingPeriod(onResume = false)
        return owner.stopped
    }

    private fun clearAdmission() {
        val owner = admission ?: return
        admission = null
        owner.wake?.cancel()
        synchronized(owner) { owner.stopped = true }
    }

    private fun startSensing(session: ScanEventSession) {
        resetSessionState()
        scanEventSession = session
        scanPhase = applyStartSensing()
        _state.value = EventJoinUiState.Sensing(scanPhase)
    }

    private fun handleBarnardEvent(event: BarnardEvent) {
        if (disposed) return
        if (stopIfExpired() && event !is BarnardEvent.Detection) return
        when (event) {
            is BarnardEvent.EventInfoHint -> {
                val hint = event.hint
                nearbyDiscovery.recordHint(
                    peripheralId = hint.peripheralId,
                    eventDisplayName = hint.eventInfo.eventDisplayName,
                    eventCodeHash = hint.eventInfo.eventCodeHash,
                    census = hint.eventInfo.census,
                    additionalNamesOmitted = hint.additionalNamesOmitted,
                    additionalEventsOmitted = hint.additionalEventsOmitted,
                )
            }
            is BarnardEvent.EventInfoEnvelopeV2 -> {
                handleEventInfoEnvelopeV2(event.envelope)
            }
            is BarnardEvent.RelayDecision -> {
                handleRelayDecision(event.relay)
            }
            is BarnardEvent.Detection -> {
                val detection = event.detection
                admission?.let { owner ->
                    val period = synchronized(owner) { owner.period }
                    if (!period.contains(Math.floorDiv(detection.timestampMs, 1000L))) return
                }
                handleDetection(
                    enin = detection.enin,
                    rpid = detection.rpid,
                    detectedDisplayId = detection.detectedDisplayId,
                    reporterRpid = detection.reporterRpid,
                    observedAtMillis = detection.timestampMs,
                )
                // A SIBLING call after handleDetection (iOS beid#652), never an
                // argument to it: signal strength stays out of lexical scope
                // everywhere a record is built. No ENIN is passed either.
                handleSignalStrength(detection.rssi, detection.detectedDisplayId, detection.timestampMs)
            }
            is BarnardEvent.RssiUpdate -> {
                val update = event.update
                handleSignalStrength(update.rssi, update.detectedDisplayId, update.timestampMs)
            }
            else -> Unit
        }
    }

    /**
     * Mirrors iOS's `SensingCoordinator.handleEventInfoEnvelopeV2`.
     *
     * A receipt that is not `RADIO_SELF_VERIFIED` becomes no candidate:
     * barnard's `verify` returns nothing for both a malformed container and a
     * bad signature, so an unverified receipt has no event-code hash, no
     * display name, and nothing to describe. It is counted rather than
     * silently discarded, so the drop stays observable.
     *
     * The raw container travels with the verified receipt because spec 134
     * re-broadcast is signature-preserving: the relay serves these exact bytes
     * with only `relayHopCount` changed.
     *
     * The agreement closure handed downstream is barnard's own pure
     * comparison bound to this envelope. This host never re-implements it, and
     * never assigns `REGISTRY_VERIFIED` itself outside the shared reducer.
     */
    /**
     * Records the latest spec 134 decision so relay is observable at all.
     *
     * Visibility only. Nothing downstream reads it, and nothing may: a relayed
     * candidate is an ordinary card, its hop count is never shown, and relay
     * volume is never evidence about an event.
     */
    internal fun handleRelayDecision(event: BarnardRelayDecisionEvent) {
        lastRelayDecision = ParticipantRelayDecision(
            decision = event.decision,
            payloadDigestHex = event.payloadDigest
                .joinToString("") { "%02x".format(it.toInt() and 0xff) },
            hop = event.hop,
            reason = event.reason,
        )
    }

    private fun handleEventInfoEnvelopeV2(event: BarnardEventInfoEnvelopeV2Event) {
        val envelope = event.verifiedEnvelope
        if (envelope == null) {
            nearbyDiscovery.recordUnverifiedEnvelope()
            return
        }
        nearbyDiscovery.recordRadioSelfVerifiedEnvelope(
            peripheralId = event.peripheralId,
            eventDisplayName = envelope.eventDisplayName,
            eventCodeHash = envelope.eventCodeHash,
            rawContainer = event.rawContainer,
            relayHopCount = envelope.relayHopCount,
            relayExpiresAtEnin = envelope.relayExpiresAtEnin,
            eninSeconds = envelope.eninSeconds,
            verifiedEventIdHex = envelope.eventId.joinToString("") { "%02x".format(it.toInt() and 0xff) },
        ) { definition -> BarnardB005EnvelopeV2.registryAgreement(envelope, definition) is BarnardRegistryAgreement.Agrees }
    }

    /**
     * Only an admitted session counts detections. [startSensing] leaves
     * [ScanPhase.Idle] before publishing [EventJoinUiState.Sensing]. Within
     * that session, [applyPhaseDecision] handles the current phase, including
     * signal loss.
     */
    private fun handleDetection(
        enin: Long,
        rpid: String,
        detectedDisplayId: String?,
        reporterRpid: String?,
        observedAtMillis: Long,
    ) {
        // No joined session, no counting and no phase (beid#374). The radio
        // keeps delivering detections whether or not this device joined --
        // discovery scanning runs before any join and continues after a
        // refused one -- and before this guard existed every one of them ran
        // the accounting and then published `Sensing`, so a join the gate had
        // just refused still produced a recording session on screen. The gate
        // decides whether a session exists; detections only advance one that
        // already does.
        if (_state.value !is EventJoinUiState.Sensing) return

        val second = observedAtMillis / 1000.0
        val previousSpan = detectionSpan
        val span = previousSpan?.including(second) ?: DetectionSpan(second, second)
        detectionSpan = span
        // Live session timing starts on delivery. The saved span uses radio timestamps.
        if (firstSightingAt == null) firstSightingAt = Instant.ofEpochMilli(nowEpochMillis())

        val previousProofId = activeProofId
        val previousEninStart = accounting.firstWindowEnin
        val previousEninEnd = accounting.lastWindowEnin
        val distinctDeviceCountChanged = accounting.record(enin = enin, rpid = rpid, detectedDisplayId = detectedDisplayId)
        if (BuildConfig.DEBUG) {
            logRuntimeDiagnostic("peer_detection co_present=${accounting.coPresentDeviceCount} distinct=${accounting.distinctDeviceCount}")
        }
        val observationAccepted = aggregationRuntime.recordObservation(enin, rpid, detectedDisplayId)
        // As iOS's recordDeviceIdentity: after every observation, accepted or not.
        sigilPresence.topUpTokens()
        // Display-only liveness (iOS recordDeviceIdentity -> rememberDetectedDevice):
        // a sibling of the counting above, read by nothing that records.
        normalizedDisplayIdOrNull(detectedDisplayId)?.let { radarLastHeard.remember(it, observedAtMillis) }
        publishRadarPeers()
        val aggregateSnapshot = aggregationRuntime.snapshotAggregate()
        _scanSessionMetrics.value = { ScanSessionMetrics(aggregateSnapshot()) }

        val session = when (val phase = scanPhase) {
            is ScanPhase.EventFound -> phase.session
            is ScanPhase.Recording -> phase.session
            is ScanPhase.SignalLost -> phase.session
            ScanPhase.Sensing -> scanEventSession
            // Exhaustive fallback. Detections outside a session return at the guard above.
            ScanPhase.Idle -> ScanEventSession(eventCode = UNKNOWN_EVENT_CODE)
        }

        val previousPhase = scanPhase
        scanPhase = applyPhaseDecision(
            currentPhase = scanPhase,
            session = session,
            coPresentDeviceCount = accounting.coPresentDeviceCount,
            distinctDeviceCount = accounting.distinctDeviceCount,
            distinctDeviceCountChanged = distinctDeviceCountChanged,
            eventConfirmThreshold = eventConfirmThreshold,
        )
        onPhaseDecided(previousPhase)
        // Read again each time: a failed first save is retried at a later detection.
        _liveRecordStatus.value = LiveRecordStatus(
            firstSightingAt = firstSightingAt,
            recordIsStored = activeProofId?.let(::hasStoredProof) ?: false,
        )
        // The proof identity and range can change even when the aggregate is full.
        val checkpointChanged = observationAccepted || previousProofId != activeProofId ||
            previousSpan == null || previousSpan.first != span.first || previousSpan.last != span.last ||
            previousEninStart != accounting.firstWindowEnin || previousEninEnd != accounting.lastWindowEnin
        if (checkpointChanged) {
            admission?.stopBackupAttempted = false
            sessionCheckpointWriter?.let { writer -> currentSessionCheckpoint()?.let(writer::schedule) }
        }
        if (pendingWindowDirectory != null) {
            admission?.let { session ->
                if (session.lastWindowAttempt != enin) {
                    session.lastWindowAttempt = enin
                    openSessionWindows()
                }
            }
        }
        val recording = scanPhase is ScanPhase.Recording
        val eventCode = engine.getCurrentEventCode()
        val proofId = activeProofId
        withWindowAccumulator {
            observe(enin, rpid, reporterRpid, recording, eventCode, proofId)
        }
        _state.value = EventJoinUiState.Sensing(scanPhase)
    }

    /**
     * Threshold-confirm (mirrors iOS's `beginRecording`): the instant
     * [scanPhase] first confirms into [ScanPhase.Recording] — i.e. this
     * exact detection is the one [applyPhaseDecision] reports via
     * `result.confirmedEvent` — creates this session's "Proof" identity
     * ([activeProofId]) and marks the event [EventBindingState.PendingConnect]
     * for the next binding opportunity. A no-op on every other transition,
     * including staying in/updating [ScanPhase.Recording].
     */
    private fun onPhaseDecided(previousPhase: ScanPhase) {
        val recording = scanPhase as? ScanPhase.Recording ?: return
        if (previousPhase is ScanPhase.Recording) {
            if (previousPhase.peersVerified != recording.peersVerified) {
                activeProofId?.let { onPeersVerifiedChanged?.invoke(it, recording.peersVerified) }
            }
            return
        }
        activeProofId = UUID.randomUUID()
        ProcessSessionCheckpointProofs.add(activeProofId!!)
        onProofCollected?.invoke(activeProofId!!, recording.session, recording.peersVerified)
        bindingState = EventBindingState.PendingConnect(recording.session)
    }

    /** Mirrors iOS's `currentBindingEvent` — the session self-proof/binding read from once [scanPhase] implies an active recording. */
    private fun currentRecordingSession(): ScanEventSession? = when (val phase = scanPhase) {
        is ScanPhase.Recording -> phase.session
        is ScanPhase.SignalLost -> phase.session
        else -> null
    }

    override fun simulateSignalLost() {
        if (_state.value !is EventJoinUiState.Sensing) return
        scanPhase = applySignalLost(scanPhase)
        _state.value = EventJoinUiState.Sensing(scanPhase)
    }

    override fun resumeSensing() {
        if (_state.value !is EventJoinUiState.Sensing) return
        scanPhase = applyResumeSensing(scanPhase)
        _state.value = EventJoinUiState.Sensing(scanPhase)
    }

    /**
     * Mirrors iOS's `SensingCoordinator.leaveEvent()` (`engine.leaveEvent()`
     * + resetting `joinedEventCode`), adapted for this class's richer local
     * state. iOS's version is minimal because `joinedEventCode: String?` is
     * its only local session bookkeeping; this class additionally carries
     * [scanPhase] and [accounting], so a bare `engine.leaveEvent()` call
     * alone would leave both stale (still reporting a [ScanPhase]/[state] as
     * if a session were active). [applyStopSensing] is the same "any phase ->
     * IDLE" shared-authorized transition [dispose] already uses — reusing it
     * here (rather than deciding a new transition) keeps the resulting phase
     * decision inside the existing shared-owned contract instead of inventing
     * a second one.
     *
     * **Why this also finalizes self-proof today, and why that is not a
     * permanent fact about `leaveEvent()` itself:** the lifecycle wiring
     * (native decides where a session ends) is not what makes this correct
     * — it is the current product answer to "does leaving an event end the
     * session?" On iOS, no: `SensingCoordinator.leaveEvent()` clears the
     * joined event code and hands control back to passive nearby-event
     * discovery: `engine.leaveEvent()` does not stop scanning, and
     * `clearNearbyEventDiscovery()` only clears now-stale *candidates*, not
     * discovery itself — sensing continues, just unattached to any one
     * event. On Android, yes, because that discovery-mode continuation does
     * not exist yet: [leaveEvent] already fully resets [scanPhase] to
     * `Idle` via [applyStopSensing] and clears [nearbyDiscovery], so leaving
     * an event and ending the session are, today, the same act by
     * construction — there is no "leave this event, keep looking for
     * another" path for self-proof finalization to wrongly interrupt.
     *
     * **Revisit condition**: issue #141 (participation surface replacing
     * manual `EventCode` entry with event cards and zero-tap auto-start)
     * is what would give Android that discovery-mode continuation. Once it
     * lands, a user leaving one event to look for another would have this
     * function silently seal their self-proof mid-stream — at that point,
     * [finalizeSelfProofIfNeeded] must move off [leaveEvent] and onto
     * whatever function actually ends the session then (mirroring iOS's
     * own split, where finalization lives on `stopSensing()`/`reset()`,
     * not on `leaveEvent()`). Do not assume this call site is still correct
     * once #141 lands without rechecking it.
     */
    override fun leaveEvent() {
        if (disposed) return
        admission?.stopRequested = true
        if (stopIfExpired()) {
            // Expiry yields to detections already posted by the radio. Protect
            // everything received so far before returning from an explicit Stop.
            val owner = admission ?: return
            if (!owner.stopBackupAttempted) {
                checkpointSession()
                owner.stopBackupAttempted = true
            }
            return
        }
        finishLeaving(stopRequested = true)
    }

    /** Every close of a session. Only one that a Stop asked for publishes a [scanStopResult]. */
    private fun finishLeaving(stopRequested: Boolean) {
        val backupAttempted = admission?.stopBackupAttempted == true
        clearAdmission()
        val stateAtStop = _state.value
        val attemptedRecordId = activeProofId
        // The reset below clears all of this, and the result comes after it.
        val endedSession = SealedSession(
            eventCode = scanEventSession.eventCode,
            detectedDeviceCount = accounting.distinctDeviceCount,
            firstDetectionAt = detectionSpan?.first?.let(::instantOfSeconds),
            lastDetectionAt = detectionSpan?.last?.let(::instantOfSeconds),
            evaluateMetrics = _scanSessionMetrics.value,
        )
        onBindingAttemptInvalidated?.invoke()
        // A verification still in flight belongs to the session being left.
        // Dropping its owner is what stops its answer from joining an event
        // the user has already walked away from.
        joinVerificationOwner = null
        val handoff = Job()
        val runtime = windowObservationRuntime
        val close = if (scanPhase != ScanPhase.Idle && runtime != null) {
            val closeWindow = runtime.prepareClose()
            runtime.transitions.submit(boundaryDispatcher) {
                handoff.join()
                try {
                    closeWindow()
                } catch (error: Exception) {
                    logWindowRecoveryFailure(error)
                }
            }
        } else {
            if (runtime == null) windowAccumulator?.close()
            null
        }
        val finalization = finalizeSelfProofIfNeeded(close ?: handoff.takeIf { sessionCheckpointWriter != null }, backupAttempted)
        engine.leaveEvent()
        stopParticipantRelay()
        discoveryOnlyScanOwned = false
        nearbyDiscovery.reset()
        // beid#463. Leaving an event ends the search too, and this function's
        // own contract below says that leaving and ending the session are
        // today the same act — so the rescue clock has to end here exactly as
        // it does in `stopNearbyEventDiscovery`. Without this the participant
        // returns to the join surface and finds the rescue route already
        // standing, timed from a search that finished before they ever joined:
        // the radio is given no chance to look, and the screen says looking
        // has already failed. The stale start time also survives re-entry,
        // because `beginRescueEntryCountdown` treats a non-null start as a
        // countdown already running and returns.
        endRescueEntryCountdown()
        scanPhase = applyStopSensing()
        resetSessionState()
        // A queued signature is undecided until the finalizer reads it back.
        // A later join or dismissal must not inherit this result.
        if (stopRequested) when (stateAtStop) {
            is EventJoinUiState.Sensing -> {
                val eventName = scanEventSession.eventName
                if (finalization == null || finalization.isCompleted) {
                    _scanStopResult.value = scanStopResultFor(attemptedRecordId, eventName, endedSession)
                } else {
                    pendingStop = finalization
                    _stopResultPending.value = true
                    coroutineScope.launch {
                        finalization.join()
                        if (!disposed && pendingStop === finalization) {
                            pendingStop = null
                            _scanStopResult.value = scanStopResultFor(attemptedRecordId, eventName, endedSession)
                            _stopResultPending.value = false
                        }
                    }
                }
            }
            // No event is joined yet; `scanEventSession` still holds the one before.
            EventJoinUiState.RequestingPermission, EventJoinUiState.VerifyingRegistry ->
                _scanStopResult.value = ScanStopResult.Stopped(recordId = null, eventName = null)
            EventJoinUiState.Idle, EventJoinUiState.PermissionDenied, is EventJoinUiState.BluetoothUnavailable,
            is EventJoinUiState.JoinFailed, is EventJoinUiState.OwnerKeyUnavailable,
            -> Unit
        }
        endSession(EventJoinUiState.Idle)
        afterLeave { handoff.complete() }
    }

    private fun instantOfSeconds(seconds: Double): Instant = Instant.ofEpochMilli(Math.round(seconds * 1000))

    /**
     * Reads both stores after finalizing. The return value of
     * [finalizeSelfProofIfNeeded] would not do: it is `null` when the self-proof
     * was stored but a later save step failed.
     */
    private fun scanStopResultFor(attemptedRecordId: UUID?, eventName: String?, endedSession: SealedSession): ScanStopResult {
        val storedRecordId = attemptedRecordId?.takeIf(::hasStoredProof)
        val outcome = stopOutcome(
            attemptedRecordId = attemptedRecordId?.toString(),
            signedRecordId = attemptedRecordId?.let { selfProofRecordStore.recordForProofId(it)?.proofId }?.toString(),
            storedRecordId = storedRecordId?.toString(),
            hasExplainingAlert = false,
        )
        return when (outcome) {
            StopOutcome.SEALED -> ScanStopResult.Sealed(checkNotNull(storedRecordId), eventName, endedSession)
            StopOutcome.NO_RECORD_SAVED -> ScanStopResult.NoRecordSaved(eventName)
            StopOutcome.STOPPED -> ScanStopResult.Stopped(storedRecordId, eventName)
        }
    }

    /**
     * Freeze all per-recording inputs before reset. The last backup is the
     * only synchronous write. Disposal cannot cancel the accepted work or
     * release its proof ID to recovery before the final read-back.
     */
    private fun finalizeSelfProofIfNeeded(after: Job? = null, backupAttempted: Boolean = false): Job? {
        val proofId = activeProofId ?: return null
        val writer = sessionCheckpointWriter
        val snapshot = currentSessionCheckpoint()
        val bridge = proofRecordingBridge?.detachEndingSession()
        val presence = sigilPresence
        writer?.recordingEnded()
        if (!backupAttempted && writer != null && snapshot != null) {
            try {
                writer.flush(snapshot)
            } catch (error: Exception) {
                // The last durable range still wins. Without one we can
                // finish from the captured snapshot while the process lives.
                logSessionCheckpointFailure("write", error)
            }
        }
        return checkpointSerialization.finalizers.submit(boundaryDispatcher) {
            try {
                after?.join()
                bridge?.let { checkpointSerialization.serialized { it.onProofSessionEnding(proofId) } }
                if (snapshot == null) return@submit
                persistSigilPresenceIfNeeded(proofId, presence)
                var readable = true
                val durable = writer?.serialized {
                    try {
                        sessionCheckpointStore!!.load(proofId)
                    } catch (error: Exception) {
                        logSessionCheckpointFailure("load", error)
                        readable = false
                        null
                    }
                }
                finalizeSessionCheckpoint(durable ?: snapshot(), clearCheckpoint = readable, endingBridge = bridge)
            } catch (error: Exception) {
                logSessionCheckpointFailure("finalize", error)
            } finally {
                ProcessSessionCheckpointProofs.remove(proofId)
            }
        }
    }

    /** Saves evidence only: no window close, signature, phase change, or radio effect. */
    internal fun checkpointSession() {
        if (disposed) return
        try {
            sessionCheckpointWriter?.let { writer -> currentSessionCheckpoint()?.let(writer::flush) }
        } catch (error: Exception) {
            logSessionCheckpointFailure("write", error)
        }
    }

    private fun currentSessionCheckpoint(): (() -> SessionCheckpoint)? {
        val proofId = activeProofId ?: return null
        val session = currentRecordingSession() ?: return null
        val eninStart = accounting.firstWindowEnin ?: return null
        val eninEnd = accounting.lastWindowEnin ?: return null
        val aggregate = aggregationRuntime.snapshotAggregate()
        val span = detectionSpan
        return {
            SessionCheckpoint(proofId, session.eventCode, eninStart, eninEnd, aggregate(),
                eventName = session.eventName, eventIdHex = session.eventIdHex,
                firstDetectionMillis = span?.let { Math.round(it.first * 1000) },
                lastDetectionMillis = span?.let { Math.round(it.last * 1000) })
        }
    }

    // The signed range may under-claim back to the last durable checkpoint; it is
    // never inverted, never cuts short a live session, and neither end goes beyond
    // a window that was observed. Windows between the ends count as part of the
    // range even if nothing was observed in them.
    private fun finalizeSessionCheckpoint(
        checkpoint: SessionCheckpoint,
        clearCheckpoint: Boolean = true,
    ): SelfProofRecord? = finalizeSessionCheckpoint(checkpoint, clearCheckpoint, null)

    private fun finalizeSessionCheckpoint(
        checkpoint: SessionCheckpoint,
        clearCheckpoint: Boolean,
        endingBridge: ProofRecordingBridge?,
    ): SelfProofRecord? {
        val proofId = checkpoint.proofId
        val preparedAggregate = runCatching {
            sessionAggregateSnapshotStore?.prepare(proofId, checkpoint.aggregate)
        }
        val preparedProof = runCatching {
            if (selfProofRecordStore.recordForProofId(proofId) != null) null else {
                val eventIdHash = EventIdHash.compute(checkpoint.eventCode)
                val eventSigningPublicKey = sensingCryptography.eventSigningPublicKey(checkpoint.eventCode)
                val ownerPublicKey = sensingCryptography.ownerPublicKey()
                sensingCryptography.signSelfProof(
                    eventIdHash, eventSigningPublicKey, checkpoint.eninStart, checkpoint.eninEnd,
                )?.let { signature ->
                    SelfProofRecord(
                        proofId = proofId, eventCode = checkpoint.eventCode,
                        eventIdHash = eventIdHash, eventSigningPublicKey = eventSigningPublicKey,
                        eninStart = checkpoint.eninStart, eninEnd = checkpoint.eninEnd,
                        ownerPublicKey = ownerPublicKey, signature = signature,
                    )
                }
            }
        }
        return checkpointSerialization.serialized {
            val aggregatePersistence = preparedAggregate.mapCatching { prepared ->
                prepared?.let { sessionAggregateSnapshotStore!!.persistPrepared(it) }
            }
            // Another finalizer may have committed while this one was signing.
            if (selfProofRecordStore.recordForProofId(proofId) == null) {
                preparedProof.getOrThrow()?.also(selfProofRecordStore::add) ?: return@serialized null
            }
            val record = selfProofRecordStore.recordForProofId(proofId) ?: return@serialized null
            val binding = bindingRecordStore.recordForProofId(proofId)
            val rows = proofRecordStore ?: proofRecordsFile?.let {
                checkpointRuntimeOwner.proofRecordStore(it).also { shared -> proofRecordStore = shared }
            }
            try {
                rows?.let {
                    if (it.recordForId(proofId) == null) {
                        // A checkpoint contains no collection timestamp, but it always
                        // names its lowest window, which is not the first one seen if
                        // the clock moved back. The start of that window dates the
                        // rebuilt row; the signature can be made days later.
                        val firstWindowStart = java.time.Instant.ofEpochSecond(
                            checkpoint.eninStart * BARNARD_ENGINE_ENIN_SECONDS,
                        )
                        it.add(ProofRecord(proofId, checkpoint.eventCode, firstWindowStart, checkpoint.aggregate.deviceCount,
                            hasSelfProof = true, hasBinding = binding != null,
                            eventName = checkpoint.eventName, eventIdHex = checkpoint.eventIdHex,
                            firstDetectionMillis = checkpoint.firstDetectionMillis,
                            lastDetectionMillis = checkpoint.lastDetectionMillis))
                    } else {
                        it.updateSignatureState(proofId, true, binding != null,
                            minimumPeersVerified = checkpoint.aggregate.deviceCount,
                            eventName = checkpoint.eventName, eventIdHex = checkpoint.eventIdHex,
                            firstDetectionMillis = checkpoint.firstDetectionMillis,
                            lastDetectionMillis = checkpoint.lastDetectionMillis)
                    }
                }
            } catch (error: IOException) {
                // Recovery of an older session must not use up this session's
                // one warning. The failure goes on and keeps the checkpoint.
                endingBridge?.onSignedRecordWriteFailed(error)
                throw error
            }
            onProofSignatureStateChanged?.invoke(proofId, true, binding != null)
            // A failed aggregate write must retain the checkpoint, independently of signing.
            aggregatePersistence.getOrThrow()
            // Cached presence or a suspended store's no-op is not durable evidence.
            // Read every derived artifact from disk under the same session transaction.
            if (clearCheckpoint && sessionCheckpointStore != null) {
                val snapshots = requireNotNull(sessionAggregateSnapshotStore)
                val collection = requireNotNull(rows)
                check(!selfProofRecordStore.isPersistenceSuspended && !snapshots.isPersistenceSuspended &&
                    !collection.isPersistenceSuspended && !bindingRecordStore.isPersistenceSuspended)
                check(selfProofRecordStore.readBackRecordForProofId(proofId) == record)
                val aggregateRecord = requireNotNull(snapshots.records.singleOrNull { it.proofId == proofId })
                check(snapshots.readBackRecordForProofId(proofId) == aggregateRecord)
                if (binding != null) check(bindingRecordStore.readBackRecordForProofId(proofId) == binding)
                val row = requireNotNull(collection.recordForId(proofId))
                check(row.eventCode == checkpoint.eventCode && row.hasSelfProof && row.hasBinding == (binding != null))
                check(collection.readBackRecordForId(proofId) == row)
                sessionCheckpointStore.clear(proofId)
            }
            record
        }
    }

    private suspend fun reconcileSessionCheckpoints() {
        val store = sessionCheckpointStore ?: return
        val writer = sessionCheckpointWriter ?: return
        val recoveryContext = currentCoroutineContext()
        val proofIds = try {
            store.proofIds()
        } catch (error: Exception) {
            logSessionCheckpointFailure("load", error)
            return
        }
        for (proofId in proofIds) {
            recoveryContext.ensureActive()
            writer.recover {
                recoveryContext.ensureActive()
                // Keep the claim across the unlocked signing step. Two Activity
                // owners can otherwise both read and sign the same checkpoint.
                if (!ProcessSessionCheckpointProofs.add(proofId)) return@recover
                try {
                    val checkpoint = writer.serialized { if (disposed) null else store.load(proofId) }
                    checkpoint?.let { finalizeSessionCheckpoint(it) }
                } catch (error: Exception) {
                    logSessionCheckpointFailure("recover", error)
                } finally {
                    ProcessSessionCheckpointProofs.remove(proofId)
                }
            }
        }
    }

    private fun logSessionCheckpointFailure(operation: String, error: Exception) {
        joinDiagnostics("session_checkpoint_${operation}_failed type=${error.javaClass.simpleName}")
    }

    /**
     * beid#722 (iOS `persistSigilPresenceIfNeeded`): stores this session's
     * Sigil presence for its Proof at a graceful session end, before
     * [resetSessionState] replaces the in-memory token map. Same gate as the
     * count snapshot's graceful path (a Proof and an observed window).
     * The detached runtime retains its own tokens after reset.
     * Best-effort: a failure never blocks the self-proof. A killed session
     * writes nothing, and checkpoint recovery cannot write it later because
     * the token map died with the process — by design, the map is never
     * checkpointed (checkpoints live in the backed-up `filesDir`).
     *
     * Logs only the payload-free reason or an exception type, never a token,
     * a display id, a path or a message.
     */
    private fun persistSigilPresenceIfNeeded(proofId: UUID, presence: SigilPresenceRuntime) {
        val store = sigilPresenceStore ?: return
        try {
            presence.persist(store, proofId)
        } catch (error: SigilPresenceStoreException) {
            joinDiagnostics("sigil_presence_persist_failed reason=${error.reason.name}")
        } catch (error: Exception) {
            joinDiagnostics("sigil_presence_write_failed type=${error.javaClass.simpleName}")
        }
    }

    /**
     * Folds one RSSI sample into the display-only per-node signal strength —
     * a port of iOS `SensingCoordinator.handleSignalStrength` (beid#652).
     *
     * A sibling of [handleDetection], never a step inside it, and it takes no
     * ENIN: nothing on the recording path calls this or is called by it.
     *
     * Gated to a joined session in `Sensing`/`EventFound`/`Recording`.
     * `SignalLost` is a frozen count, so the radar freezes with it; the phase
     * gates the display and the display gates nothing.
     *
     * 0. Liveness: a sample for an already-detected peer refreshes its
     *    last-heard time (iOS #855), usable or not, without a republish.
     *
     * 1. Usability: only `rssi < nodeSignalUsableUpperBoundDbm` is a
     *    measurement; anything else creates no entry.
     * 2. Smoothing on every usable sample (EMA); the first sample seeds the
     *    value directly rather than ramping from 0 dBm.
     * 3. Republishing at most once per `nodeSignalRedrawMinimumIntervalMillis`
     *    of Barnard event time, except a node's first measurement, which
     *    always publishes. A non-increasing timestamp never republishes.
     */
    internal fun handleSignalStrength(rssi: Int, detectedDisplayId: String?, timestampMillis: Long) {
        if (_state.value !is EventJoinUiState.Sensing) return
        when (scanPhase) {
            is ScanPhase.Sensing, is ScanPhase.EventFound, is ScanPhase.Recording -> Unit
            is ScanPhase.Idle, is ScanPhase.SignalLost -> return
        }
        val nodeId = normalizedDisplayIdOrNull(detectedDisplayId) ?: return
        // iOS order: after the phase gate and normalization, before usability,
        // so an unusable sample still counts as heard. Detected peers only;
        // not republished (see [radarLastHeard]).
        if (nodeId in accounting.detectedDisplayIds) radarLastHeard.remember(nodeId, timestampMillis)
        if (rssi >= BeidConfig.nodeSignalUsableUpperBoundDbm) return

        val sample = rssi.toDouble()
        val previous = smoothedNodeSignalDbm[nodeId]
        smoothedNodeSignalDbm[nodeId] = if (previous == null) {
            sample
        } else {
            previous + BeidConfig.nodeSignalSmoothingFactor * (sample - previous)
        }

        val last = lastNodeSignalPublishAtMillis
        val due = last == null || timestampMillis - last >= BeidConfig.nodeSignalRedrawMinimumIntervalMillis
        if (previous != null && !due) return
        lastNodeSignalPublishAtMillis = timestampMillis
        nodeSignalStrengths = HashMap(smoothedNodeSignalDbm)
        publishRadarPeers()
    }

    /** iOS `radarPeers`: the detected display ids, sorted, each with its published strength. */
    private fun publishRadarPeers() {
        _radarPeers.value = accounting.detectedDisplayIds.sorted().map { id ->
            SensingRadarPeerSignal(id, nodeSignalStrengths[id])
        }
    }

    private fun resetSessionState() {
        firstSightingAt = null
        detectionSpan = null
        _scanSessionMetrics.value = { ScanSessionMetrics() }
        _liveRecordStatus.value = LiveRecordStatus()
        accounting.reset()
        aggregationRuntime = AggregationRuntime()
        sigilPresence = SigilPresenceRuntime(aggregationRuntime, sigilPresenceTokenSource)
        // Display-only but per-session: a radius from the last event must not
        // appear at the next, and a stale publish time must not hold back the
        // new session's first redraw. Cleared together, as on iOS.
        _radarPeers.value = emptyList()
        nodeSignalStrengths = emptyMap()
        smoothedNodeSignalDbm.clear()
        lastNodeSignalPublishAtMillis = null
        radarLastHeard.clear()
        activeProofId = null
        bindingState = EventBindingState.None
        pendingBindingMessage = null
    }

    // MARK: - Wallet connect+binding (mirrors iOS's `SensingCoordinator`
    // §5.6/`docs/specs/barnard-binding-conformance.md` §2.3/§2.4).

    /**
     * Starts (or resumes) this attempt, moving to [EventBindingState.Connecting]
     * and returning the `0x`-prefixed hex the wallet's `personal_sign` must
     * sign — the UTF-8 bytes of the literal `barnard-account-binding:v1`
     * canonical text, not a digest of it. Reuses [pendingBindingMessage] if
     * one was already handed out for this attempt — recomputing with a
     * fresh nonce/`issuedAt` would desync the wallet signature and the
     * later wallet-ack. `null` if not currently recording, or if
     * `walletAddress` isn't valid hex.
     */
    fun beginBinding(walletAddress: String, chainId: Long): String? {
        if (bindingState is EventBindingState.Bound) return null
        currentRecordingSession() ?: return null

        val message = pendingBindingMessage ?: run {
            val walletAddressBytes = walletAddress.hexToByteArrayOrNull() ?: return null
            BindingMessage(
                walletAddress = walletAddressBytes,
                ownerPublicKey = sensingCryptography.ownerPublicKey(),
                chainId = chainId,
                nonce = randomSource.randomBytes(16),
                issuedAt = BindingMessage.canonicalIssuedAt(Instant.now()),
            )
        }
        val messageHex = message.walletMessageHex(sensingCryptography) ?: return null
        bindingState = EventBindingState.Connecting
        pendingBindingMessage = message
        return messageHex
    }

    /** Called once the wallet request has been dispatched — moves the ambient status from "connecting" to "waiting on the wallet". No-op if a decline/failure already raced it. */
    fun markBindingAwaitingApproval() {
        if (bindingState != EventBindingState.Connecting) return
        bindingState = EventBindingState.AwaitingApproval
    }

    /**
     * Completes the round trip: has the owner key countersign a
     * `barnard-wallet-ack:v1` message referencing the wallet's own
     * signature bytes, builds and persists the [BindingRecord], and moves
     * to [EventBindingState.Bound]. Returns a classified result without a
     * state change when the attempt cannot be verified.
     */
    fun completeBinding(walletAddress: String, walletSignatureHex: String): BindingCompletionResult {
        val message = pendingBindingMessage ?: return BindingCompletionResult.NotVerified
        val proofId = activeProofId ?: return BindingCompletionResult.NotVerified
        val event = currentRecordingSession() ?: return BindingCompletionResult.NotVerified
        val walletAddressBytes = walletAddress.hexToByteArrayOrNull() ?: return BindingCompletionResult.NotVerified
        if (!message.walletAddress.contentEquals(walletAddressBytes)) return BindingCompletionResult.NotVerified
        val walletSignatureBytes = walletSignatureHex.hexToByteArrayOrNull() ?: return BindingCompletionResult.NotVerified
        when (sensingCryptography.classifyWalletSignature(walletSignatureBytes)) {
            org.levarac.barnard.WalletSignatureClassification.SMART_WALLET_UNSUPPORTED ->
                return BindingCompletionResult.SmartWalletUnsupported
            org.levarac.barnard.WalletSignatureClassification.INVALID -> return BindingCompletionResult.NotVerified
            org.levarac.barnard.WalletSignatureClassification.VALID_EOA_SHAPE -> Unit
        }
        val persistedAddress = walletAddress.hexToByteArrayOrNull() ?: return BindingCompletionResult.NotVerified
        if (!persistedAddress.contentEquals(message.walletAddress)) return BindingCompletionResult.NotVerified
        val ackSignature = sensingCryptography.signWalletAcknowledgement(message.walletAddress, walletSignatureBytes)
            ?: return BindingCompletionResult.NotVerified
        val verification = sensingCryptography.verifyWalletBinding(
            text = message.canonicalText(sensingCryptography) ?: return BindingCompletionResult.NotVerified,
            walletSignature = walletSignatureBytes,
            walletAddress = message.walletAddress,
            ownerPublicKey = message.ownerPublicKey,
            acknowledgement = ackSignature,
        )
        when (verification) {
            org.levarac.barnard.WalletBindingVerification.SMART_WALLET_UNSUPPORTED ->
                return BindingCompletionResult.SmartWalletUnsupported
            org.levarac.barnard.WalletBindingVerification.INVALID -> return BindingCompletionResult.NotVerified
            org.levarac.barnard.WalletBindingVerification.VALID -> Unit
        }

        val record = BindingRecord(
            proofId = proofId,
            eventCode = event.eventCode,
            walletAddress = walletAddress,
            eventSigningPublicKey = sensingCryptography.eventSigningPublicKey(event.eventCode),
            ownerPublicKey = message.ownerPublicKey,
            chainId = message.chainId,
            nonce = message.nonce,
            issuedAt = message.issuedAt,
            walletSignatureHex = walletSignatureHex,
            deviceSignature = ackSignature,
        )
        val saved = checkpointSerialization.serialized {
            if (!bindingRecordStore.saveBinding(record)) return@serialized false
            val hasSelfProof = selfProofRecordStore.recordForProofId(proofId) != null
            proofRecordingBridge?.onProofSignatureStateChanged(proofId, hasSelfProof, true)
            onProofSignatureStateChanged?.invoke(proofId, hasSelfProof, true)
            true
        }
        if (!saved) return BindingCompletionResult.NotVerified
        bindingState = EventBindingState.Bound(record)
        pendingBindingMessage = null
        return BindingCompletionResult.Bound(record)
    }

    /** The wallet declined, or a transport/timeout error occurred. Distinct from [declineBinding]: this is the round trip failing, not the user dismissing the attempt before starting one. */
    fun failBinding(failure: WalletBindingFailure) {
        pendingBindingMessage = null
        bindingState = EventBindingState.Failed(failure)
    }

    /** Foreground trigger reuses the process-owned runtime and therefore its single-flight drain. */
    fun drainPendingSubmissionsOnForeground() {
        if (disposed) return
        // MainActivity has connected the collection callbacks by this point.
        // Signing failures retain checkpoints without breaking construction.
        sessionCheckpointWriter?.reconcile {
            if (!disposed) reconcileSessionCheckpoints()
        }
        if (pendingWindowDirectory != null) openSessionWindows()
        windowObservationRuntime?.let { runtime ->
            runtime.transitions.submit(boundaryDispatcher) {
                try {
                    runtime.drainPendingSubmissions()
                } catch (error: Exception) {
                    logWindowRecoveryFailure(error)
                }
            }
        }
    }

    /**
     * The user backed out of an in-flight attempt without completing a
     * binding — wallet is optional, so this only resets [bindingState],
     * never [scanPhase]; recording keeps running untouched.
     */
    fun declineBinding() {
        if (bindingState is EventBindingState.Bound) return
        pendingBindingMessage = null
        bindingState = currentRecordingSession()?.let { EventBindingState.PendingConnect(it) }
            ?: EventBindingState.None
    }

    override fun openAppSettings() = engine.openAppSettings()

    override fun bindBluetoothPermissionResult(onResult: ((BluetoothPermissionState) -> Unit)?) {
        bluetoothPermissionResultHandler = onResult
        if (onResult != null) {
            undeliveredBluetoothPermissionResult?.let { result ->
                undeliveredBluetoothPermissionResult = null
                onResult(result)
            }
        }
    }

    /**
     * Asks for the runtime permission and reports the answer; it starts no
     * discovery. The answer routes the user (Home, the Bluetooth-off guidance
     * or the denied guidance), and standby discovery is started only by Now's
     * standby gate once Home is visible — iOS release/1.1.0
     * `AppCoordinator.requestBluetoothPermission` → `applyBluetoothState`
     * likewise only sets `screen`. Starting here would queue a deferred scan
     * when the radio is off, which the radio returning would then run behind
     * the Bluetooth-off guidance, before the user confirms "Check again".
     */
    override fun requestBluetoothPermission(onResult: (BluetoothPermissionState) -> Unit) {
        if (disposed) return
        bindBluetoothPermissionResult(onResult)
        engine.requestPermissions { result ->
            if (disposed) return@requestPermissions
            val permissionState = mapOnboardingPermissionResult(result)
            currentBluetoothPermissionState = permissionState
            // The SDK callback retains only this coordinator, never the requesting UI.
            val handler = bluetoothPermissionResultHandler
            if (handler != null) handler(permissionState)
            else undeliveredBluetoothPermissionResult = permissionState
        }
    }

    override fun refreshBluetoothPermissionState(): BluetoothPermissionState {
        if (!disposed) readBluetoothPermissionState?.let { currentBluetoothPermissionState = it() }
        return currentBluetoothPermissionState
    }

    /**
     * Pauses standby discovery while the radio is off and resumes it when the
     * radio is back — but only a standby the gate still wants. Mirrors
     * integration/ios-1.1.1: `AppCoordinator.updateHomeStandby`
     * (`ios/Beid/Navigation/AppCoordinator.swift:941-958`) gates standby on `!homeBluetoothIsOff` and,
     * when the gate closes, stops discovery only while idle;
     * `SensingCoordinator.handle(.state)` (`ios/Beid/Sensing/SensingCoordinator.swift:1849-1856`)
     * restarts a requested standby scan once scanning is possible again.
     *
     * Ownership: the caller of [startNearbyEventDiscovery] /
     * [stopNearbyEventDiscovery] (Home's standby gate) decides whether standby
     * should run. This method only decides whether it *can*: it defers a
     * requested standby while the radio is off and runs it when the radio
     * returns. [stopNearbyEventDiscovery] withdraws the request, as iOS clears
     * `homeStandbyDiscoveryRequested`, so a radio returning after the gate
     * closed starts nothing.
     *
     * A joined session is never touched: the radio does not change
     * EventFound / Recording / SignalLost, and its transport is Barnard's.
     * Stopping also withdraws the rescue countdown, so a dead radio is never
     * reported as "no joinable event nearby".
     *
     * A radio that is on also withdraws a refusal that says it is off. That
     * comes before the comparison, because the join reads the radio itself and
     * can find it off before the host reports it here. The refusal has already
     * ended the session, so only the state changes.
     */
    override fun onBluetoothRadioChanged(isOn: Boolean) {
        if (disposed) return
        if (isOn && _state.value == EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)) {
            _state.value = EventJoinUiState.Idle
        }
        if (isOn == bluetoothRadioOn) return
        bluetoothRadioOn = isOn
        if (!isOn) {
            val standbyActive = discoveryOnlyScanOwned || nearbyDiscoveryStartedAtEpochMillis != null
            if (scanPhase == ScanPhase.Idle && standbyActive) {
                stopNearbyEventDiscovery()
                // After the stop, which withdraws any request: this pause is
                // the radio's, and the request it keeps is still the gate's.
                standbyPausedForRadio = true
            }
        } else if (standbyPausedForRadio) {
            standbyPausedForRadio = false
            startNearbyEventDiscoveryIfIdle()
        }
    }

    override fun startNearbyEventDiscovery() = startNearbyEventDiscoveryIfIdle()

    private fun startNearbyEventDiscoveryIfIdle() {
        if (disposed || scanPhase != ScanPhase.Idle) return
        if (!bluetoothRadioOn) {
            // Requested while off: remember it, start nothing, run no rescue clock.
            standbyPausedForRadio = true
            return
        }
        // Before the scan-ownership checks below, deliberately. The rescue
        // countdown is about the participant standing on the join surface
        // waiting for an event to appear, which is true whether or not this
        // object happens to own the radio. Starting it only when we start a
        // scan leaves a reachable hole: `stopNearbyEventDiscovery` declines to
        // stop the scan while the engine is advertising, but still clears
        // ownership, so a participant returning to the surface finds a scan
        // already running, every branch below returning early — and the rescue
        // route never offered, however long they wait. Idempotent, so calling
        // it on every entry costs nothing.
        beginRescueEntryCountdown()
        if (discoveryOnlyScanOwned) return
        val engineState = engine.getState()
        if (engineState.isScanning || engineState.isAdvertising) return
        engine.startScan()
        discoveryOnlyScanOwned = true
    }

    private fun beginRescueEntryCountdown() {
        if (nearbyDiscoveryStartedAtEpochMillis != null) return
        nearbyDiscoveryStartedAtEpochMillis = nowEpochMillis()
        refreshNearbyEventSearchOutcome()
        rescueEntryJob?.cancel()
        rescueEntryJob = coroutineScope.launch {
            launch {
                delay(RESCUE_ENTRY_DELAY_SECONDS * 1_000L)
                refreshNearbyEventSearchOutcome()
            }
            // Recomputed on every card update too, so a candidate that
            // resolves *after* the threshold withdraws the offer, and one that
            // lapses back to unjoinable restores it. Neither direction is
            // hypothetical: a registry read completing late does the first, an
            // expiring definition does the second.
            launch {
                nearbyDiscovery.cards.collect { refreshNearbyEventSearchOutcome() }
            }
        }
    }

    /**
     * Recomputes the offer from the shared rule. Deliberately holds no
     * threshold and no "is it empty" test of its own — both live in
     * `shared/`, so iOS reaches the same answer at the same moment.
     */
    private fun refreshNearbyEventSearchOutcome() {
        val startedAt = nearbyDiscoveryStartedAtEpochMillis
        if (startedAt == null) {
            _nearbyEventSearchOutcome.value = NearbyEventSearchOutcome.SEARCHING
            return
        }
        _nearbyEventSearchOutcome.value = searchOutcomeFor(
            elapsedSecondsSinceSearchStarted = (nowEpochMillis() - startedAt) / 1_000L,
            joinableCandidateCount = nearbyDiscovery.cards.value.count { it.eventIdHex != null },
        )
    }

    override fun stopNearbyEventDiscovery() {
        // The caller no longer wants standby, so a start deferred for the
        // radio is withdrawn with it (iOS: `homeStandbyDiscoveryRequested = false`).
        standbyPausedForRadio = false
        val isAdvertising = !disposed && engine.getState().isAdvertising
        val shouldStopScan = discoveryOnlyScanOwned &&
            scanPhase == ScanPhase.Idle &&
            !disposed &&
            !isAdvertising
        discoveryOnlyScanOwned = false
        nearbyDiscovery.reset()
        endRescueEntryCountdown()
        if (shouldStopScan) engine.stopScan()
    }

    /**
     * Ends the search and withdraws any standing rescue offer. Also clears the
     * start time, so the next search is timed from when it actually began
     * rather than inheriting an elapsed value from the last one — which would
     * make the rescue route appear instantly on a surface the user had only
     * just returned to.
     */
    private fun endRescueEntryCountdown() {
        rescueEntryJob?.cancel()
        rescueEntryJob = null
        nearbyDiscoveryStartedAtEpochMillis = null
        _nearbyEventSearchOutcome.value = NearbyEventSearchOutcome.SEARCHING
    }

    internal fun attachActivity(activity: Activity) = engine.attachActivity(activity)

    internal fun detachActivity() {
        bindBluetoothPermissionResult(null)
        engine.detachActivity()
    }

    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray): Boolean =
        !disposed && engine.onRequestPermissionsResult(requestCode, permissions, grantResults)

    /**
     * Finalizes the session and releases transport resources on real Activity finish.
     * Configuration destruction must never call this method. Transport disposal
     * does not close a durable observation window: [leaveEvent] and an observed ENIN
     * rollover are the business boundaries for [windowAccumulator].
     */
    fun dispose() {
        if (disposed) return
        disposed = true
        // The ViewModel can be cleared while the expiry job yields to queued
        // detections. Consume only that pending close before releasing its stores.
        val pendingExpiry = admission?.stopped == true
        if (pendingExpiry) finishLeaving(stopRequested = false) else clearAdmission()
        bluetoothPermissionResultHandler = null
        undeliveredBluetoothPermissionResult = null
        joinVerificationOwner = null
        if (!pendingExpiry) finalizeSelfProofIfNeeded()
        sessionCheckpointWriter?.close()
        stopParticipantRelay()
        discoveryOnlyScanOwned = false
        endRescueEntryCountdown()
        nearbyDiscovery.dispose()
        scanPhase = applyStopSensing()
        resetSessionState()
        engine.onEvent = null
        engine.dispose()
    }

    internal companion object {
        /** Mirrors iOS's `SensingCoordinator.handleDetection`'s `"Unknown Event"` fallback. */
        const val UNKNOWN_EVENT_CODE = "Unknown Event"

        /**
         * Spec 134's `T`, taken from barnard rather than restated, so the two
         * cannot drift. barnard self-ticks as well, so this cadence is
         * belt-and-braces rather than the only thing keeping a lease honest.
         */
        val RELAY_DECISION_BOUNDARY_MILLIS = BarnardEngine.RELAY_DECISION_BOUNDARY_MS
    }
}

private val ProcessWindowObservationRuntimeOwner = WindowObservationRuntimeOwner(
    checkpointRuntimeOwner = ProcessSessionCheckpointRuntimeOwner,
    windowCloseScheduler = MainThreadWindowCloseScheduler(),
)

/** Proofs currently recording, awaiting finalization, signing or recovering in this process. */
internal val ProcessSessionCheckpointProofs = ConcurrentHashMap.newKeySet<UUID>()

private const val WINDOW_RECOVERY_LOG_TAG = "BeidWindowRecovery"

/**
 * Where a failed relaunch recovery goes.
 *
 * Taking the recovery out of the accumulator's constructor removes it from
 * Activity setup, but that is only half of what is needed. The scope this runs
 * in is built with a `SupervisorJob` and **no** `CoroutineExceptionHandler`,
 * so an uncaught throw inside its `launch` still reaches the default handler
 * and takes the process down. Without this catch, relocating the work would
 * have MOVED the crash rather than closed it — and moved is not fixed, because
 * the inputs that cause it are durable. A corrupt artifact on disk, like a
 * permanently refused signing key, is still there on the next launch, so the
 * crash recurs every single time. That recurrence is the boot loop the
 * relocation exists to prevent, and only the signing call sites are wrapped
 * further in; every other throw site in the recovery is covered here.
 *
 * Continuing costs the unsent windows this pass could not reconcile. It
 * destroys nothing: bytes that could not be used are quarantined rather than
 * deleted, and the next launch tries again.
 *
 * `Exception` rather than `Throwable`, here and at the call site: an `Error`
 * such as an exhausted heap is not this function's to absorb, while
 * everything this path raises short of that is. `Exception` rather than
 * `RuntimeException` because the width was measured rather than guessed.
 * `java.io.IOException` extends `java.lang.Exception` and is **not** a
 * `RuntimeException`, and it is what an unwritable observations directory, a
 * full disk, a failed `ATOMIC_MOVE`, an unreadable artifact or a ledger
 * snapshot that cannot be persisted all produce — the likelier failures on a
 * path whose entire job is reading storage. Narrowed to `RuntimeException`
 * this covered only the `check`/`error`/`require` family, and every one of
 * those filesystem failures went on reaching the default handler — the boot
 * loop described above, left open for its most probable cause.
 * `WindowObservationAccumulatorRecoveryTest`'s
 * `relaunchRecoveryFailsWithATypeNarrowingToRuntimeExceptionWouldMiss`
 * measures the type rather than asserting it from this comment. Widening
 * changes nothing about cancellation: `CancellationException` is itself a
 * `RuntimeException`, so the narrower form caught it too, and
 * `recoverAfterRelaunch` is blocking code with no suspension point that could
 * raise one.
 *
 * The reasoning on `logRelayRefusal` governs the INNER catch below and only
 * it: `android.util.Log` throws outright in a plain JVM unit test, so a
 * logger that cannot write is ignored rather than propagated. It says nothing
 * about how wide this parameter or the call-site catch should be, which is a
 * different question about different code — and the hole was in the question
 * it does not answer.
 */
internal fun logWindowRecoveryFailure(error: Exception) {
    try {
        Log.w(WINDOW_RECOVERY_LOG_TAG, "relaunch window recovery failed", error)
    } catch (_: RuntimeException) {
        // The logger is unavailable. There is nothing to report it to.
    }
}

/** Runtime diagnostics must never turn an unavailable Android logger into a product failure. */
internal fun logRuntimeDiagnostic(message: String) {
    try {
        Log.d("BeidRuntimeDiagnostics", message)
    } catch (_: RuntimeException) {
        // android.util.Log is unavailable in plain JVM tests.
    }
}
