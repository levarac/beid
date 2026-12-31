package org.levarac.beid.ui.designsystem

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.sensing.sessionWindowBars
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the bars draw and speak. The rules behind them are tested in shared's
 * `SessionWindowBarsTest`. The component is 330dp wide here, so each of the six
 * bars is 50dp wide with 6dp between them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w420dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SensingWindowBarsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val tag = "bars"
    private val ink = 0xFF0B0B0F.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val heard = 0xFF8E8E96.toInt()
    private val empty = 0xFF2A2A31.toInt()
    private val zone = TimeZone.getDefault()

    @Before fun useUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private fun session(vararg counts: Pair<Long, Int>): SessionAggregate {
        val input = createAggregationObservationInput()
        for ((window, count) in counts) {
            repeat(count) { assertTrue(addAggregationObservation(input, window, "peer-$it", null, false)) }
        }
        return aggregateObservationsForSession(input, windowsPerBand = 1)
    }

    private fun capture(aggregate: SessionAggregate?, currentWindow: Long?, fontScale: Float = 1f): Bitmap =
        compose.captureNode(tag) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme {
                    Box(Modifier.testTag(tag).width(330.dp).background(BeidTheme.colors.textPrimary)) {
                        SensingWindowBars(
                            bars = sessionWindowBars(aggregate, currentWindow, 300),
                            newestLabel = "NOW",
                            spokenCounts = R.string.sensing_window_bars_accessibility_live,
                        )
                    }
                }
            }
        }

    private fun Bitmap.at(xDp: Double, yDp: Double): Int = getPixel((xDp * 3).toInt(), (yDp * 3).toInt())

    /** JDK 21 puts a narrow no-break space before AM and PM, JDK 17 an ordinary one. */
    private fun plainSpaces(text: String) = text.replace('\u202F', ' ')

    private fun spoken(): String? = compose.onNodeWithTag(SensingWindowBars.TEST_TAG).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.let(::plainSpaces)

    private fun shown(): List<String> {
        fun texts(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { plainSpaces(it.text) } +
                node.children.flatMap(::texts)
        return texts(compose.onNodeWithTag(SensingWindowBars.TEST_TAG, useUnmergedTree = true).fetchSemanticsNode())
    }

    /** Bars stand on the line at 40dp. Bar n covers x from 56n to 56n + 50. */
    @Test
    fun barsAreDrawnAtTheirHeightWidthAndColor() {
        val bitmap = capture(session(98L to 1, 99L to 14, 100L to 3), 100)
        assertEquals("a thin empty bar", empty, bitmap.at(25.0, 38.0))
        assertEquals("is 4dp high", ink, bitmap.at(25.0, 35.0))
        assertEquals("the gap", ink, bitmap.at(53.0, 38.0))
        assertEquals("one device", heard, bitmap.at(193.0, 25.0))
        assertEquals("is 16dp high", ink, bitmap.at(193.0, 23.0))
        assertEquals("fourteen devices are 40dp high", heard, bitmap.at(249.0, 1.0))
        assertEquals("the current window is white", white, bitmap.at(305.0, 21.0))
        assertEquals("three devices are 20dp high", ink, bitmap.at(305.0, 19.0))
        assertEquals("the last bar reaches the edge", white, bitmap.at(329.0, 30.0))
    }

    @Test
    fun theCurrentWindowStaysWhiteWithoutADetection() {
        val bitmap = capture(session(98L to 1), 100)
        assertEquals(white, bitmap.at(305.0, 38.0))
        assertEquals(ink, bitmap.at(305.0, 35.0))
    }

    /** Window 95 starts 28500 seconds after midnight. */
    @Test
    fun theLabelsAreTheStartOfTheOldestWindowAndTheNewestLabel() {
        capture(session(98L to 4), 100)
        assertEquals(listOf("7:55 AM", "NOW"), shown())
    }

    @Test
    fun oneSummarySpeaksForTheWholeRow() {
        capture(session(98L to 4), 100)
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 4, 0, 0. " +
                "The last number is the current interval. The chart starts at 7:55 AM.",
            spoken(),
        )
        assertEquals(
            "no part of the row is read on its own",
            0,
            compose.onNodeWithTag(SensingWindowBars.TEST_TAG).fetchSemanticsNode().children.size,
        )
    }

    /** A saved Record has no current window: its bars end at the last one with a detection. */
    @Test
    fun aSavedRecordNamesTheEndInsteadOfNow() {
        captureSaved(newestLabel = "8:24 AM", endTime = "8:24 AM")
        assertEquals(listOf("7:55 AM", "8:24 AM"), shown())
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 4, 0, 1. " +
                "The last number is the last interval of the session. " +
                "The chart starts at 7:55 AM. The chart ends at 8:24 AM.",
            spoken(),
        )
    }

    @Test
    fun anUnknownEndIsNotSpoken() {
        captureSaved(newestLabel = "END", endTime = null)
        assertEquals(listOf("7:55 AM", "END"), shown())
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 4, 0, 1. " +
                "The last number is the last interval of the session. The chart starts at 7:55 AM.",
            spoken(),
        )
    }

    private fun captureSaved(newestLabel: String, endTime: String?) = compose.captureNode(tag) {
        BeidAppTheme {
            Box(Modifier.testTag(tag).width(330.dp).background(BeidTheme.colors.textPrimary)) {
                SensingWindowBars(
                    bars = sessionWindowBars(session(98L to 4, 100L to 1), null, 300),
                    newestLabel = newestLabel,
                    spokenCounts = R.string.sensing_window_bars_accessibility_saved,
                    endTime = endTime,
                )
            }
        }
    }

    @Test
    fun withoutAWindowOfTheSessionNothingIsSpoken() {
        capture(null, 100)
        assertNull(spoken())
        assertEquals(listOf("7:55 AM", "NOW"), shown())
    }

    @Test
    fun largeTextKeepsBothLabelsWhole() {
        val normal = capture(session(98L to 4), 100)
        val large = capture(session(98L to 4), 100, fontScale = 2f)
        assertTrue("the labels grow downwards", large.height > normal.height)
        assertEquals("the bars keep their place", heard, large.at(193.0, 25.0))
        val (start, now) = compose.onNodeWithTag(SensingWindowBars.TEST_TAG, useUnmergedTree = true)
            .fetchSemanticsNode().children.map { it.boundsInRoot }.takeLast(2)
        assertTrue("the labels do not overlap", start.right <= now.left)
        assertTrue("the newest label ends at the right edge", now.right <= 330 * 3f)
    }
}
