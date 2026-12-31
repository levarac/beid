package org.levarac.beid.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.delay
import org.levarac.beid.R
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.navigation.LocalOpenAboutSensing
import org.levarac.beid.navigation.NowStandbyPresentation
import org.levarac.beid.navigation.isAtRest
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.NearbyEventCardVerification
import org.levarac.beid.sensing.RadarPeerLiveness
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.sensing.kind
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.shared.nowstate.resolveNowState
import org.levarac.beid.shared.sensing.ScanPhaseKind
import org.levarac.beid.shared.sensing.elapsedShowsHours
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidRadius
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTextStyle
import org.levarac.beid.ui.theme.BeidTheme

/** Compose test tags for [NowContent]; not user-facing copy. The state views' own are [NowStateTestTags]. */
object NowScreenTestTags {
    const val ROOT = "home_now"

    /** Event-code entry, whichever of its two forms Now shows. */
    const val ENTER_CODE = "home_enter_code"
    const val HOW_SENSING_WORKS = "home_how_sensing_works"
    const val BLUETOOTH_OFF = "home_bluetooth_off"
    const val BLUETOOTH_OFF_DOT = "home_bluetooth_off_dot"
    const val BLUETOOTH_FIX = "home_bluetooth_fix"
    const val BLUETOOTH_OPEN_SETTINGS = "home_bluetooth_open_settings"
}

/**
 * The Now tab's body, the Android counterpart of iOS `NowHomeView`
 * (`ios/Beid/Views/CollectionHomeView.swift`): one state, chosen by
 * [resolveNowState], and that state's view. The Home shell supplies the top bar
 * and the tab bar. The live scan flow is not here; every state of a session
 * offers it through [onOpenDetails] ([SensingDetailsRoute]).
 *
 * The clock notice stands above the headline in the standby states. A refused
 * join keeps its reason below whatever state follows it, so leaving Sensing
 * details does not lose it. Now starts at the top when a session starts or ends,
 * and keeps its place in between.
 *
 * [stopRecord] is the Record that [EventJoinScreenState.scanStopResult] names,
 * as long as it is stored and can be opened. [bluetoothOff] is a plain input:
 * this file never reads the radio.
 */
