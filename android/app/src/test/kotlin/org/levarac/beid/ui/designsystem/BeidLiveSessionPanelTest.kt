package org.levarac.beid.ui.designsystem

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Port of iOS `BeidLiveSessionPanel`: the ink card, padded, full width, a container for accessibility. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BeidLiveSessionPanelTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun render(state: NowStateCard? = null, fontScale: Float = 1f, text: String = NAME) =
        composeTestRule.captureNode(PANEL) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme {
                    Box(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        val modifier = Modifier.testTag(PANEL)
                        val style = BeidFont.Library.title19.textStyle
                        if (state == null) {
                            BeidLiveSessionPanel(modifier) {
                                Text(text, style = style)
                                TextButton(onClick = {}) { Text(ACTION) }
                            }
                        } else {
                            BeidLiveSessionPanel(modifier, state) { Text(text, style = style) }
                        }
                    }
                }
            }
        }

    private fun bounds(text: String): Rect = composeTestRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    private fun panel() = composeTestRule.onNodeWithTag(PANEL).fetchSemanticsNode()

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(text).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    fun isInkWithWhiteTextByDefault() {
        val render = render()
        // 8 dp in from the left edge, inside the panel's own padding.
        assertEquals(0xFF0B0B0F.toInt(), render.getPixel(24, render.height / 2))
        assertEquals(0xFFFFFFFF.toInt(), layout(NAME).layoutInput.style.color.toArgb())
    }

    @Test
    fun isAmberWithInkTextWhenTheSignalIsLost() {
        val render = render(NowStateCard.SignalLost)
        assertEquals(0xFFFF9F0A.toInt(), render.getPixel(24, render.height / 2))
        assertEquals(0xFF0B0B0F.toInt(), layout(NAME).layoutInput.style.color.toArgb())
    }

    @Test
    fun fillsTheWidthAndPadsItsContentBySixteenDp() {
        render(NowStateCard.SignalLost)
        val panel = panel().boundsInRoot
        val name = bounds(NAME)
        assertEquals(900f, panel.width, "300 dp at 3 px per dp")
        assertEquals(48f, name.left - panel.left, "start")
        assertEquals(48f, name.top - panel.top, "top")
        assertEquals(48f, panel.bottom - name.bottom, "bottom")
    }

    /** The default (merged) tree is what TalkBack reads. */
    @Test
    fun isAContainerWhoseChildrenStaySeparatelyReadable() {
        render()
        val panel = panel()
        assertEquals(true, panel.config.getOrNull(SemanticsProperties.IsTraversalGroup), "its children read together")
        assertFalse(panel.config.isMergingSemanticsOfDescendants, "its children are not merged")
        assertEquals(null, panel.config.getOrNull(SemanticsProperties.Text), "it has no text of its own")
        assertEquals(2, panel.children.size, "the name and the button are two elements")
        composeTestRule.onNodeWithText(ACTION).assertHasClickAction()
    }

    @Test
    fun atTwiceTheTextSizeLongContentWrapsAndGrowsThePanel() {
        render(NowStateCard.Sensing, fontScale = 1f, text = LONG)
        val normal = panel().boundsInRoot.height
        render(NowStateCard.Sensing, fontScale = 2f, text = LONG)
        val large = panel().boundsInRoot
        val text = bounds(LONG)

        assertTrue(large.height > normal * 1.8f, "grew from $normal to ${large.height}")
        assertTrue(layout(LONG).lineCount > 2, "wraps")
        assertFalse(layout(LONG).hasVisualOverflow, "cuts nothing off")
        assertEquals(layout(LONG).size.height.toFloat(), text.height, "shows the text's full height")
        assertEquals(text.height + 96, large.height, "16 dp above and below the whole text")
    }

    private companion object {
        const val PANEL = "panel"
        const val NAME = "Design review"
        const val ACTION = "Open details"
        const val LONG = "The Thirty-Second International Conference on Encounter Records and Nearby Devices"
    }
}
