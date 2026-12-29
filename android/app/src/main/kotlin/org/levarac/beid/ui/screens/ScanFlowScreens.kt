package org.levarac.beid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.levarac.beid.R
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.navigation.LocalOpenAboutSensing
import org.levarac.beid.sensing.BARNARD_ENGINE_ENIN_SECONDS
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.RadarPeerLiveness
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.sensing.elapsedShowsHours
import org.levarac.beid.shared.sensing.sessionWindowBars
import org.levarac.beid.ui.designsystem.BeidLiveSessionPanel
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.designsystem.BeidTextControl
import org.levarac.beid.ui.designsystem.BeidTextControlGlyph
import org.levarac.beid.ui.designsystem.SensingRadar
import org.levarac.beid.ui.designsystem.SensingRadarPeer
import org.levarac.beid.ui.designsystem.SensingWindowBars
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The live details of a joined event: one ink panel for all four phases, with
 * the instruction and the controls below it. Ports iOS `SensingSessionSurface`
 * (`ios/Beid/Views/SensingView.swift`).
 *
 * It is part of the scrolling column of Sensing details ([SensingDetailsContent]);
 * the page's bar with Back stays visible above it and the Stop button below it. Its children are
 * measured with unbounded height, so nothing here may call `fillMaxSize`.
 *
 * One tick per second reads [LocalSessionRadarClock] once. The radar, the
 * elapsed time and the window bars use that one value, so they change together,
 * and the bars move at a new window even when nothing is heard.
 *
 * [liveSession] has no default on purpose: a caller that forgets it would show
 * a panel without its start time, elapsed time and bars.
 */
