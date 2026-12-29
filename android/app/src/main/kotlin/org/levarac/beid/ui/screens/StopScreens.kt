package org.levarac.beid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.withContext
import org.levarac.beid.R
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.sensing.BARNARD_ENGINE_ENIN_SECONDS
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SealedSession
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.sensing.recordingShowsDates
import org.levarac.beid.shared.sensing.sessionWindowBars
import org.levarac.beid.shared.sigil.SigilInput
import org.levarac.beid.ui.designsystem.BeidLiveSessionPanel
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.RecordSigilPlacement
import org.levarac.beid.ui.designsystem.RecordSigilSlot
import org.levarac.beid.ui.designsystem.STATE_CONTENT_MAX_WIDTH
import org.levarac.beid.ui.designsystem.SensingWindowBars
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidRadius
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The body of "Record saved": what the session that just ended left behind.
 * Ports iOS `SensingSealedView` (`ios/Beid/Views/RecordingView.swift`) as one
 * column on every width. The page around it has the title and Done.
 *
 * A time that is not known is left out and never guessed. [sigilInput] is the
 * Record's stored Sigil; `null` draws the neutral ring.
 */
@Composable
internal fun RecordSavedScreen(result: ScanStopResult.Sealed, sigilInput: SigilInput?, modifier: Modifier = Modifier, picture: ArrivalFrame? = null) {
    val session = result.session
    val colors = BeidTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val first = session.firstDetectionAt
    val last = session.lastDetectionAt
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BeidLiveSessionPanel(
            Modifier
                .widthIn(max = STATE_CONTENT_MAX_WIDTH)
                .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.m)
                .testTag(StopSensingTestTags.SAVED),
        ) {
            Text(
                text = result.eventName ?: session.eventCode,
                style = BeidFont.Library.title19.textStyle,
                color = colors.labelOnActionPrimary,
                modifier = Modifier.fillMaxWidth().semantics { heading() },
            )
            Text(
                text = if (first != null && last != null) {
                    stringResource(R.string.sensing_saved_range, detectionRange(first, last, locale))
                } else {
                    stringResource(R.string.sensing_saved_title)
                },
                style = BeidFont.Library.body15.textStyle,
                color = colors.textSecondaryOnInk,
                modifier = Modifier.padding(top = BeidSpacing.s),
            )
            if (picture != null) FirstMoments(picture, onInk = true)
            else BoxWithConstraints(
                Modifier.fillMaxWidth().padding(top = BeidSpacing.xl, bottom = BeidSpacing.l),
                contentAlignment = Alignment.Center,
            ) {
                RecordSigilSlot(
                    input = sigilInput,
                    placement = RecordSigilPlacement.SensingSealed,
                    isDeviceRecord = true,
                    size = minOf(RecordSigilPlacement.SensingSealed.size, maxWidth),
                )
            }
            val endTime = last?.let { shortTime(locale).format(it) }
            SensingWindowBars(
                bars = sessionWindowBars(sealedAggregate(session), currentWindowIndex = null, eninSeconds = BARNARD_ENGINE_ENIN_SECONDS),
                newestLabel = endTime ?: stringResource(R.string.sensing_window_bars_end),
                spokenCounts = R.string.sensing_window_bars_accessibility_saved,
                endTime = endTime,
            )
            Box(
                Modifier
                    .padding(top = BeidSpacing.l, bottom = BeidSpacing.m)
                    .fillMaxWidth()
                    .height(BeidSize.hairline)
                    .background(colors.strokeHairlineOnInk),
            )
            PanelMetrics(
                devicesHeard = session.detectedDeviceCount,
                elapsedSeconds = if (first != null && last != null) Duration.between(first, last).seconds else null,
            )
            YouCanClose(Modifier.padding(top = BeidSpacing.l + BeidSpacing.m, bottom = BeidSpacing.l))
        }
    }
}

@Composable
private fun YouCanClose(modifier: Modifier) {
    val colors = BeidTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.strokeHairlineOnInk, RoundedCornerShape(BeidRadius.card))
            .padding(BeidSpacing.m),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        val body = BeidFont.Library.body13.textStyle
        NowStyledText(
            text = stringResource(R.string.sensing_saved_can_close),
            style = BeidFont.Library.labelMono10,
            color = colors.labelOnActionPrimary,
        )
        Text(stringResource(R.string.sensing_saved_on_device), style = body, color = colors.labelOnActionPrimary)
        Text(
            text = stringResource(R.string.record_explainer),
            style = body,
            color = colors.labelOnActionPrimary,
            modifier = Modifier.testTag(StopSensingTestTags.SAVED_EXPLAINER),
        )
    }
}

/** The windows of the ended session, or null until its one replay, off the main thread, is done. */
@Composable
private fun sealedAggregate(session: SealedSession): SessionAggregate? {
    val dispatcher = LocalSessionMetricsDispatcher.current
    val aggregate by produceState<SessionAggregate?>(null, session, dispatcher) {
        value = withContext(dispatcher) { session.evaluateMetrics().aggregate }
    }
    return aggregate
}

private fun shortTime(locale: Locale): DateTimeFormatter =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(ZoneId.systemDefault())

/** iOS `ElapsedTimeFormat.range`. Shared code decides from the two local days whether the dates show. */
private fun detectionRange(first: Instant, last: Instant, locale: Locale): String {
    val zone = ZoneId.systemDefault()
    fun startOfDay(time: Instant) = time.atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond().toDouble()
    val format = if (recordingShowsDates(startOfDay(first), startOfDay(last))) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(zone)
    } else {
        shortTime(locale)
    }
    return "${format.format(first)} – ${format.format(last)}"
}

/** iOS `DS.Layout.collectionContentMaxWidth`, which iOS uses for this one message. */
private val NotSavedMaxWidth = 960.dp

/**
 * The body of "Record not saved": a Record was due and could not be stored
 * (iOS `ScanFlowView.stopOutcomeView`). It does not say that the app can be closed.
 */
@Composable
internal fun RecordNotSavedScreen(onBackToNow: () -> Unit, modifier: Modifier = Modifier) {
    val colors = BeidTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyBlock(Modifier.widthIn(max = NotSavedMaxWidth).padding(BeidSpacing.pageMargin)) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BeidSpacing.m),
            ) {
                Text(
                    text = stringResource(R.string.sensing_not_saved_title),
                    style = BeidFont.Library.title17.textStyle,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.sensing_not_saved_message),
                    style = BeidFont.Library.body13.textStyle,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(StopSensingTestTags.NOT_SAVED_MESSAGE),
                )
                BeidPrimaryButton(
                    text = stringResource(R.string.sensing_not_saved_action),
                    containerColor = colors.actionPrimary,
                    contentColor = colors.labelOnActionPrimary,
                    onClick = onBackToNow,
                    modifier = Modifier.testTag(StopSensingTestTags.NOT_SAVED_ACTION),
                )
            }
        }
    }
}
