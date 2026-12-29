package org.levarac.beid.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.first
import org.levarac.beid.BuildConfig
import org.levarac.beid.R
import org.levarac.beid.navigation.NowStandbyPresentation
import org.levarac.beid.navigation.isAtRest
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.SuggestedEvents
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.designsystem.BeidTextField
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Compose test tags for [EventJoinScreen] — not user-facing copy, so these
 * deliberately do not go through the string catalog (see AGENTS.md's
 * Localization Process).
 */
object EventJoinScreenTestTags {
    const val SUBMIT_BUTTON = "event_join_submit_button"
    const val FIELD_ERROR = "event_join_field_error"
    const val PHASE_STATUS = "event_join_phase_status"
    const val PEERS_VERIFIED_ROW = "event_join_peers_verified_row"
    const val RESUME_BUTTON = "event_join_resume_button"
    const val SIMULATE_SIGNAL_LOST_BUTTON = "event_join_simulate_signal_lost_button"
    const val ACCOUNT_ENTRY = "event_join_account_entry"
    const val MANUAL_BACK_BUTTON = "event_join_manual_back_button"
    const val NEARBY_EVENT_LIST = "nearby_event_list"
    const val NEARBY_EVENTS_OMITTED = "nearby_events_omitted"

    /** beid#463: fills the code field from the clipboard, so no one hand-types 64 hex characters. */
    const val PASTE_BUTTON = "event_join_paste_button"

    /** beid#464: the device-clock notice and its "Check again" action. */
    const val CLOCK_PREFLIGHT_NOTICE = "event_join_clock_preflight_notice"
    const val CLOCK_PREFLIGHT_RETRY = "event_join_clock_preflight_retry"

    fun nearbyEventCard(eventCodeHashHex: String): String = "nearby_event_card_$eventCodeHashHex"

    /** iOS #795: the explicit JOIN control for one candidate (`home.nearby.join.*` / `.additional.*`). */
    fun nearbyEventJoin(eventCodeHashHex: String): String = "nearby_event_join_$eventCodeHashHex"
}

/**
 * The one place a refusal becomes a sentence (beid#463).
 *
 * The branch is on the shared [EventJoinFailureReason] rather than on anything
 * this file decides, and it is exhaustive with no `else`: a reason added later
 * has to be given copy here rather than silently inheriting the generic
 * message, which is how the network case got hidden in the first place.
 */
@Composable
private fun EventJoinFieldError.message(): String = when (this) {
    EventJoinFieldError.EmptyCode -> stringResource(R.string.event_join_error_empty_code)
    is EventJoinFieldError.JoinFailed -> when (reason) {
        EventJoinFailureReason.NETWORK_REQUIRED -> stringResource(R.string.event_join_error_network_required)
        EventJoinFailureReason.EVENT_NOT_FOUND -> stringResource(R.string.event_join_error_event_not_found)
        EventJoinFailureReason.CODE_MISMATCH -> stringResource(R.string.event_join_error_code_mismatch)
        EventJoinFailureReason.EVENT_NOT_ACTIVE -> stringResource(R.string.event_join_error_event_not_active)
        EventJoinFailureReason.VERIFICATION_FAILED -> stringResource(R.string.event_join_error_verification_failed)
        EventJoinFailureReason.UNKNOWN -> stringResource(R.string.event_join_error_join_failed)
    }
}

/**
 * Event-join screen — this scaffold's one working screen (task brief: "one
 * screen proving the SDK call compiles and runs"). Mirrors the manual-entry
 * event-join slice landing on iOS in parallel; a stub/simple version here is
 * intentional, not a placeholder for missing work.
 *
 * State lives in [viewModel], not here — this composable only collects
 * [EventJoinViewModel.uiState] and forwards user actions back to it. The
 * rendering itself belongs to [EventJoinContent]. The app does not use this
 * wrapper: it shows [HomeRoute] and [SensingDetailsRoute].
 *
 * [showSimulateSignalLost] defaults to `BuildConfig.DEBUG`, so the
 * Recording screen's test-only signal-loss trigger is absent from release
 * builds (beid#651); the renderers below it default to `false`.
 */
