package org.levarac.beid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.flow.StateFlow
import org.levarac.beid.navigation.AppNavHost
import org.levarac.beid.registry.RegistryDependencies
import org.levarac.beid.scenario.AndroidDataSource
import org.levarac.beid.scenario.AndroidScenarioAdvance
import org.levarac.beid.scenario.AndroidScenarioPlayback
import org.levarac.beid.scenario.AndroidScenarioSurface
import org.levarac.beid.scenario.playback
import org.levarac.beid.scenario.selectAndroidDataSource
import org.levarac.beid.sensing.EventJoinCoordinator
import org.levarac.beid.sensing.MetaMaskWalletConnector
import org.levarac.beid.sensing.WalletBindingFlow
import org.levarac.beid.sensing.EventBindingState
import org.levarac.beid.sensing.ProofRecordingBridge
import org.levarac.beid.sensing.EventJoinSessionViewModel
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.ui.screens.EventJoinContent
import org.levarac.beid.ui.screens.RecordsScreen
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.wallet.WalletBindingFailureDialog
import org.levarac.parallax.registry.RegistryClient

/**
 * Without a foreground service Android may stop sensing once the screen turns
 * off. So the screen stays on for as long as a session is open, on every
 * screen of this activity (beid#975). The venue screen is an activity of its
 * own and keeps itself on, in `VenueScreen`.
 */