@Composable
fun ScanFlowScreen(
    phase: ScanPhase,
    liveSession: LiveSession,
    picture: ArrivalFrame? = null,
    showSimulateSignalLost: Boolean = false,
    onSimulateSignalLost: () -> Unit,
    onResumeSensing: () -> Unit,
    radarPeers: List<SensingRadarPeerSignal> = emptyList(),
    radarPeerLastHeardAtMillis: (String) -> Long? = { null },
) {
    // No event while waiting, also when the joined one has a name: iOS passes none there.
    val event = when (phase) {
        ScanPhase.Idle, ScanPhase.Sensing -> null
        is ScanPhase.EventFound -> phase.session
        is ScanPhase.Recording -> phase.session
        is ScanPhase.SignalLost -> phase.session
    }
    val devicesHeard = when (phase) {
        ScanPhase.Idle, ScanPhase.Sensing -> 0
        // Every device of the session is in this list; the radar leaves out the silent ones.
        is ScanPhase.EventFound -> radarPeers.size
        is ScanPhase.Recording -> phase.peersVerified
        is ScanPhase.SignalLost -> phase.peersVerified
    }
    val recordCreated = phase is ScanPhase.Recording && liveSession.record.recordIsStored
    val firstSightingAt = liveSession.record.firstSightingAt
    val aggregate = sessionAggregate(liveSession)
    val nowMillis = secondTicks()

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
        BeidLiveSessionPanel(Modifier.testTag(ScanPanelTestTags.PANEL)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                PanelHeader(isSignalLost = phase is ScanPhase.SignalLost, event, firstSightingAt)
                if (picture != null) FirstMoments(picture, onInk = true)
                else SessionRadar(radarPeers, radarPeerLastHeardAtMillis, nowMillis, aggregate?.windowCount ?: 0)
                if (event == null) {
                    PanelCaption(R.string.scan_panel_waiting, Modifier.testTag(ScanPanelTestTags.WAITING_CAPTION))
                }
                if (recordCreated) {
                    PanelCaption(R.string.scan_panel_record_saved, Modifier.testTag(ScanPanelTestTags.RECORD_CREATED))
                }
                PanelMetrics(devicesHeard, elapsedSeconds(firstSightingAt, nowMillis))
                SensingWindowBars(
                    bars = sessionWindowBars(
                        aggregate = aggregate,
                        currentWindowIndex = Math.floorDiv(nowMillis, BARNARD_ENGINE_ENIN_SECONDS * 1_000L),
                        eninSeconds = BARNARD_ENGINE_ENIN_SECONDS,
                    ),
                    newestLabel = stringResource(R.string.sensing_window_bars_now),
                    spokenCounts = R.string.sensing_window_bars_accessibility_live,
                )
            }
        }
        if (phase is ScanPhase.SignalLost) {
            BodyText(stringResource(R.string.scan_panel_signal_lost_message, phase.session.displayName))
            // Goes on with the same session. A restart would lose the devices heard so far.
            BeidSecondaryButton(
                text = stringResource(R.string.scan_panel_try_again),
                contentColor = BeidTheme.colors.textPrimary,
                borderColor = BeidTheme.colors.textPrimary,
                onClick = onResumeSensing,
                modifier = Modifier.testTag(EventJoinScreenTestTags.RESUME_BUTTON),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
            if (recordCreated) {
                Text(
                    text = stringResource(R.string.scan_panel_can_stop),
                    style = BeidFont.Library.title16.textStyle,
                    color = BeidTheme.colors.textPrimary,
                )
            }
            BodyText(
                stringResource(if (event == null) R.string.scan_sensing_message else R.string.scan_panel_keep_open),
            )
        }
        val openAboutSensing = LocalOpenAboutSensing.current
        if (openAboutSensing != null && phase !is ScanPhase.Recording) {
            val howSensingWorks = stringResource(R.string.now_how_sensing_works)
            BeidTextControl(
                text = howSensingWorks,
                glyph = BeidTextControlGlyph.trailing("→", announcing = howSensingWorks),
                onClick = openAboutSensing,
                modifier = Modifier.align(Alignment.CenterHorizontally).testTag(ScanPanelTestTags.ABOUT),
            )
        }
        // Debug builds only (beid#651), like iOS. No code detects a real signal
        // loss, so this is the only route to SignalLost.
        if (showSimulateSignalLost && phase is ScanPhase.Recording) {
            BeidSecondaryButton(
                text = stringResource(R.string.event_join_simulate_signal_lost),
                contentColor = BeidTheme.colors.actionPrimary,
                borderColor = BeidTheme.colors.actionPrimary,
                onClick = onSimulateSignalLost,
                modifier = Modifier.testTag(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON),
            )
        }
    }
}

/**
 * A join on its way: the permission is being asked for, or the registry is being
 * read. No event is joined yet, so there is no status pill. Draws nothing for
 * any other [state].
 */