@Composable
fun EventJoinScreen(
    viewModel: EventJoinViewModel,
    onOpenAccount: () -> Unit,
    onOpenManualEventCode: () -> Unit,
    showSimulateSignalLost: Boolean = BuildConfig.DEBUG,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.event_join_title),
) {
    val uiState by viewModel.uiState.collectAsState()

    EventJoinContent(
        state = uiState,
        onOpenAccount = onOpenAccount,
        onOpenManualEventCode = onOpenManualEventCode,
        onJoinNearbyEvent = viewModel::joinNearbyEvent,
        onOpenSettings = viewModel::openAppSettings,
        onSimulateSignalLost = viewModel::simulateSignalLost,
        onResumeSensing = viewModel::resumeSensing,
        onCloseScan = viewModel::requestScanClose,
        onKeepSensing = viewModel::keepSensing,
        onConfirmStopSensing = viewModel::confirmStopSensing,
        onRetryClockPreflight = viewModel::retryClockPreflight,
        showSimulateSignalLost = showSimulateSignalLost,
        modifier = modifier,
        title = title,
    )
}

/**
 * The screen's single stateless renderer: everything Event Join shows is a
 * function of [state] alone. The read-only scenario/preview path
 * (`ReadOnlyScenarioContent`, `ScenarioPreviews`) calls this, and it draws the
 * bodies production draws, so a DEBUG launch-argument scenario and a Compose
 * preview show what the app shows (beid#363 — before
 * it, the scenario path drew a separate legacy event-code input and never
 * read [EventJoinScreenState.nearbyEventCards]).
 *
 * It holds no [EventJoinSession], store, or coordinator handle, and reports
 * a chosen candidate only as an opaque `eventCodeHashHex` through
 * [onJoinNearbyEvent] — scenario callers pass a no-op there, so fixture
 * cards have no path into joining, recording, signing, or submission.
 *
 * In the app, Now and Sensing details are two pages ([NowContent],
 * [SensingDetailsRoute]). This renderer has no navigation, so it draws Now's
 * body until [EventJoinUiState.Sensing] and the details body from then on. The
 * account entry stays visible in every state. Account does not own session
 * finalization; the Stop button stays below the sensing content.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventJoinContent(
    state: EventJoinScreenState,
    onOpenAccount: () -> Unit,
    /**
     * beid#463's rescue route. Defaulted to a no-op for the read-only
     * scenario/preview path, which has no navigator — the same reason
     * [onJoinNearbyEvent] is a no-op there.
     */
    onOpenManualEventCode: () -> Unit = {},
    onJoinNearbyEvent: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSimulateSignalLost: () -> Unit,
    onResumeSensing: () -> Unit,
    /** beid#464. A no-op on the read-only scenario/preview path, which has no preflight. */
    onRetryClockPreflight: () -> Unit = {},
    showSimulateSignalLost: Boolean = false,
    /** Read-only scenarios have no session to leave. */
    onCloseScan: () -> Unit = {},
    onKeepSensing: () -> Unit = {},
    onConfirmStopSensing: () -> Unit = {},
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.event_join_title),
) {
    Scaffold(
        modifier = modifier,
        containerColor = BeidTheme.colors.surfaceCanvas,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                actions = {
                    IconButton(
                        onClick = onOpenAccount,
                        modifier = Modifier.testTag(EventJoinScreenTestTags.ACCOUNT_ENTRY),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccountCircle,
                            contentDescription = stringResource(R.string.event_join_account_action),
                        )
                    }
                },
            )
        },
        bottomBar = { if (state.sessionState is EventJoinUiState.Sensing) StopSensingBar(onCloseScan) },
    ) { innerPadding ->
        // The bodies Home and Sensing details draw, without their bars. A
        // read-only scenario has no navigation, so a sensing state shows the scan
        // flow here directly; it has no standby gate and no radio either, so those
        // inputs are inert.
        val contentModifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
        if (state.sessionState is EventJoinUiState.Sensing) {
            SensingDetailsContent(
                state = state,
                onOpenSettings = onOpenSettings,
                onSimulateSignalLost = onSimulateSignalLost,
                onResumeSensing = onResumeSensing,
                showSimulateSignalLost = showSimulateSignalLost,
                onKeepSensing = onKeepSensing,
                onConfirmStopSensing = onConfirmStopSensing,
                modifier = contentModifier,
            )
        } else {
            NowContent(
                state = state,
                standby = NowStandbyPresentation(),
                bluetoothOff = false,
                onJoinNearbyEvent = onJoinNearbyEvent,
                onOpenCodeEntry = onOpenManualEventCode,
                onOpenDetails = {},
                onFixBluetooth = {},
                onOpenBluetoothSettings = {},
                onOpenSettings = onOpenSettings,
                onRetryClockPreflight = onRetryClockPreflight,
                modifier = contentModifier,
            )
        }
    }
}

