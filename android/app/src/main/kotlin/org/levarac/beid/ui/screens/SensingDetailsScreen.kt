package org.levarac.beid.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlinx.coroutines.flow.first
import org.levarac.beid.BuildConfig
import org.levarac.beid.R
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.shared.sensing.ArrivalStage
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/** Compose test tags for the Sensing details page; not user-facing copy. */
object SensingDetailsTestTags {
    const val ROOT = "sensing_details"
    const val BACK = "sensing_details_back"
}

/**
 * The live scan flow on its own page over Home (iOS `ScanFlowView`, pushed from
 * Now's "Sensing details").
 *
 * [viewModel] is Home's instance, so there is one stop confirmation. Leaving
 * the page never stops sensing; only the Stop button does.
 *
 * After a Stop the page shows "Record saved" or "Record not saved" until the
 * person leaves it with any of its controls. Without a stop screen the page
 * closes itself once the session is [EventJoinUiState.Idle], whether a Stop or
 * the end of the event's period ended it (beid#1300), and also when it appears
 * with nothing to show, as after a restored back stack. A refused join is not
 * Idle, so it keeps the page and its reason.
 */
@Composable
fun SensingDetailsRoute(
    viewModel: EventJoinViewModel,
    session: EventJoinSession,
    onClose: () -> Unit,
    onOpenEventCodeEntry: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    showSimulateSignalLost: Boolean = BuildConfig.DEBUG,
    bluetoothOff: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsState()
    val radarPeers by session.radarPeers.collectAsState()
    // Read live on the radar's own tick: RSSI samples move it without a republish.
    val radarPeerLastHeardAtMillis: (String) -> Long? = remember(session) { session::radarPeerLastHeardAtMillis }

    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(session, viewModel) {
        viewModel.uiState.first {
            // The session has the result before it is Idle. The ViewModel can hear of it later, and
            // until then it does not know whether a stop screen is due.
            it.sessionState == EventJoinUiState.Idle &&
                it.scanStopResult == session.scanStopResult.value &&
                !it.stopScreenPresented
        }
        currentOnClose()
    }

    // The page fades out after its stop screen is finished, and must not show anything else meanwhile.
    var finished by remember { mutableStateOf<ScanStopResult?>(null) }
    val stopScreen = uiState.scanStopResult.takeIf { uiState.stopScreenPresented }
        ?: finished.takeIf { uiState.sessionState == EventJoinUiState.Idle }
    val finishStopScreen = {
        finished = stopScreen
        viewModel.finishStopScreen()
    }
    BackHandler(enabled = uiState.stopScreenPresented, onBack = finishStopScreen)

    val sessionState = uiState.sessionState
    val opening = session.opening
    val arrival = opening?.state?.collectAsState()?.value
    val stage = arrival?.stage?.takeIf {
        !arrival.acknowledged && !bluetoothOff && stopScreen == null &&
            sessionState is EventJoinUiState.Sensing && sessionState.phase !is ScanPhase.SignalLost
    }
    val keepSensing: (() -> Unit)? = if (stage == ArrivalStage.FINISHED && uiState.stopConfirmation == null) {
        { opening?.acknowledge(); onClose() }
    } else null
    SensingDetailsPage(
        dark = stage != null && stage != ArrivalStage.FINISHED,
        onKeep = keepSensing,
        title = when {
            stopScreen is ScanStopResult.Sealed -> stringResource(R.string.sensing_saved_title)
            stopScreen is ScanStopResult.NoRecordSaved -> stringResource(R.string.sensing_not_saved_title)
            sessionState.isRefusedJoin() -> stringResource(R.string.sensing_details_cannot_join_title)
            else -> stringResource(R.string.sensing_details_title)
        },
        onBack = if (uiState.stopScreenPresented) finishStopScreen else onClose,
        onStop = viewModel::requestScanClose.takeIf { stopScreen == null && sessionState is EventJoinUiState.Sensing },
        onDone = finishStopScreen.takeIf { stopScreen is ScanStopResult.Sealed },
    ) { contentModifier ->
        if (stage != null) {
            val event = sessionState.joinedEvent()
            SensingArrivalScreen(opening, stage, event?.eventName ?: event?.eventCode, contentModifier)
            uiState.stopConfirmation?.let {
                StopSensingQuestion(it, onStop = viewModel::confirmStopSensing, onCancel = viewModel::keepSensing)
            }
        } else when (stopScreen) {
            is ScanStopResult.Sealed -> RecordSavedScreen(
                result = stopScreen,
                picture = firstMomentsFor(opening, stopScreen.recordId),
                sigilInput = remember(session, stopScreen.recordId) { session.sigilInput(stopScreen.recordId) },
                modifier = contentModifier,
            )
            is ScanStopResult.NoRecordSaved -> RecordNotSavedScreen(onBackToNow = finishStopScreen, modifier = contentModifier)
            is ScanStopResult.Stopped, null -> SensingDetailsContent(
                state = uiState,
                picture = firstMomentsFor(opening, session.currentProofId),
                onOpenSettings = viewModel::openAppSettings,
                onOpenEventCodeEntry = onOpenEventCodeEntry,
                onOpenBluetoothSettings = onOpenBluetoothSettings,
                onSimulateSignalLost = viewModel::simulateSignalLost,
                onResumeSensing = viewModel::resumeSensing,
                showSimulateSignalLost = showSimulateSignalLost,
                onKeepSensing = viewModel::keepSensing,
                onConfirmStopSensing = viewModel::confirmStopSensing,
                radarPeers = radarPeers,
                radarPeerLastHeardAtMillis = radarPeerLastHeardAtMillis,
                modifier = contentModifier,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SensingDetailsPage(
    title: String,
    dark: Boolean,
    onKeep: (() -> Unit)?,
    onBack: () -> Unit,
    /** Null while there is no session to stop. */
    onStop: (() -> Unit)?,
    /** Null on every page but "Record saved". */
    onDone: (() -> Unit)?,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = BeidTheme.colors
    val ground by animateColorAsState(if (dark) colors.actionPrimary else colors.surfaceCanvas, label = "Opening")
    val ink = if (dark) colors.labelOnActionPrimary else colors.textPrimary
    Scaffold(
        modifier = Modifier.testTag(SensingDetailsTestTags.ROOT),
        containerColor = ground,
        topBar = {
            TopAppBar(
                title = { Text(title, Modifier.semantics { heading() }) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ground,
                    navigationIconContentColor = ink,
                    titleContentColor = ink,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(SensingDetailsTestTags.BACK)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.event_join_back_action),
                        )
                    }
                },
                actions = {
                    if (onDone != null) {
                        TextButton(onClick = onDone, modifier = Modifier.testTag(StopSensingTestTags.SAVED_DONE)) {
                            Text(text = stringResource(R.string.sensing_saved_done), color = colors.textPrimary)
                        }
                    }
                },
            )
        },
        bottomBar = { if (onStop != null) StopSensingBar(onStop, dark, onKeep) },
    ) { innerPadding ->
        content(Modifier.padding(innerPadding).consumeWindowInsets(innerPadding))
    }
}

/**
 * The page's body: a join on its way, the scan flow, or why a join was refused,
 * and over it the question before a Stop. When Idle it is empty, because the
 * page is closing.
 *
 * [EventJoinContent] draws the same body for the read-only scenarios and
 * previews, which have no navigation.
 */
@Composable
internal fun SensingDetailsContent(
    state: EventJoinScreenState,
    picture: ArrivalFrame? = null,
    onOpenSettings: () -> Unit,
    onSimulateSignalLost: () -> Unit,
    onResumeSensing: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenEventCodeEntry: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
    showSimulateSignalLost: Boolean = false,
    onKeepSensing: () -> Unit = {},
    onConfirmStopSensing: () -> Unit = {},
    /** beid#722: the live session's detected peers for the EventFound / Recording radar. */
    radarPeers: List<SensingRadarPeerSignal> = emptyList(),
    /** Display-only last-heard lookup for [radarPeers]; see `EventJoinSession.radarPeerLastHeardAtMillis`. */
    radarPeerLastHeardAtMillis: (String) -> Long? = { null },
) {
    state.stopConfirmation?.let { StopSensingQuestion(it, onStop = onConfirmStopSensing, onCancel = onKeepSensing) }
    if (state.sessionState.isRefusedJoin()) {
        CantJoinScreen(
            sessionState = state.sessionState,
            eventName = state.refusedEventName,
            onOpenSettings = onOpenSettings,
            onOpenBluetoothSettings = onOpenBluetoothSettings,
            onOpenEventCodeEntry = onOpenEventCodeEntry,
            modifier = modifier,
        )
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = BeidSpacing.pageMargin)
            .padding(top = BeidSpacing.s, bottom = BeidSpacing.l),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
    ) {
        val sessionState = state.sessionState
        if (sessionState !is EventJoinUiState.Sensing) {
            JoinInProgressScreen(sessionState)
        } else {
            ScanFlowScreen(
                phase = sessionState.phase,
                liveSession = state.liveSession,
                picture = picture,
                showSimulateSignalLost = showSimulateSignalLost,
                onSimulateSignalLost = onSimulateSignalLost,
                onResumeSensing = onResumeSensing,
                radarPeers = radarPeers,
                radarPeerLastHeardAtMillis = radarPeerLastHeardAtMillis,
            )
        }
    }
}