@Composable
fun NowContent(
    state: EventJoinScreenState,
    standby: NowStandbyPresentation,
    bluetoothOff: Boolean,
    onJoinNearbyEvent: (String) -> Unit,
    onOpenCodeEntry: () -> Unit,
    onOpenDetails: () -> Unit,
    onFixBluetooth: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onRetryClockPreflight: () -> Unit = {},
    liveRecord: LiveRecordStatus = LiveRecordStatus(),
    recordFinished: Boolean = false,
    onStop: () -> Unit = {},
    picture: ArrivalFrame? = null,
    stopRecord: ProofRecord? = null,
    onViewRecord: (UUID) -> Unit = {},
    onLookForEvents: () -> Unit = {},
    /** The live session's detected peers, counted for LAST 5 MINUTES. */
    radarPeers: List<SensingRadarPeerSignal> = emptyList(),
    /** Display-only last-heard lookup for [radarPeers]; see `EventJoinSession.radarPeerLastHeardAtMillis`. */
    radarPeerLastHeardAtMillis: (String) -> Long? = { null },
    /** Drawn at the end of the two listening states. */
    howSensingWorks: @Composable () -> Unit = { HowSensingWorksLink() },
) {
    val sessionState = state.sessionState
    val stopResult = state.scanStopResult
    val now = resolveNowState(
        phase = sessionState.nowPhase(),
        isBluetoothOff = bluetoothOff,
        offersCodeEntry = standby.codeEntryStyle == HomeStandbyCodeEntryStyle.PRIMARY,
        hasJoinableCandidate = state.nearbyEventCards.any { it.eventIdHex != null },
        hasSavedRecord = stopResult is ScanStopResult.Sealed && stopRecord != null,
        isStopped = stopResult != null,
        // "Sensing continues" waits for #975.
        isAdvertising = false,
    )
    val bluetoothWarning = @Composable {
        BluetoothOffBlock(onFix = onFixBluetooth, onOpenSettings = onOpenBluetoothSettings)
    }
    val joinedEvent = sessionState.joinedEvent()
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberNowScrollState(now.kind.scrollGroup()))
            .padding(horizontal = BeidSpacing.pageMargin)
            .padding(top = BeidSpacing.s, bottom = BeidSpacing.l)
            .testTag(NowScreenTestTags.ROOT),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
    ) {
        when (now.kind) {
            NowStateKind.LISTENING,
            NowStateKind.LISTENING_PAUSED,
            NowStateKind.EVENT_NEARBY,
            NowStateKind.NOT_FOUND_YET,
            -> {
                ClockPreflightNotice(state = state.clockPreflight, onRetry = onRetryClockPreflight)
                NowStateStandbyContent(
                    state = now,
                    elapsedSeconds = standby.elapsedSeconds,
                    codeEntryStyle = standby.codeEntryStyle,
                    candidates = state.nearbyEventCards.map { it.toNowStateCandidate() },
                    omitsEvents = state.nearbyEventsOmitted,
                    onJoin = onJoinNearbyEvent,
                    onEnterCode = onOpenCodeEntry,
                    // "Back at discovery" is what callers assert with this tag.
                    modifier = Modifier.testTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST),
                    bluetoothWarning = bluetoothWarning,
                    howSensingWorks = howSensingWorks,
                )
            }
            NowStateKind.JOINING, NowStateKind.EVENT_FOUND -> NowStateJoiningContent(
                state = now,
                eventName = joinedEvent?.displayName ?: state.joiningEventName,
                onOpenDetails = onOpenDetails,
                bluetoothWarning = bluetoothWarning,
            )
            NowStateKind.RECORDING, NowStateKind.RECORDING_PAUSED, NowStateKind.SIGNAL_LOST -> if (joinedEvent != null) {
                NowStateLiveContent(
                    state = now,
                    eventName = joinedEvent.displayName,
                    recordCreated = liveRecord.recordIsStored,
                    recordFinished = liveRecord.recordIsStored && recordFinished,
                    onStop = onStop,
                    metrics = nowMetrics(sessionState, liveRecord.firstSightingAt, radarPeers, radarPeerLastHeardAtMillis),
                    onOpenDetails = onOpenDetails,
                    bluetoothWarning = bluetoothWarning,
                )
            }
            NowStateKind.SENSING_CONTINUES, NowStateKind.SENSING_CONTINUES_PAUSED -> NowStateSensingContinuesContent(
                state = now,
                onOpenDetails = onOpenDetails,
                bluetoothWarning = bluetoothWarning,
            )
            // Android has no "What we send" screen yet, so neither state links to it.
            NowStateKind.STOPPED -> NowStateStoppedContent(
                picture = picture,
                onViewRecord = stopRecord?.let { record -> { onViewRecord(record.id) } },
                onWhatWeSend = null,
                onLookForEvents = onLookForEvents,
            )
            NowStateKind.SAVED -> if (stopRecord != null) {
                NowStateSavedContent(
                    picture = picture,
                    eventName = stopRecord.eventName ?: stopRecord.eventCode,
                    onViewRecord = { onViewRecord(stopRecord.id) },
                    onLookForEvents = onLookForEvents,
                    onWhatWeSend = null,
                )
            }
        }
        EventJoinRefusal(sessionState, onOpenSettings)
    }
}

/** The states between which Now keeps its scroll position. */
private enum class NowScrollGroup { STANDBY, SESSION, AFTER_SESSION }

private fun NowStateKind.scrollGroup(): NowScrollGroup = when (this) {
    NowStateKind.LISTENING, NowStateKind.LISTENING_PAUSED, NowStateKind.EVENT_NEARBY, NowStateKind.NOT_FOUND_YET ->
        NowScrollGroup.STANDBY
    NowStateKind.JOINING, NowStateKind.EVENT_FOUND, NowStateKind.RECORDING, NowStateKind.RECORDING_PAUSED,
    NowStateKind.SIGNAL_LOST,
    -> NowScrollGroup.SESSION
    NowStateKind.STOPPED, NowStateKind.SAVED, NowStateKind.SENSING_CONTINUES, NowStateKind.SENSING_CONTINUES_PAUSED ->
        NowScrollGroup.AFTER_SESSION
}

/**
 * A new position at the top for each [group]. The group is saved with the
 * position, because Home is also built again from its saved state, and by then
 * the group can be another one.
 */
