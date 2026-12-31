package org.levarac.beid.ui.designsystem

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.levarac.beid.R
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.sensing.SessionWindowBarTone
import org.levarac.beid.shared.sensing.SessionWindowBars
import org.levarac.beid.shared.sensing.sessionWindowBars
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The last six five-minute windows of a session as bars on an ink ground, oldest
 * on the left. Ports iOS `SensingWindowBars` (`ios/Beid/Views/SensingView.swift`).
 *
 * Shared [SessionWindowBars] decides the counts, heights and tones and which
 * numbers are spoken. This draws them, with the start time of the oldest window
 * below the first bar and [invoke]'s `newestLabel` below the last one.
 * `spokenCounts` is the sentence that takes the spoken numbers as its only
 * argument. A saved Record passes `endTime`, the time of its last detection, to
 * have it spoken too. TalkBack reads one summary for the whole row, or skips the
 * row when there is nothing to speak.
 */
object SensingWindowBars {
    /** iOS `accessibilityIdentifier("sensing.window-bars")`. */
    const val TEST_TAG = "sensing.window-bars"

    /** Room for the highest bar, so the labels do not move when a bar grows. */
    private val rowHeight = 40.dp

    @Composable
    operator fun invoke(
        bars: SessionWindowBars,
        newestLabel: String,
        @StringRes spokenCounts: Int,
        modifier: Modifier = Modifier,
        endTime: String? = null,
    ) {
        val locale = LocalConfiguration.current.locales[0]
        val startTime = bars.oldestWindowStart?.let { start ->
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                .withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(start))
        }
        val numbers = NumberFormat.getIntegerInstance(locale)
        val counts = (0 until bars.spokenWindowCount).mapNotNull(bars::spokenPeerCountAt)
        val summary = if (counts.isEmpty()) {
            null
        } else {
            listOfNotNull(
                stringResource(spokenCounts, counts.joinToString(", ") { numbers.format(it) }),
                startTime?.let { stringResource(R.string.sensing_window_bars_accessibility_start, it) },
                endTime?.let { stringResource(R.string.sensing_window_bars_accessibility_end, it) },
            ).joinToString(" ")
        }
        val colors = BeidTheme.colors
        val labelStyle = BeidFont.Library.labelMono10Tight.textStyle

        Column(
            // The tag stays outside clearAndSetSemantics, which would drop it.
            modifier = modifier
                .testTag(TEST_TAG)
                .clearAndSetSemantics { if (summary != null) contentDescription = summary }
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(rowHeight),
                horizontalArrangement = Arrangement.spacedBy(BeidSize.observationChartBarGap),
                verticalAlignment = Alignment.Bottom,
            ) {
                for (bar in (0 until bars.barCount).mapNotNull(bars::barAt)) {
                    val color = when (bar.tone) {
                        SessionWindowBarTone.CURRENT -> colors.labelOnActionPrimary
                        SessionWindowBarTone.HEARD -> colors.textSecondaryOnInk
                        SessionWindowBarTone.EMPTY -> colors.strokeHairlineOnInk
                    }
                    Box(Modifier.weight(1f).height(bar.height.dp).background(color))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
                Text(startTime.orEmpty(), Modifier.weight(1f), colors.textSecondaryOnInk, style = labelStyle)
                Text(newestLabel, color = colors.labelOnActionPrimary, style = labelStyle)
            }
        }
    }
}

@Preview(name = "Window bars — a gap and a current window", showBackground = true, backgroundColor = 0xFF0B0B0F)
@Composable
private fun SensingWindowBarsPreview() = BeidAppTheme {
    val input = createAggregationObservationInput()
    for ((window, count) in listOf(96L to 1, 97L to 4, 99L to 14, 100L to 2)) {
        repeat(count) { addAggregationObservation(input, window, "peer-$it", null, false) }
    }
    SensingWindowBars(
        bars = sessionWindowBars(aggregateObservationsForSession(input, windowsPerBand = 1), 100, 300),
        newestLabel = stringResource(R.string.sensing_window_bars_now),
        spokenCounts = R.string.sensing_window_bars_accessibility_live,
    )
}
