package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Now state views at large text on a 320 dp wide screen, and the two
 * layouts that change shape when they run out of width.
 *
 * Text is scaled linearly (every size exactly doubled). Android 14's own 200%
 * setting scales large text less than that, so this is the harder case.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateLayoutTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var view: ComposeView

    private fun show(fontScale: Float, content: @Composable () -> Unit) {
        composeTestRule.runOnUiThread {
            view = ComposeView(composeTestRule.activity)
            composeTestRule.activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    BeidAppTheme {
                        Column(
                            Modifier.fillMaxSize().background(BeidTheme.colors.surfaceCanvas)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = BeidSpacing.pageMargin),
                        ) { content() }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }

    private fun SemanticsNode.unclippedBounds() =
        Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    private fun texts(): List<SemanticsNode> = composeTestRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        .descendants().filter { it.config.contains(SemanticsProperties.Text) }

    private fun SemanticsNode.label() =
        config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()

    @Test
    fun onANarrowScreenNothingIsCutOffBrokenOrOverlapsAtAnyTextSize() =
        listOf(1f, 1.3f, 2f).forEach { assertTextIsWhole(it, screenWidthDp = 320) }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun onACommonScreenNothingIsCutOffBrokenOrOverlapsAtAnyTextSize() =
        listOf(1f, 1.3f, 2f).forEach { assertTextIsWhole(it, screenWidthDp = 411) }

    private fun assertTextIsWhole(fontScale: Float, screenWidthDp: Int) {
        for (sample in nowStateSamples) {
            show(fontScale) { sample.draw {} }
            val texts = texts()
            assertTrue(texts.size >= 2, "${sample.name} draws its text")
            for (node in texts) {
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val name = "${sample.name} at $fontScale: \"${node.label()}\""
                // Not hasVisualOverflow: it compares the box with the width offered, not with the lines drawn.
                val drawn = layouts.single()
                assertTrue(drawn.multiParagraph.height <= drawn.size.height, "$name loses height")
                for (line in 0 until drawn.lineCount) {
                    assertTrue(!drawn.isLineEllipsized(line), "$name is shortened")
                    assertTrue(
                        drawn.getLineLeft(line) >= 0f && drawn.getLineRight(line) <= drawn.size.width + 0.5f,
                        "$name line $line is wider than its box",
                    )
                    if (line < drawn.lineCount - 1) {
                        val end = drawn.getLineEnd(line)
                        assertTrue(
                            node.label()[end - 1].isWhitespace() || node.label()[end].isWhitespace(),
                            "$name breaks a word after \"${node.label().substring(0, end)}\"",
                        )
                    }
                }
                val bounds = node.unclippedBounds()
                assertTrue(bounds.left >= 0f && bounds.right <= screenWidthDp * PX, "$name leaves the screen: $bounds")
            }
            for ((index, first) in texts.withIndex()) {
                for (second in texts.drop(index + 1)) {
                    val shared = first.unclippedBounds().intersect(second.unclippedBounds())
                    assertTrue(
                        shared.width <= 0f || shared.height <= 0f,
                        "${sample.name}: \"${first.label()}\" overlaps \"${second.label()}\"",
                    )
                }
            }
        }
    }

    /** An event without a name shows its code, and the full code is 64 characters without a space. */
    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
    fun aFullEventCodeWrapsAndIsNotCutAtTwiceTheTextSize() {
        val code = "0123456789abcdef".repeat(4)
        val cards = listOf(
            NowStateSample("joining card") { SampleJoining(NowStateKind.EVENT_FOUND, code, it) },
            NowStateSample("ink panel") { SampleLive(NowStateKind.RECORDING, it, eventName = code) },
            NowStateSample("saved card") { NowStateSavedContent(code, {}, {}, onWhatWeSend = null) },
        )
        for (sample in cards) {
            val card = sample.name
            show(fontScale = 2f) { sample.draw {} }
            val node = texts().single { it.label() == code }
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val drawn = layouts.single()
            assertTrue(drawn.lineCount > 1, "$card: the code wraps")
            assertEquals(64, drawn.getLineEnd(drawn.lineCount - 1), "$card: the last line ends with the code")
            assertTrue(drawn.multiParagraph.height <= drawn.size.height, "$card: no line is cut off")
            for (line in 0 until drawn.lineCount) {
                assertTrue(!drawn.isLineEllipsized(line), "$card: line $line is shortened")
                assertTrue(drawn.getLineRight(line) <= drawn.size.width + 0.5f, "$card: line $line is wider than its box")
            }
            val bounds = node.unclippedBounds()
            assertTrue(bounds.left >= 0f && bounds.right <= 360 * PX, "$card: the code leaves the screen: $bounds")
        }
    }

    @Test
    fun atTwiceTheTextSizeEveryButtonIsReachableByScrolling() {
        val expected = mapOf(
            "listening" to 1, "listening-unjoinable-events" to 5, "listening-paused" to 0, "event-nearby" to 2,
            "not-found-yet" to 1, "joining" to 1, "joining-without-a-name" to 1, "event-found" to 1,
            "recording" to 1, "recording-record-created" to 1, "recording-paused" to 1, "signal-lost" to 1,
            "sensing-continues" to 1, "sensing-continues-paused" to 1, "stopped-with-record" to 3,
            "stopped-without-record" to 1, "saved" to 3,
        )
        for (sample in nowStateSamples) {
            show(fontScale = 2f) { sample.draw {} }
            val buttons = composeTestRule.onAllNodes(hasClickAction())
            val count = buttons.fetchSemanticsNodes().size
            assertEquals(expected[sample.name], count, sample.name)
            for (index in 0 until count) {
                val bounds = buttons[index].performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                assertTrue(bounds.size.height >= 48 * PX, "${sample.name} button $index is under 48 dp high")
                assertEquals(bounds.size.height.toFloat(), bounds.boundsInRoot.height, 1f, "${sample.name} $index")
            }
        }
    }

    // Listening strip: status and time share a row, or the time goes below.

    private fun bounds(tag: String) =
        composeTestRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().unclippedBounds()

    @Test
    fun statusAndTimeShareARowWhenBothFit() {
        show(fontScale = 1f) { nowStateSample("not-found-yet").draw {} }
        val status = bounds(NowStateTestTags.STATUS)
        val time = bounds(NowStateTestTags.ELAPSED)
        assertEquals(status.center.y, time.center.y, 1f, "one row")
        // 320 less the page margins and the card's padding: the time ends at the card's inner edge.
        assertEquals((320 - 24 - 16) * PX, time.right, 1f, "the time is at the end")
    }

    @Test
    fun theTimeGoesBelowAWrappedStatusWhenTheyDoNotFit() {
        show(fontScale = 2f) { nowStateSample("listening").draw {} }
        val status = bounds(NowStateTestTags.STATUS)
        val time = bounds(NowStateTestTags.ELAPSED)
        assertTrue(time.top >= status.bottom, "$time is below $status")
        assertEquals(status.left, time.left, "both start at the same edge")
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithTag(NowStateTestTags.STATUS, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        assertTrue(layouts.single().lineCount > 1, "the status wraps")
    }

    // Metrics: a row, or a stack at large text.

    private val metrics = listOf("recent", "total", "elapsed")

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun metricsShareARowAtNormalText() {
        show(fontScale = 1f) { nowStateSample("recording").draw {} }
        val tops = metrics.map { bounds(NowStateTestTags.metric(it)) }
        assertEquals(1, tops.map { it.top }.distinct().size, "$tops")
        assertTrue(tops[0].right <= tops[1].left && tops[1].right <= tops[2].left, "$tops")
    }

    @Test
    fun metricsStackAtLargeText() {
        for (sample in listOf("recording" to metrics, "signal-lost" to metrics.drop(1))) {
            show(fontScale = 2f) { nowStateSample(sample.first).draw {} }
            val stacked = sample.second.map { bounds(NowStateTestTags.metric(it)) }
            for ((above, below) in stacked.zipWithNext()) {
                assertEquals(above.left, below.left, sample.first)
                assertTrue(below.top >= above.bottom, "${sample.first}: $below is below $above")
            }
        }
    }

    /** A row that would have to break a figure becomes a stack, whatever the text size. */
    @Test
    fun metricsStackAtNormalTextWhereARowWouldBreakAFigure() {
        show(fontScale = 1f) { nowStateSample("recording").draw {} }
        val (recent, total) = metrics.map { bounds(NowStateTestTags.metric(it)) }
        assertTrue(total.top >= recent.bottom, "$total is below $recent")
    }

    /** On a wide screen the metrics would fit at 150%, and stack because the text is large. */
    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h640dp-xxhdpi")
    fun metricsStackAtLargeTextEvenWhereTheyWouldFit() {
        show(fontScale = 1.5f) { nowStateSample("recording").draw {} }
        val (recent, total) = metrics.map { bounds(NowStateTestTags.metric(it)) }
        assertTrue(total.top >= recent.bottom, "$total is below $recent")
    }

    // Drawn colors. Nothing here puts a Surface around a view, so no text color comes from outside.

    private fun drawn(): Bitmap = composeTestRule.runOnIdle {
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun Bitmap.pixels(area: Rect): IntArray {
        val (width, height) = area.width.roundToInt() to area.height.roundToInt()
        return IntArray(width * height).also {
            getPixels(it, 0, width, area.left.roundToInt(), area.top.roundToInt(), width, height)
        }
    }

    /** Tall enough to draw every sample whole. Blending ink can only lighten it, so black means a missing color. */
    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h2000dp-xxhdpi")
    fun nothingIsDrawnInBlackInsteadOfInk() {
        val black = nowStateSamples.filter { sample ->
            show(fontScale = 1f) { sample.draw {} }
            val page = drawn()
            page.pixels(Rect(0f, 0f, page.width.toFloat(), page.height.toFloat())).any { it == 0xFF000000.toInt() }
        }
        assertEquals(emptyList(), black.map { it.name })
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun titlesAreInkOnThePageAndTakeTheCardsForegroundInside() {
        val ink = 0xFF0B0B0F.toInt()
        val white = 0xFFFFFFFF.toInt()
        val titles = listOf(
            Triple("recording-record-created", "You can stop or keep sensing.", ink to white),
            Triple("recording-record-created", "Design review", white to ink),
            Triple("saved", "You can close the app.", ink to white),
            Triple("saved", "Design review", ink to 0xFF30D158.toInt()),
        )
        for ((sample, title, colors) in titles) {
            show(fontScale = 1f) { nowStateSample(sample).draw {} }
            val area = texts().single { it.label() == title }.unclippedBounds()
            val counts = drawn().pixels(area).toList().groupingBy { it }.eachCount().entries
                .sortedByDescending { it.value }
            // The ground is the most common color, the text the next.
            val drawn = counts.take(2).map { Integer.toHexString(it.key) }
            assertEquals(listOf(colors.second, colors.first).map(Integer::toHexString), drawn, "$sample: $title")
        }
    }

    @Test
    fun theRecordCreatedRowDrawsItsTextInTheCardsColors() {
        show(fontScale = 1f) { nowStateSample("recording-record-created").draw {} }
        val pixels = drawn().pixels(bounds(NowStateTestTags.RECORD_CREATED))
        assertTrue(pixels.count { it == 0xFFFFFFFF.toInt() } > 200, "RECORD CREATED and its symbol are white")
        assertTrue(pixels.count { it == 0xFF8E8E96.toInt() } > 50, "the second line is on-ink/sub")
        assertTrue(pixels.count { it == 0xFF0B0B0F.toInt() } > pixels.size / 2, "on the ink panel")
    }

    private companion object {
        const val PX = 3f
    }
}