@Composable
fun ManualEventCodeScreen(
    viewModel: EventJoinViewModel,
    onBack: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    // The clipboard is read here and nowhere below: `ManualEventCodeContent`
    // stays a function of its state, and the ViewModel receives a plain
    // string, so neither of them needs an Android clipboard to be testable.
    val clipboard = LocalClipboardManager.current
    ManualEventCodeContent(
        state = uiState,
        onEventCodeChanged = viewModel::onEventCodeChanged,
        onPasteEventCode = { viewModel.onEventCodePasted(clipboard.getText()?.text) },
        onSubmit = viewModel::submit,
        onJoinPracticeEvent = viewModel::joinPracticeEvent,
        onBack = onBack,
        onOpenBluetoothSettings = onOpenBluetoothSettings,
    )
}

/**
 * Manual event-code entry's single stateless renderer, extracted so its
 * previews render the real screen instead of a hand-drawn lookalike. Same
 * split [EventJoinScreen]/[EventJoinContent] use: this is the whole screen
 * as a function of [state], and [ManualEventCodeScreen] is only the
 * collector above it.
 *
 * Now and the refusal screen both open this form.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualEventCodeContent(
    state: EventJoinScreenState,
    onEventCodeChanged: (String) -> Unit,
    onPasteEventCode: () -> Unit = {},
    onSubmit: () -> Unit,
    onJoinPracticeEvent: () -> Unit = {},
    onBack: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
) {
    Scaffold(
        containerColor = BeidTheme.colors.surfaceCanvas,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.event_join_code_label)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag(EventJoinScreenTestTags.MANUAL_BACK_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.event_join_back_action),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .padding(horizontal = BeidSpacing.pageMargin)
                .padding(top = BeidSpacing.l, bottom = BeidSpacing.l)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
        ) {
            Text(
                stringResource(R.string.event_join_code_label),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.event_join_code_helper),
                style = MaterialTheme.typography.bodyLarge,
                color = BeidTheme.colors.textSecondary,
            )
            BeidTextField(
                value = state.eventCode,
                onValueChange = onEventCodeChanged,
                placeholder = stringResource(R.string.event_join_code_placeholder),
                isError = state.fieldError != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                ),
            )
            state.fieldError?.let { error ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
                    modifier = Modifier.testTag(EventJoinScreenTestTags.FIELD_ERROR),
                ) {
                    Text("⚠", color = BeidTheme.colors.textPrimary)
                    Text(error.message(), color = BeidTheme.colors.textPrimary)
                }
            }
            // These describe the phone and not the code, so they also stand here when the entry opens.
            if (state.sessionState is EventJoinUiState.OwnerKeyUnavailable ||
                state.sessionState is EventJoinUiState.BluetoothUnavailable
            ) {
                eventJoinStatusText(state.sessionState)?.let { status ->
                    Text(
                        status,
                        color = BeidTheme.colors.textPrimary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (state.sessionState == EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)) {
                BeidSecondaryButton(
                    text = stringResource(R.string.event_join_open_settings),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.textSecondary,
                    onClick = onOpenBluetoothSettings,
                )
            }
            // beid#463. A canonical open code is 64 hex characters, which the
            // issue rules out hand-entering as a route that does not exist in
            // practice. The field stays editable for a venue's short
            // human-readable code; this is what makes the canonical one usable
            // at all.
            BeidSecondaryButton(
                text = stringResource(R.string.event_join_paste_code),
                contentColor = BeidTheme.colors.textPrimary,
                borderColor = BeidTheme.colors.textSecondary,
                onClick = onPasteEventCode,
                modifier = Modifier.testTag(EventJoinScreenTestTags.PASTE_BUTTON),
            )
            val canJoin = !state.asksToSendBeforeJoin && state.sessionState.isAtRest()
            if (state.offersPracticeEvent) {
                Text(
                    stringResource(R.string.event_code_suggestion_explanation),
                    style = MaterialTheme.typography.bodyLarge,
                    color = BeidTheme.colors.textSecondary,
                )
                BeidSecondaryButton(
                    text = stringResource(R.string.event_code_suggestion_join),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.textSecondary,
                    enabled = canJoin,
                    onClick = onJoinPracticeEvent,
                )
            }
            BeidPrimaryButton(
                text = stringResource(R.string.event_join_button),
                enabled = canJoin,
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = onSubmit,
                modifier = Modifier.testTag(EventJoinScreenTestTags.SUBMIT_BUTTON),
            )
        }
    }
}

/**
 * [onJoined] is called once the session starts sensing after this screen
 * opened: both code entries leave for Sensing details then, as iOS dismisses
 * its sheets and presents the scan (`startSensingAfterSuccessfulJoin`).
 * Android's `joinEvent` already verifies and starts sensing, so nothing else
 * has to be started here. A refused code stays, with its reason under the field.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ManualEventCodeRoute(
    session: EventJoinSession,
    onBack: () -> Unit = {},
    onJoined: () -> Unit = {},
    loadSuggestedEvents: (suspend () -> SuggestedEvents)? = null,
    onOpenBluetoothSettings: () -> Unit = {},
) {
    val viewModel: EventJoinViewModel = viewModel(
        factory = EventJoinViewModel.Factory(session, loadSuggestedEvents = loadSuggestedEvents),
    )
    val currentOnJoined by rememberUpdatedState(onJoined)
    LaunchedEffect(session) {
        if (session.state.value !is EventJoinUiState.Sensing) {
            session.state.first { it is EventJoinUiState.Sensing }
            currentOnJoined()
        }
    }
    ManualEventCodeScreen(viewModel, onBack, onOpenBluetoothSettings)
    if (viewModel.uiState.collectAsState().value.asksToSendBeforeJoin) SendBeforeJoinDialog(session, viewModel)
}

/** "Send observations?" for the join that [viewModel] keeps until the answer. */
@Composable
internal fun SendBeforeJoinDialog(session: EventJoinSession, viewModel: EventJoinViewModel) {
    val context = LocalContext.current
    SendObservationsDialog(
        joining = true,
        onAllow = { viewModel.answerBeforeJoin(allows = true) },
        onNotNow = { viewModel.answerBeforeJoin(allows = false) },
        onOpenPrivacyPolicy = { openPrivacyPolicy(context) },
        holdsEarlierObservations =
            session.reportSending?.holdsEarlierObservations?.collectAsStateWithLifecycle()?.value == true,
    )
}