@Composable
fun JoinInProgressScreen(state: EventJoinUiState) {
    val headingText = when (state) {
        EventJoinUiState.RequestingPermission -> R.string.event_join_status_requesting_permission
        EventJoinUiState.VerifyingRegistry -> R.string.event_join_status_verifying_registry
        else -> return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
    ) {
        Text(
            text = stringResource(headingText),
            style = MaterialTheme.typography.headlineSmall,
            color = BeidTheme.colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        CircularProgressIndicator(color = BeidTheme.colors.actionPrimary)
    }
}

/**
 * The panel's wall clock, in epoch milliseconds: the same base as
 * Barnard's event timestamps. Injectable so tests can drive time.
 */
internal val LocalSessionRadarClock = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

/** Where the panel replays the session. Injectable so tests can drive it. */
internal val LocalSessionMetricsDispatcher = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/** Test tags of the live Sensing panel, equal to the iOS identifiers where iOS has one. */
internal object ScanPanelTestTags {
    const val PANEL = "scan.live-panel"
    const val WAITING_CAPTION = "scan.detecting.caption"
    const val RECORD_CREATED = "scan.record-created"
    const val ELAPSED = "scan.elapsed"
    const val ABOUT = "scan.about"
}

/** Test-only: the dim flag of every peer the session radar is given, in order. Never an id. */
internal val SessionRadarDimmedPeers = SemanticsPropertyKey<List<Boolean>>("SessionRadarDimmedPeers")

private const val PANEL_TICK_MILLIS = 1_000L

/** The event's name or, when the verified join carried none, its whole code (iOS `EventSession.name`). */
private val ScanEventSession.displayName: String get() = eventName ?: eventCode

private fun elapsedSeconds(firstSightingAt: Instant?, nowMillis: Long): Long =
    if (firstSightingAt == null) 0 else maxOf(0, (nowMillis - firstSightingAt.toEpochMilli()) / 1_000)

/** iOS `ElapsedTimeFormat.minutesSeconds`; shared code decides from when the hours show. */
private fun formatSessionElapsed(seconds: Long): String =
    if (elapsedShowsHours(seconds)) {
        "%d:%02d:%02d".format(seconds / 3_600, seconds / 60 % 60, seconds % 60)
    } else {
        formatElapsed(seconds)
    }

/** The wall clock, read once per second (iOS `TimelineView(.periodic(from: .now, by: 1))`). */
@Composable
private fun secondTicks(): Long {
    val clock = LocalSessionRadarClock.current
    var nowMillis by remember(clock) { mutableLongStateOf(clock()) }
    LaunchedEffect(clock) {
        while (true) {
            delay(PANEL_TICK_MILLIS)
            nowMillis = clock()
        }
    }
    return nowMillis
}

/**
 * The aggregate of the session, or null before the first detection.
 *
 * An evaluation replays the whole session. So it runs only while this is on
 * screen, off the main thread, for a new evaluator (which a detection brings,
 * never a tick), and at most once per second: `snapshotFlow` hands over the
 * latest evaluator after the pause and skips the ones between.
 */
@Composable
private fun sessionAggregate(liveSession: LiveSession): SessionAggregate? {
    val dispatcher = LocalSessionMetricsDispatcher.current
    val evaluateMetrics by rememberUpdatedState(liveSession.evaluateMetrics)
    val firstSightingAt = liveSession.record.firstSightingAt ?: return null
    // Another start is another session: it must not show the bars of the last one.
    return key(firstSightingAt) {
        val aggregate by produceState<SessionAggregate?>(null, dispatcher) {
            snapshotFlow { evaluateMetrics }.collect { evaluate ->
                value = withContext(dispatcher) { evaluate().aggregate }
                delay(PANEL_TICK_MILLIS)
            }
        }
        aggregate
    }
}

/** State, event and start time. The first two announce their changes. */
@Composable
private fun PanelHeader(isSignalLost: Boolean, event: ScanEventSession?, firstSightingAt: Instant?) {
    val colors = BeidTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
        Row(
            modifier = Modifier
                .testTag(EventJoinScreenTestTags.PHASE_STATUS)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(BeidSize.statusDot)
                    .background(if (isSignalLost) colors.statusPending else colors.statusOn, CircleShape),
            )
            NowStyledText(
                text = stringResource(if (isSignalLost) R.string.scan_panel_signal_lost else R.string.scan_panel_sensing),
                style = BeidFont.Library.labelMono11,
                color = colors.textSecondaryOnInk,
            )
        }
        Text(
            text = event?.displayName ?: stringResource(R.string.scan_sensing_heading),
            style = BeidFont.Library.title19.textStyle,
            color = colors.labelOnActionPrimary,
            modifier = Modifier.fillMaxWidth().semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        if (firstSightingAt != null) {
            val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                .withLocale(LocalConfiguration.current.locales[0])
                .withZone(ZoneId.systemDefault())
                .format(firstSightingAt)
            Text(
                text = stringResource(R.string.scan_panel_since, time),
                style = BeidFont.Library.body15.textStyle,
                color = colors.textSecondaryOnInk,
            )
        }
    }
}

/**
 * The radar and its caption, which makes the five minutes visible and not only
 * spoken.
 *
 * [RadarPeerLiveness] dims a silent peer and then drops it. The last-heard time
 * is read on every tick and never from [radarPeers], because a signal sample
 * moves it without a new list. No edges: one would suggest a two-way link that
 * no device measures. Ids only place a node.
 */
