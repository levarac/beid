package org.levarac.beid.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import org.levarac.beid.navigation.isAtRest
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
 * the page never stops sensing; only the confirmed Close does.
 *
 * The page closes itself once the session is [EventJoinUiState.Idle], whether a
 * Stop or the end of the event's period ended it (beid#1300), and also when the
 * page appears with nothing to show, as after a restored back stack. A refused
 * join is not Idle, so it keeps the page and its reason.
 */
@Composable
fun SensingDetailsRoute(
    viewModel: EventJoinViewModel,
    session: EventJoinSession,
    onClose: () -> Unit,
    showSimulateSignalLost: Boolean = BuildConfig.DEBUG,
) {
    val uiState by viewModel.uiState.collectAsState()
    val radarPeers by session.radarPeers.collectAsState()
    // Read live on the radar's own tick: RSSI samples move it without a republish.
    val radarPeerLastHeardAtMillis: (String) -> Long? = remember(session) { session::radarPeerLastHeardAtMillis }

    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(session, viewModel) {
        session.state.first { it == EventJoinUiState.Idle }
        // Read from the session, which has the result before it is Idle. The ViewModel can hear of it later.
        when (session.scanStopResult.value) {
            // The place of the two stop screens. Until they exist, they are done at once.
            is ScanStopResult.Sealed, is ScanStopResult.NoRecordSaved -> viewModel.finishStopScreen()
            is ScanStopResult.Stopped, null -> Unit
        }
        currentOnClose()
    }

    val sessionState = uiState.sessionState
    val refused = sessionState.isAtRest() && sessionState != EventJoinUiState.Idle
    SensingDetailsPage(
        title = when {
            // The stop confirmation is titled by its own "Stop sensing?".
            uiState.stopConfirmation != null -> null
            refused -> stringResource(R.string.sensing_details_cannot_join_title)
            else -> stringResource(R.string.sensing_details_title)
        },
        isSensing = sessionState is EventJoinUiState.Sensing,
        onBack = { if (uiState.stopConfirmation != null) viewModel.keepSensing() else onClose() },
        onCloseScan = viewModel::requestScanClose,
    ) { contentModifier ->
        SensingDetailsContent(
            state = uiState,
            onOpenSettings = viewModel::openAppSettings,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SensingDetailsPage(
    title: String?,
    isSensing: Boolean,
    onBack: () -> Unit,
    onCloseScan: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = BeidTheme.colors
    Scaffold(
        modifier = Modifier.testTag(SensingDetailsTestTags.ROOT),
        containerColor = colors.surfaceCanvas,
        topBar = {
            TopAppBar(
                title = { if (title != null) Text(title, Modifier.semantics { heading() }) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.surfaceCanvas,
                    navigationIconContentColor = colors.textPrimary,
                    titleContentColor = colors.textPrimary,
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
                    if (isSensing) {
                        TextButton(onClick = onCloseScan) {
                            Text(text = stringResource(R.string.scan_close), color = colors.textPrimary)
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        content(Modifier.padding(innerPadding).consumeWindowInsets(innerPadding))
    }
}

/**
 * The page's body: the stop confirmation, a join on its way, the scan flow, or
 * why a join was refused. When Idle it is empty, because the page is closing.
 *
 * [EventJoinContent] draws the same body for the read-only scenarios and
 * previews, which have no navigation.
 */
@Composable
internal fun SensingDetailsContent(
    state: EventJoinScreenState,
    onOpenSettings: () -> Unit,
    onSimulateSignalLost: () -> Unit,
    onResumeSensing: () -> Unit,
    modifier: Modifier = Modifier,
    showSimulateSignalLost: Boolean = false,
    onKeepSensing: () -> Unit = {},
    onConfirmStopSensing: () -> Unit = {},
    /** beid#722: the live session's detected peers for the EventFound / Recording radar. */
    radarPeers: List<SensingRadarPeerSignal> = emptyList(),
    /** Display-only last-heard lookup for [radarPeers]; see `EventJoinSession.radarPeerLastHeardAtMillis`. */
    radarPeerLastHeardAtMillis: (String) -> Long? = { null },
) {
    // System Back on the confirmation means "Keep sensing", not leaving the page.
    BackHandler(enabled = state.stopConfirmation != null) { onKeepSensing() }
    val confirmation = state.stopConfirmation
    if (confirmation != null) {
        SensingStopConfirmScreen(
            event = confirmation.event,
            metrics = state.scanSessionMetrics,
            onStop = onConfirmStopSensing,
            onKeepSensing = onKeepSensing,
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
        if (sessionState.isAtRest()) {
            EventJoinRefusal(sessionState, onOpenSettings)
        } else if (sessionState !is EventJoinUiState.Sensing) {
            JoinInProgressScreen(sessionState)
        } else {
            ScanFlowScreen(
                phase = sessionState.phase,
                liveSession = state.liveSession,
                showSimulateSignalLost = showSimulateSignalLost,
                onSimulateSignalLost = onSimulateSignalLost,
                onResumeSensing = onResumeSensing,
                radarPeers = radarPeers,
                radarPeerLastHeardAtMillis = radarPeerLastHeardAtMillis,
            )
        }
    }
}

/** Why the last join was refused, with Open Settings for a denied permission. Nothing in any other state. */
@Composable
internal fun EventJoinRefusal(sessionState: EventJoinUiState, onOpenSettings: () -> Unit) {
    if (sessionState == EventJoinUiState.Idle || !sessionState.isAtRest()) return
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
    if (sessionState == EventJoinUiState.PermissionDenied) {
        BeidPrimaryButton(
            text = stringResource(R.string.event_join_open_settings),
            containerColor = BeidTheme.colors.actionPrimary,
            contentColor = BeidTheme.colors.labelOnActionPrimary,
            onClick = onOpenSettings,
            modifier = Modifier.testTag(EventJoinScreenTestTags.SUBMIT_BUTTON),
        )
    }
}