@Composable
private fun rememberNowScrollState(group: NowScrollGroup): ScrollState = rememberSaveable(
    group,
    saver = listSaver<ScrollState, Any>(
        save = { listOf(group.name, it.value) },
        restore = { (savedGroup, position) -> if (savedGroup == group.name) ScrollState(position as Int) else null },
    ),
) { ScrollState(0) }

/** Opens About sensing (iOS `HOW SENSING WORKS →`); nothing where the host provides no way to it. */
@Composable
private fun HowSensingWorksLink() {
    val openAboutSensing = LocalOpenAboutSensing.current ?: return
    // Drawn in capitals, read as words (DESIGN.md §15).
    val label = stringResource(R.string.now_how_sensing_works)
    NowTextControl(
        label = label,
        accessibilityLabel = label,
        trailingArrow = true,
        onClick = openAboutSensing,
        modifier = Modifier.testTag(NowScreenTestTags.HOW_SENSING_WORKS),
    )
}

/** A join in flight counts as sensing although the scan flow has no phase for it yet. */
private fun EventJoinUiState.nowPhase(): ScanPhaseKind = when {
    isAtRest() -> ScanPhaseKind.IDLE
    this is EventJoinUiState.Sensing && phase != ScanPhase.Idle -> phase.kind()
    else -> ScanPhaseKind.SENSING
}

internal fun EventJoinUiState.joinedEvent(): ScanEventSession? =
    when (val phase = (this as? EventJoinUiState.Sensing)?.phase) {
        is ScanPhase.EventFound -> phase.session
        is ScanPhase.Recording -> phase.session
        is ScanPhase.SignalLost -> phase.session
        else -> null
    }

/** iOS `EventSession.name`: the verified name, or the code when the event has none. */
private val ScanEventSession.displayName: String get() = eventName ?: eventCode

/** `eventIdHex` is the single gate for Join; `verification` only says why it is closed. */
private fun NearbyEventCard.toNowStateCandidate() = NowStateCandidate(
    eventCodeHashHex = eventCodeHashHex,
    name = beaconDisplayName,
    status = when {
        eventIdHex != null -> NowStateCandidate.Status.Joinable
        verification == NearbyEventCardVerification.RETRYING -> NowStateCandidate.Status.Retrying
        verification == NearbyEventCardVerification.NOT_REGISTERED -> NowStateCandidate.Status.NotRegistered
        else -> NowStateCandidate.Status.Checking
    },
    validFromEpochSeconds = displayValidFromEpochSeconds,
    validUntilEpochSeconds = displayValidUntilEpochSeconds,
)

/**
 * The live panel's figures, read again every second while Now is on screen: a
 * device that falls silent leaves LAST 5 MINUTES without a new observation,
 * and its last-heard time moves without a new list. Before any device has been
 * heard, that count is not known (iOS `recentlyDetectedDeviceCount`).
 */
@Composable
private fun nowMetrics(
    sessionState: EventJoinUiState,
    firstSightingAt: Instant?,
    radarPeers: List<SensingRadarPeerSignal>,
    lastHeardAtMillis: (String) -> Long?,
): NowStateMetrics {
    val clock = LocalSessionRadarClock.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowMillis by remember(clock) { mutableLongStateOf(clock()) }
    LaunchedEffect(clock, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                nowMillis = clock()
                delay(NOW_TICK_MILLIS)
            }
        }
    }
    val peersVerified = when (val phase = (sessionState as? EventJoinUiState.Sensing)?.phase) {
        is ScanPhase.Recording -> phase.peersVerified
        is ScanPhase.SignalLost -> phase.peersVerified
        else -> null
    }
    return NowStateMetrics(
        recentDevices = radarPeers.takeIf { it.isNotEmpty() }
            ?.count { RadarPeerLiveness.isCurrent(lastHeardAtMillis(it.displayId), nowMillis) },
        totalDevices = peersVerified,
        elapsedSeconds = firstSightingAt?.let { maxOf(0L, nowMillis - it.toEpochMilli()) / 1_000L } ?: 0L,
    )
}

private const val NOW_TICK_MILLIS = 1_000L

/**
 * iOS `bluetoothOff` (integration/ios-1.1.1 `CollectionHomeView.swift` 244–264),
 * except its notice: DESIGN.md §5 "dots carry color, words carry meaning" puts
 * `statusOff` (under AA as text on the page ground) on a status dot before
 * the words, and the words in `textPrimary`.
 */