@Composable
private fun SessionRadar(
    radarPeers: List<SensingRadarPeerSignal>,
    lastHeardAtMillis: (String) -> Long?,
    nowMillis: Long,
    observedWindowCount: Int,
) {
    val peers = radarPeers.mapNotNull { peer ->
        val lastHeard = lastHeardAtMillis(peer.displayId)
        if (!RadarPeerLiveness.isCurrent(lastHeard, nowMillis)) return@mapNotNull null
        SensingRadarPeer(peer.displayId, peer.dbm, isDimmed = RadarPeerLiveness.isDimmed(lastHeard, nowMillis))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().semantics { this[SessionRadarDimmedPeers] = peers.map { it.isDimmed } },
            contentAlignment = Alignment.Center,
        ) {
            SensingRadar(
                peers = peers,
                mutualDeviceCount = 0,
                observedWindowCount = observedWindowCount,
                showsEdges = false,
                size = minOf(BeidSize.liveSessionRadarField, maxWidth),
            )
        }
        Text(
            text = BeidFont.Library.labelMono11.cased(stringResource(R.string.radar_time_window_caption)),
            style = BeidFont.Library.labelMono11.textStyle,
            color = BeidTheme.colors.textSecondaryOnInk,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Two equal columns without a gap, as on iOS. A number wider than its half, such
 * as an elapsed time of some hours on a narrow phone, keeps its size on one line
 * and takes the room from the other, which is iOS's rule for its large panel.
 * They stack when both do not fit, and at the large text sizes at which iOS
 * stacks them. Without [elapsedSeconds] the devices stand alone.
 */
@Composable
internal fun PanelMetrics(devicesHeard: Int, elapsedSeconds: Long?) {
    val devices = devicesHeard.toString()
    val devicesLabel = if (devicesHeard == 1) R.string.scan_panel_device_heard else R.string.scan_panel_devices_heard
    if (elapsedSeconds == null) {
        val tag = Modifier.testTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW)
        PanelMetric(devices, devicesLabel, tag.fillMaxWidth())
        return
    }
    val elapsed = formatSessionElapsed(elapsedSeconds)
    val devicesTag = Modifier.testTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW)
    val elapsedTag = Modifier.testTag(ScanPanelTestTags.ELAPSED)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val half = maxWidth / 2
        val numbersWidth = with(LocalDensity.current) {
            listOf(devices, elapsed).sumOf { measurer.measure(it, BeidFont.Library.displayNumber40.textStyle).size.width }.toDp()
        }
        if (LocalDensity.current.fontScale >= AccessibilityFontScale || numbersWidth + BeidSpacing.s > maxWidth) {
            Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.l)) {
                PanelMetric(devices, devicesLabel, devicesTag.fillMaxWidth())
                PanelMetric(elapsed, R.string.scan_panel_elapsed, elapsedTag.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth()) {
                PanelMetric(devices, devicesLabel, devicesTag.weight(1f))
                PanelMetric(elapsed, R.string.scan_panel_elapsed, elapsedTag.widthIn(min = half))
            }
        }
    }
}

@Composable
private fun PanelMetric(value: String, label: Int, modifier: Modifier) {
    Column(
        modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
    ) {
        Text(
            text = value,
            style = BeidFont.Library.displayNumber40.textStyle,
            color = BeidTheme.colors.labelOnActionPrimary,
            softWrap = false,
        )
        PanelCaption(label)
    }
}

@Composable
private fun PanelCaption(text: Int, modifier: Modifier = Modifier) = NowStyledText(
    text = stringResource(text),
    style = BeidFont.Library.labelMono10,
    color = BeidTheme.colors.textSecondaryOnInk,
    modifier = modifier,
)

@Composable
private fun BodyText(text: String) =
    Text(text, style = BeidFont.Library.body13.textStyle, color = BeidTheme.colors.textSecondary)
