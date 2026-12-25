package org.levarac.beid.ui.designsystem

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a Now state card puts on screen. Colors and lengths are literals from
 * the decision (DESIGN.md "Now guidance exception", iOS
 * `NowStateCardStyle.swift`), sampled from a native render at 3 px per dp, so
 * every sampled dp is a whole number of pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateCardTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val filled = mapOf(
        NowStateCard.Sensing to INK,
        NowStateCard.SignalLost to 0xFFFF9F0A.toInt(),
        NowStateCard.NotFoundYet to 0xFFFF9F0A.toInt(),
        NowStateCard.Sealed to 0xFF30D158.toInt(),
    )

    @Test
    fun filledCardsPaintTheirFillToTheEdgeWithNoOutline() {
        for ((state, fill) in filled) {
            val page = renderEmptyCard(state)
            for ((x, y) in listOf(100 to 50, 0 to 50, 199 to 50, 100 to 0, 100 to 99)) {
                assertColor(fill, page.atCardDp(x, y), "$state at ($x, $y) dp")
            }
        }
    }

    /** Radius 20: a 45° corner point of a 20 dp arc is 5.86 dp in from each side. */
    @Test
    fun filledCardsHaveTwentyDpCorners() {
        for ((state, fill) in filled) {
            val page = renderEmptyCard(state)
            assertColor(PAGE, page.atCardDp(5, 5), "$state outside the corner arc")
            assertColor(fill, page.atCardDp(7, 7), "$state inside the corner arc")
        }
    }

    @Test
    fun foundOrJoiningHasATwoDpInkOutlineInsideItsBoundsAndNoFill() {
        val page = renderEmptyCard(NowStateCard.FoundOrJoining)
        assertColor(PAGE, page.atCardDp(100, 50), "no fill")
        // Distance in from each edge, at the middle of that edge.
        val edges = mapOf<String, (Int) -> Int>(
            "left" to { d -> page.atCardPx(d, 150) },
            "right" to { d -> page.atCardPx(599 - d, 150) },
            "top" to { d -> page.atCardPx(300, d) },
            "bottom" to { d -> page.atCardPx(300, 299 - d) },
        )
        for ((edge, pixel) in edges) {
            assertColor(PAGE, pixel(-1), "$edge: nothing outside the bounds")
            for (d in 0 until 6) assertColor(INK, pixel(d), "$edge outline, $d px in")
            assertColor(PAGE, pixel(6), "$edge: the outline is 2 dp wide")
        }
    }

    @Test
    fun listeningHasATwoDpGrayOutlineDashedFiveOnFourOffAndNoFill() {
        val page = renderEmptyCard(NowStateCard.Listening)
        assertColor(PAGE, page.atCardDp(100, 50), "no fill")

        // The straight part of the top edge, along the outline's center line.
        val line = (20 * PX until 180 * PX).map { x -> page.atCardPx(x, 3) }
        assertTrue(LINE_DASHED in line, "the dashes are line-dashed")
        assertTrue(PAGE in line, "the gaps show the page")
        // Dash and gap lengths, split at half coverage; the end runs may be cut short.
        val runs = mutableListOf<Pair<Boolean, Int>>()
        for (pixel in line) {
            val on = (pixel and 0xFF) < (0xCF + 0xFF) / 2
            if (runs.lastOrNull()?.first == on) runs[runs.lastIndex] = on to runs.last().second + 1 else runs += on to 1
        }
        val whole = runs.drop(1).dropLast(1)
        assertTrue(whole.size > 20, "a repeating pattern, not ${whole.size} runs")
        for ((on, length) in whole) {
            val expected = if (on) 5 * PX else 4 * PX
            assertTrue(abs(length - expected) <= 1, "${if (on) "dash" else "gap"} is $length px, not $expected")
        }

        // Two dp wide and inside the bounds, sampled in the middle of a whole dash.
        val dashStart = runs.first().second + (if (runs[1].first) 0 else runs[1].second)
        val x = 20 * PX + dashStart + 7
        assertColor(PAGE, page.atCardPx(x, -1), "nothing outside the bounds")
        for (d in 0 until 6) assertColor(LINE_DASHED, page.atCardPx(x, d), "dash, $d px in")
        assertColor(PAGE, page.atCardPx(x, 6), "the outline is 2 dp wide")
    }

    /**
     * Text that names no color takes the card's, whatever color surrounds the
     * card: both what Compose laid out and the pixels it drew.
     */
    @Test
    fun textWithoutAColorTakesTheCardsForeground() {
        for (state in NowStateCard.entries) {
            val foreground = if (state == NowStateCard.Sensing) PAGE else INK
            val page = renderOnPage {
                CompositionLocalProvider(LocalContentColor provides Color.Magenta) {
                    NowStateCardSurface(state, Modifier.testTag(CARD)) {
                        Text("HHH", Modifier.padding(16.dp), style = BeidFont.Library.display46.textStyle)
                    }
                }
            }
            assertEquals(foreground, layout("HHH").layoutInput.style.color.toArgb(), "$state laid out")

            val text = composeTestRule.onNodeWithText("HHH").fetchSemanticsNode().boundsInRoot
            val drawn = (text.top.toInt() until text.bottom.toInt()).sumOf { y ->
                (text.left.toInt() until text.right.toInt()).count { x -> page.getPixel(x, y) == foreground }
            }
            // On an unfilled or filled card alike, only the glyphs have this color.
            assertTrue(drawn > 500, "$state drew $drawn foreground pixels")
        }
    }

    @Test
    fun atTwiceTheTextSizeLongContentWrapsAndGrowsTheCard() {
        for (state in NowStateCard.entries) {
            val (normal, _) = longContent(state, fontScale = 1f)
            val (large, text) = longContent(state, fontScale = 2f)

            assertTrue(large.height > normal.height * 1.8f, "$state grew from ${normal.height} to ${large.height}")
            assertTrue(layout(LONG).lineCount > 2, "$state wraps")
            assertFalse(layout(LONG).hasVisualOverflow, "$state cuts nothing off")
            assertEquals(layout(LONG).size.height.toFloat(), text.height, "$state shows the text's full height")
            // The caller's 16 dp padding still surrounds the whole text.
            assertEquals(Rect(large.left + 48, large.top + 48, large.right - 48, large.bottom - 48), text, "$state")
        }
    }

    private fun longContent(state: NowStateCard, fontScale: Float): Pair<Rect, Rect> {
        renderOnPage(fontScale) {
            Box(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                NowStateCardSurface(state, Modifier.width(300.dp).testTag(CARD)) {
                    Text(LONG, Modifier.padding(16.dp), style = BeidFont.Library.title19.textStyle)
                }
            }
        }
        return composeTestRule.onNodeWithTag(CARD).fetchSemanticsNode().boundsInRoot to
            composeTestRule.onNodeWithText(LONG).fetchSemanticsNode().boundsInRoot
    }

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(text).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    /** A 200 × 100 dp card with no content of its own. */
    private fun renderEmptyCard(state: NowStateCard): Bitmap = renderOnPage {
        NowStateCardSurface(state, Modifier.testTag(CARD)) { Box(Modifier.size(200.dp, 100.dp)) }
    }

    /** The card on the page color with [MARGIN] dp around it, so what is drawn outside its bounds shows. */
    private fun renderOnPage(fontScale: Float = 1f, content: @Composable () -> Unit): Bitmap =
        composeTestRule.captureNode(PAGE_TAG) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme {
                    Box(Modifier.testTag(PAGE_TAG).background(BeidTheme.colors.surfaceCanvas).padding(MARGIN.dp)) {
                        content()
                    }
                }
            }
        }

    private fun Bitmap.atCardPx(x: Int, y: Int): Int = getPixel(MARGIN * PX + x, MARGIN * PX + y)

    /** The middle pixel of the given dp square. */
    private fun Bitmap.atCardDp(x: Int, y: Int): Int = atCardPx(x * PX + 1, y * PX + 1)

    private fun assertColor(expected: Int, actual: Int, message: String) =
        assertEquals("#%08X".format(expected), "#%08X".format(actual), message)

    private companion object {
        const val PAGE_TAG = "page"
        const val CARD = "card"
        const val MARGIN = 8
        const val PX = 3
        const val LONG = "Move closer to the venue, then open sensing details to try again when the signal returns."
        val INK = 0xFF0B0B0F.toInt()
        val PAGE = 0xFFFFFFFF.toInt()
        val LINE_DASHED = 0xFFC9C9CF.toInt()
    }
}