@Composable
private fun BluetoothOffBlock(onFix: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = BeidSpacing.m)
            .testTag(NowScreenTestTags.BLUETOOTH_OFF),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NowStatusDot(BeidTheme.colors.statusOff, Modifier.testTag(NowScreenTestTags.BLUETOOTH_OFF_DOT))
            NowStyledText(
                text = stringResource(R.string.now_bluetooth_off_label),
                style = BeidFont.Library.labelMono11,
                color = BeidTheme.colors.textPrimary,
            )
        }
        NowTextControl(
            label = stringResource(R.string.now_bluetooth_fix),
            accessibilityLabel = stringResource(R.string.now_bluetooth_fix_accessibility),
            trailingArrow = true,
            onClick = onFix,
            modifier = Modifier.testTag(NowScreenTestTags.BLUETOOTH_FIX),
        )
        NowInstructionTile(
            title = stringResource(R.string.now_bluetooth_off_tile_title),
            body = stringResource(R.string.now_bluetooth_off_tile_body),
        )
        NowTextControl(
            label = stringResource(R.string.now_open_settings),
            accessibilityLabel = stringResource(R.string.now_open_settings_accessibility),
            trailingArrow = true,
            onClick = onOpenSettings,
            modifier = Modifier.testTag(NowScreenTestTags.BLUETOOTH_OPEN_SETTINGS),
        )
    }
}

/**
 * A decorative status dot, `BeidStatusPill`'s size, placed as the pill places
 * it: first in a vertically centered row spaced by [BeidSpacing.s]. It carries
 * color only and the text beside it carries the meaning, so it has no
 * semantics of its own.
 */
@Composable
private fun NowStatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(BeidSize.statusDot)
            .background(color, CircleShape)
            .clearAndSetSemantics {},
    )
}

/** iOS `instructionTile`: DO THIS NOW on a Flat 2b tile with the 12pt control radius. */
@Composable
private fun NowInstructionTile(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(BeidTheme.colors.surfaceTile, RoundedCornerShape(BeidRadius.control))
            .padding(BeidSpacing.m)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        NowStyledText(
            text = stringResource(R.string.now_do_this_now),
            style = BeidFont.Library.labelMono10,
            color = BeidTheme.colors.textSecondary,
        )
        Text(title, style = BeidFont.Library.title17.textStyle, color = BeidTheme.colors.textPrimary)
        Text(body, style = BeidFont.Library.body13.textStyle, color = BeidTheme.colors.textSecondary)
    }
}

/**
 * iOS `BeidTextControl`: a monospaced uppercase text action, optionally with a
 * trailing "→" that is announced as [accessibilityLabel] instead of read out.
 * DESIGN.md: controls inside a screen are text, never icons.
 */
@Composable
internal fun NowTextControl(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = BeidTheme.colors.textPrimary,
    disabledColor: Color = BeidTheme.colors.textSecondary,
    accessibilityLabel: String? = null,
    trailingArrow: Boolean = false,
    enabled: Boolean = true,
) {
    val text = if (trailingArrow) "$label →" else label
    Box(
        modifier = modifier
            .heightIn(min = BeidSpacing.xxl)
            .semantics(mergeDescendants = true) {
                if (accessibilityLabel != null) contentDescription = accessibilityLabel
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        NowStyledText(
            text = text,
            style = BeidFont.Library.labelMono11,
            color = if (enabled) color else disabledColor,
            modifier = if (accessibilityLabel != null) Modifier.clearAndSetSemantics {} else Modifier,
        )
    }
}

/** A Library style with its case applied (Compose text styles cannot carry case). */
@Composable
internal fun NowStyledText(text: String, style: BeidTextStyle, color: Color, modifier: Modifier = Modifier) {
    Text(text = style.cased(text), style = style.textStyle, color = color, modifier = modifier)
}

/** iOS `ElapsedTimeFormat.minutesSeconds`: `m:ss`, and `h:mm:ss` once shared says that hours show. */
internal fun formatElapsed(seconds: Long): String {
    val elapsed = maxOf(0L, seconds)
    if (elapsedShowsHours(elapsed)) return "%d:%02d:%02d".format(elapsed / 3_600, elapsed / 60 % 60, elapsed % 60)
    return "%d:%02d".format(elapsed / 60, elapsed % 60)
}
