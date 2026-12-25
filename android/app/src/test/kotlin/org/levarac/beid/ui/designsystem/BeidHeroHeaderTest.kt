package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric-backed Compose test — see android/README.md "Testing" for why
 * this runs as a JVM `:app:testDebugUnitTest` test instead of an
 * instrumented `androidTest`. NATIVE graphics so the title-scaling tests
 * (iOS f6ac88be: `.lineLimit(3)`, `.minimumScaleFactor(0.5)`) measure text
 * for real (DECISIONS 2026-11-26).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BeidHeroHeaderTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersTitleAndSubtitle() {
        composeTestRule.setContent {
            BeidAppTheme {
                BeidHeroHeader(
                    icon = testIcon,
                    title = "Welcome",
                    subtitle = "Sense nearby peers to collect proofs.",
                    tint = Color.Red,
                )
            }
        }

        composeTestRule.onNodeWithText("Welcome").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sense nearby peers to collect proofs.").assertIsDisplayed()
    }

    @Test
    fun rendersWithoutASubtitle() {
        composeTestRule.setContent {
            BeidAppTheme {
                BeidHeroHeader(
                    icon = testIcon,
                    title = "Welcome",
                    tint = Color.Red,
                )
            }
        }

        composeTestRule.onNodeWithText("Welcome").assertIsDisplayed()
    }

    private fun titleLayout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(text)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun aWordTooWideForTheColumnScalesDownInsteadOfBreaking() {
        lateinit var base: TextStyle
        composeTestRule.setContent {
            BeidAppTheme {
                base = MaterialTheme.typography.headlineLarge
                Box(Modifier.width(150.dp)) {
                    BeidHeroHeader(title = "Bluetooth", tint = Color.Black)
                }
            }
        }
        composeTestRule.waitForIdle()

        val layout = titleLayout("Bluetooth")
        assertEquals(1, layout.lineCount, "\"Bluetooth\" stays on one line")
        assertTrue(!layout.hasVisualOverflow)
        assertTrue(layout.layoutInput.style.fontSize.value < base.fontSize.value, "the title scaled below its base size")
    }

    @Test
    fun aTitleThatFitsKeepsItsSize() {
        lateinit var base: TextStyle
        composeTestRule.setContent {
            BeidAppTheme {
                base = MaterialTheme.typography.headlineLarge
                BeidHeroHeader(title = "Short", tint = Color.Black)
            }
        }
        composeTestRule.waitForIdle()

        assertEquals(base.fontSize, titleLayout("Short").layoutInput.style.fontSize)
    }

    @Test
    fun scalingStopsAtHalfSize() {
        lateinit var base: TextStyle
        composeTestRule.setContent {
            BeidAppTheme {
                base = MaterialTheme.typography.headlineLarge
                Box(Modifier.width(20.dp)) {
                    BeidHeroHeader(title = "Bluetooth", tint = Color.Black)
                }
            }
        }
        composeTestRule.waitForIdle()

        assertEquals(base.fontSize.value * HERO_TITLE_MIN_SCALE, titleLayout("Bluetooth").layoutInput.style.fontSize.value, 0.01f)
    }

    @Test
    fun noGlyphIsDrawnWithoutAnIconOrSlot() {
        composeTestRule.setContent {
            BeidAppTheme { BeidHeroHeader(title = "Title", tint = Color.Black) }
        }

        val bounds = composeTestRule.onNodeWithText("Title").fetchSemanticsNode().boundsInRoot
        // The title is the header's first child: no 72dp roundel above it.
        assertTrue(bounds.top < 1f, "title top ${bounds.top}")
    }
}
