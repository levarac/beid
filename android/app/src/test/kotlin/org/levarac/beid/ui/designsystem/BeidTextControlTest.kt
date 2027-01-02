package org.levarac.beid.ui.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric-backed Compose test (android/README.md "Testing"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BeidTextControlTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun isAButtonAnnouncedInSourceCaseWithAMinimumTouchTarget() {
        var tapped = false
        composeTestRule.setContent {
            BeidAppTheme {
                BeidTextControl(text = "Done", onClick = { tapped = true }, modifier = Modifier.testTag("control"))
            }
        }

        composeTestRule.onNodeWithTag("control")
            .assertContentDescriptionEquals("Done")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertTrue(tapped)
    }

    @Test
    fun glyphVariantAnnouncesOnlyTheGlyphLabel() {
        var taps = 0
        composeTestRule.setContent {
            BeidAppTheme {
                BeidTextControl(
                    text = "How it works",
                    glyph = BeidTextControlGlyph.trailing("→", announcing = "Open instructions"),
                    onClick = { taps++ },
                    modifier = Modifier.testTag("control"),
                )
            }
        }

        composeTestRule.onNodeWithTag("control")
            .assertContentDescriptionEquals("Open instructions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, taps)
        // iOS collapses the label to one element (DESIGN.md §12): in the merged
        // tree accessibility services read, neither the bare glyph nor the
        // uppercased rendering is exposed.
        composeTestRule.onAllNodesWithText("→", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("HOW IT WORKS", substring = true).assertCountEquals(0)
    }

    @Test
    fun glyphFactoriesKeepPlacementCharacterAndLabel() {
        val leading = BeidTextControlGlyph.leading("←", announcing = "Back to Events")
        val trailing = BeidTextControlGlyph.trailing("→", announcing = "Open event")

        assertEquals(BeidTextControlGlyph.Placement.Leading, leading.placement)
        assertEquals("←", leading.character)
        assertEquals("Back to Events", leading.accessibilityLabel)
        assertEquals(BeidTextControlGlyph.Placement.Trailing, trailing.placement)
        assertEquals("→", trailing.character)
        assertEquals("Open event", trailing.accessibilityLabel)
    }
}