/**
 * Now's short form of [CantJoinScreen]: the message, with Open Settings for a
 * missing permission. Nothing in any other state, and nothing for Bluetooth
 * that is off, because Now has its own block for that.
 */
@Composable
internal fun EventJoinRefusal(sessionState: EventJoinUiState, onOpenSettings: () -> Unit) {
    if (!sessionState.isRefusedJoin()) return
    if (sessionState == EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)) return
    val reason = eventJoinStatusText(sessionState) ?: return
    Text(
        text = reason,
        style = MaterialTheme.typography.bodyMedium,
        color = BeidTheme.colors.textSecondary,
        modifier = Modifier.semantics {
            stateDescription = reason
            liveRegion = LiveRegionMode.Polite
        },
    )
    if (sessionState == EventJoinUiState.PermissionDenied) OpenSettingsButton(onOpenSettings)
}

@Composable
internal fun OpenSettingsButton(onClick: () -> Unit, modifier: Modifier = Modifier) = BeidPrimaryButton(
    text = stringResource(R.string.event_join_open_settings),
    containerColor = BeidTheme.colors.actionPrimary,
    contentColor = BeidTheme.colors.labelOnActionPrimary,
    onClick = onClick,
    modifier = modifier.testTag(EventJoinScreenTestTags.SUBMIT_BUTTON),
)