@Composable
internal fun eventJoinStatusText(state: EventJoinUiState): String? = when (state) {
    is EventJoinUiState.Idle -> stringResource(R.string.event_join_status_idle)
    is EventJoinUiState.RequestingPermission -> stringResource(R.string.event_join_status_requesting_permission)
    is EventJoinUiState.VerifyingRegistry -> stringResource(R.string.event_join_status_verifying_registry)
    // Sensing owns the entire body through ScanFlowScreen; it has no status
    // line in the event-discovery body.
    is EventJoinUiState.Sensing -> null
    is EventJoinUiState.OwnerKeyUnavailable -> stringResource(R.string.event_join_owner_key_unavailable)
    is EventJoinUiState.PermissionDenied -> stringResource(R.string.event_join_status_permission_denied)
    is EventJoinUiState.BluetoothUnavailable -> stringResource(
        when (state.reason) {
            BluetoothUnavailableReason.TURNED_OFF -> R.string.event_join_status_bluetooth_off
            BluetoothUnavailableReason.NOT_SUPPORTED -> R.string.event_join_status_phone_unsuitable
        },
    )
    // Same copy as the field-level message, reached through the same shared
    // reason, so the status line and the inline error cannot say two different
    // things about one refusal.
    is EventJoinUiState.JoinFailed -> EventJoinFieldError.JoinFailed(state.reason).message()
}

