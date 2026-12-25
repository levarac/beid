package org.levarac.beid.ui.screens

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iOS release/1.1.0 `BluetoothOffView` (#864), plus Android's Open Settings
 * and note (PM decision C2, DESIGN.md §10). Copy is literal.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BluetoothOffScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersTheIosTitleAndTextWithTheAndroidNote() {
        composeTestRule.setContent { BeidAppTheme { BluetoothOffScreen(onCheckAgain = {}, onOpenSettings = {}) } }

        val title = composeTestRule.onNodeWithText("Bluetooth is off")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .getBoundsInRoot()
        val message = composeTestRule.onNodeWithText(
            "beid can’t find nearby events or record observations while Bluetooth is off.",
        ).assertIsDisplayed().getBoundsInRoot()
        val note = composeTestRule.onNodeWithText("Turn on Bluetooth, then return to beid.")
            .assertIsDisplayed()
            .getBoundsInRoot()
        assertTrue(title.bottom <= message.top && message.bottom <= note.top, "title, text, note in order")
        listOf("BLUETOOTH · OFF", "Tap Bluetooth", "Switch it on", "I’ve turned it on").forEach {
            composeTestRule.onNodeWithText(it, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun checkAgainIsThePrimaryActionAboveAndroidsOpenSettings() {
        var checks = 0
        var settings = 0
        composeTestRule.setContent {
            BeidAppTheme { BluetoothOffScreen(onCheckAgain = { checks++ }, onOpenSettings = { settings++ }) }
        }

        val checkAgain = composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON)
            .assertTextEquals("Check again")
        val openSettings = composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.OPEN_SETTINGS_BUTTON)
            .assertTextEquals("Open Settings")
        assertTrue(checkAgain.getBoundsInRoot().bottom <= openSettings.getBoundsInRoot().top)

        checkAgain.performClick()
        assertEquals(1 to 0, checks to settings)
        openSettings.performClick()
        assertEquals(1 to 1, checks to settings)
    }
}
