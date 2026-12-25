package org.levarac.beid.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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
 * iOS release/1.1.0 `BluetoothDeniedView` on `BeidStatusLayout` after
 * f6ac88be (DESIGN.md §11 #894). NATIVE graphics so text is measured for
 * real (DECISIONS 2026-11-26).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h470dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BluetoothDeniedScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersTheIosCopyAndOnlyOpenSettings() {
        var opened = 0
        composeTestRule.setContent { BeidAppTheme { BluetoothDeniedScreen(onOpenSettings = { opened++ }) } }

        composeTestRule.onNodeWithText("beid needs Bluetooth").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "beid uses Bluetooth to find nearby events and hear nearby devices. Turn it on for beid in Settings.",
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON)
            .assertTextEquals("Open Settings")
            .performClick()
        assertEquals(1, opened)
        composeTestRule.onAllNodesWithText("I've granted it", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Bluetooth permission required", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun textScrollsAboveThePinnedActionAtTheLargestFontScale() {
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                BeidAppTheme { BluetoothDeniedScreen(onOpenSettings = {}) }
            }
        }
        composeTestRule.waitForIdle()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val body = composeTestRule.onNode(hasScrollAction()).getBoundsInRoot()
        val action = composeTestRule.onNodeWithTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON)
            .assertIsDisplayed()
            .getBoundsInRoot()
        assertTrue(action.bottom <= root.bottom, "the action stays in the window")
        assertTrue(body.bottom <= action.top, "the text scrolls above the action")
    }

    @Test
    fun titleKeepsBluetoothWholeWithinThreeLinesAtTheLargestFontScale() {
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                BeidAppTheme { BluetoothDeniedScreen(onOpenSettings = {}) }
            }
        }
        composeTestRule.waitForIdle()

        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText("beid needs Bluetooth")
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertTrue(layout.lineCount <= 3, "at most three lines, got ${layout.lineCount}")
        assertTrue(!layout.hasVisualOverflow, "the title is not truncated")
        val text = layout.layoutInput.text.text
        val wordStart = text.indexOf("Bluetooth")
        assertEquals(
            layout.getLineForOffset(wordStart),
            layout.getLineForOffset(wordStart + "Bluetooth".length - 1),
            "\"Bluetooth\" is not broken across lines",
        )
    }
}