@Composable
private fun EventJoinContentPreview(state: EventJoinScreenState) {
    BeidAppTheme {
        EventJoinContent(
            state = state,
            onOpenAccount = {},
            onJoinNearbyEvent = {},
            onOpenSettings = {},
            onSimulateSignalLost = {},
            onResumeSensing = {},
        )
    }
}

@Preview(name = "Idle — searching for nearby events", showBackground = true)
@Composable
private fun EventJoinScreenPreview() {
    EventJoinContentPreview(EventJoinScreenState(sessionState = EventJoinUiState.Idle))
}

/**
 * Pins the nearby-event card list, including the "waiting for event
 * verification" card that stays display-only (beid#350) — the state
 * beid#363 made reachable from a preview and a DEBUG scenario.
 */
@Preview(name = "Idle — verified and unverified nearby cards", showBackground = true)
@Composable
private fun EventJoinScreenNearbyCardsPreview() {
    EventJoinContentPreview(
        EventJoinScreenState(
            sessionState = EventJoinUiState.Idle,
            nearbyEventCards = listOf(
                NearbyEventCard("Shibuya Open Space", "0x0123456789abcdef", 1_756_000_000L, 1_756_086_400L, "1111111111111111"),
                NearbyEventCard("Unnamed beacon nearby", null, null, null, "2222222222222222"),
            ),
            selectedNearbyEventHashHex = "1111111111111111",
        ),
    )
}

@Preview(name = "Permission denied", showBackground = true)
@Composable
private fun EventJoinScreenPermissionDeniedPreview() {
    EventJoinContentPreview(EventJoinScreenState(sessionState = EventJoinUiState.PermissionDenied))
}

/** iOS #795: a candidate that is not joinable yet keeps its JOIN disabled. */
@Preview(name = "Idle — one candidate not yet joinable", showBackground = true)
@Composable
private fun EventJoinScreenUnjoinableCandidatePreview() {
    EventJoinContentPreview(
        EventJoinScreenState(
            sessionState = EventJoinUiState.Idle,
            nearbyEventCards = listOf(
                NearbyEventCard("Unnamed beacon nearby", null, null, null, "2222222222222222"),
            ),
        ),
    )
}

@Composable
private fun ManualEventCodeContentPreview(error: EventJoinFieldError) {
    BeidAppTheme {
        ManualEventCodeContent(
            state = EventJoinScreenState(fieldError = error),
            onEventCodeChanged = {},
            onSubmit = {},
        )
    }
}

@Preview(name = "Manual entry — error, empty code", showBackground = true)
@Composable
private fun ManualEventCodeEmptyCodeErrorPreview() {
    ManualEventCodeContentPreview(EventJoinFieldError.EmptyCode)
}

/**
 * The refusal a participant on a dead network sees (beid#463, acceptance
 * condition 3). Pinned as its own preview rather than folded into a generic
 * join-failure one, because the whole point is that this message differs from
 * every other refusal: it is the only one that does not ask them to check the
 * code.
 */
@Preview(name = "Manual entry — error, network required", showBackground = true)
@Composable
private fun ManualEventCodeNetworkRequiredErrorPreview() {
    ManualEventCodeContentPreview(EventJoinFieldError.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED))
}

/** The refusal for a code that resolved to some other event (beid#463). */
@Preview(name = "Manual entry — error, code did not match the event", showBackground = true)
@Composable
private fun ManualEventCodeMismatchErrorPreview() {
    ManualEventCodeContentPreview(EventJoinFieldError.JoinFailed(EventJoinFailureReason.CODE_MISMATCH))
}