@Composable
internal fun KeepScreenOnWhileSensing(state: StateFlow<EventJoinUiState>) {
    val current by state.collectAsState()
    val sensing = current is EventJoinUiState.Sensing
    val view = LocalView.current
    DisposableEffect(view, sensing) {
        view.keepScreenOn = sensing
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Single-activity Compose host — the Android equivalent of iOS's
 * `BeidApp` + `RootView` (`ios/Beid/App/BeidApp.swift`,
 * `ios/Beid/Navigation/RootView.swift`).
 *
 * Attaches to the Activity-scoped [EventJoinSessionViewModel] coordinator
 * because `BarnardEngine.requestPermissions` needs this Activity's
 * `onRequestPermissionsResult` forwarded back into the same engine instance
 * to resolve — see [EventJoinCoordinator]'s kdoc.
 */
open class MainActivity : ComponentActivity() {
    // Current host attachment, not ownership; Lab reads this seam without replacing it.
    internal var eventJoinCoordinator: EventJoinCoordinator? = null
    internal fun labNearbyCandidateSelectors(): List<String> =
        eventJoinCoordinator?.nearbyEventCards?.value
            ?.filter { it.eventIdHex != null }
            ?.map { it.eventCodeHashHex }
            ?: emptyList()

    internal fun labJoinNearbyEvent(hash: String, completion: (Boolean, String?) -> Unit) {
        runOnUiThread {
            val coordinator = eventJoinCoordinator
            if (coordinator == null) { completion(false, "coordinator_unavailable"); return@runOnUiThread }
            if (coordinator.nearbyEventCards.value.none { it.eventCodeHashHex == hash && it.eventIdHex != null }) {
                completion(false, "candidate_not_currently_verified")
                return@runOnUiThread
            }
            coordinator.joinNearbyEvent(hash)
            completion(true, null)
        }
    }

    private var registryClient: RegistryClient? = null
    private var walletBindingFlow: WalletBindingFlow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (
            val dataSource = selectAndroidDataSource(
                requestedScenario = intent.getStringExtra(DEMO_SCENARIO_EXTRA),
                scenariosEnabled = BuildConfig.DEBUG,
                requestedSurface = intent.getStringExtra(DEMO_SCENARIO_SURFACE_EXTRA),
            )
        ) {
            AndroidDataSource.RealBle -> startRealBleApp()
            is AndroidDataSource.ReadOnlyScenario -> startReadOnlyScenario(dataSource)
        }
    }

    private fun startRealBleApp() {
        registryClient = RegistryDependencies.createClient()
        val sessionOwner = ViewModelProvider(this)[EventJoinSessionViewModel::class.java]
        val coordinator = sessionOwner.coordinator
        coordinator.attachActivity(this)
        eventJoinCoordinator = coordinator
        val walletConnector = MetaMaskWalletConnector(this)
        walletBindingFlow = WalletBindingFlow(coordinator, walletConnector)

        val proofRecordStore = sessionOwner.proofRecordStore

        setContent {
            BeidAppTheme {
                KeepScreenOnWhileSensing(coordinator.state)
                val walletState by walletConnector.state.collectAsState()
                val bindingState by coordinator.bindingStateFlow.collectAsState()
                AppNavHost(
                    session = coordinator,
                    proofRecordStore = proofRecordStore,
                    sessionAggregateSnapshotStore = coordinator.sessionAggregateSnapshotStore,
                    sigilPresenceStore = coordinator.sigilPresenceStore,
                    walletState = walletState,
                    onStartWalletBinding = { walletBindingFlow?.start() },
                )
                (bindingState as? EventBindingState.Failed)?.let { failed ->
                    WalletBindingFailureDialog(
                        failure = failed.failure,
                        onRetry = {
                            coordinator.declineBinding()
                            walletBindingFlow?.start()
                        },
                        onClose = coordinator::declineBinding,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        eventJoinCoordinator?.reconcileRecordingPeriod()
        eventJoinCoordinator?.drainPendingSubmissionsOnForeground()
    }

    override fun onStop() {
        eventJoinCoordinator?.checkpointSession()
        super.onStop()
    }

    /**
     * The scenario root, and the invariant it exists to hold.
     *
     * **A scenario never reaches a radio.** This branch constructs no
     * [EventJoinCoordinator] and no `EventJoinEngine`, so nothing on it can
     * join an event, seed discovery, or arm the spec 134 participant relay
     * (beid#367). Scenario frames are fabricated, relay puts bytes on a real
     * radio on an event's behalf, and the two must never meet.
     *
     * The guarantee is structural rather than conditional: it holds because
     * this function has no engine to hand anywhere, not because a flag is
     * checked somewhere downstream. `ReadOnlyScenarioContent` takes immutable
     * frames and a surface, and that is the whole of its input.
     * `ParticipantRelayIsolationTest` pins it, iOS states the same
     * property inside `SensingCoordinator.startParticipantRelay()`, and the
     * one thing that would break it is passing a coordinator into this branch
     * to make some scenario render "more realistically".
     */
    private fun startReadOnlyScenario(dataSource: AndroidDataSource.ReadOnlyScenario) {
        setContent {
            BeidAppTheme {
                ReadOnlyScenarioContent(dataSource.scenario.playback(), dataSource.surface)
            }
        }
    }

    // BarnardEngine.requestPermissions is built on the classic
    // onRequestPermissionsResult callback (not ActivityResultContracts).
    // Deliberate, not migration debt.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        eventJoinCoordinator?.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun onDestroy() {
        walletBindingFlow?.detach()
        walletBindingFlow = null
        eventJoinCoordinator?.onBindingAttemptInvalidated = null
        eventJoinCoordinator?.detachActivity()
        registryClient?.close()
        // ComponentActivity retains the ViewModelStore for a configuration change;
        // clearing it on real finish invokes the session owner's onCleared exactly once.
        super.onDestroy()
    }

    /** Read-only production state for the lab snapshot response. */
    internal fun labReadOnlyState(): String = buildString {
        append("state=")
        append(eventJoinCoordinator?.state?.value?.javaClass?.simpleName ?: "unstarted")
        append(";nearby_candidates=")
        append(eventJoinCoordinator?.nearbyEventCandidates?.value?.javaClass?.simpleName ?: "unstarted")
    }

    companion object {
        /** adb: `am start ... --es beid-demo-scenario crowdSurge` (Debug builds only). */
        const val DEMO_SCENARIO_EXTRA = "beid-demo-scenario"
        const val DEMO_SCENARIO_SURFACE_EXTRA = "beid-demo-surface"
    }
}

/** Local-only renderer. Its only state is a cursor over immutable screen models. */
@Composable
internal fun ReadOnlyScenarioContent(
    playback: AndroidScenarioPlayback,
    surface: AndroidScenarioSurface,
) {
    if (surface == AndroidScenarioSurface.Records) {
        RecordsScreen(playback.frames.last().snapshot.records)
        return
    }

    var frameIndex by remember(playback.scenario) { mutableIntStateOf(0) }
    val frame = playback.frames[frameIndex]
    LaunchedEffect(playback.scenario, frameIndex) {
        if (frame.advance == AndroidScenarioAdvance.Automatic) {
            kotlinx.coroutines.delay(SCENARIO_FRAME_DELAY_MILLIS)
            frameIndex += 1
        }
    }
    // The same stateless renderer production uses (beid#363). Every action
    // callback except frame advance is a no-op: a read-only scenario has no
    // session to join, no settings to open, and no way to reach recording,
    // signing, or submission.
    EventJoinContent(
        state = frame.snapshot.eventJoinScreenState,
        onOpenAccount = {},
        onJoinNearbyEvent = {},
        onOpenSettings = {},
        onSimulateSignalLost = {},
        onResumeSensing = {
            if (frame.advance == AndroidScenarioAdvance.Resume) frameIndex += 1
        },
    )
}

private const val SCENARIO_FRAME_DELAY_MILLIS = 700L

/** Wires proof persistence once when the Activity session owner is first constructed. */
internal fun wireProofRecording(coordinator: EventJoinCoordinator, bridge: ProofRecordingBridge) {
    val shared = coordinator.sharedProofRecordingBridge(bridge)
    coordinator.onProofCollected = { id, eventCode, peers ->
        coordinator.checkpointSerialization.serialized { shared.onProofCollected(id, eventCode, peers) }
    }
    coordinator.onPeersVerifiedChanged = { id, peers ->
        coordinator.checkpointSerialization.serialized { shared.onPeersVerifiedChanged(id, peers) }
    }
    coordinator.onProofSignatureStateChanged = { _, _, _ ->
        shared.onProofSignatureStatePersisted()
    }
}
