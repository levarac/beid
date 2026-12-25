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
import org.levarac.beid.ui.designsystem.BluetoothOnboardingTestTags
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** iOS release/1.1.0 `BluetoothPermissionView` (#864). Copy is literal so a strings.xml change turns this red. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BluetoothPermissionScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersTheIosCopyInOrderAndContinueRunsTheRequest() {
        var continueTapped = 0
        composeTestRule.setContent {
            BeidAppTheme { BluetoothPermissionScreen(onContinue = { continueTapped++ }) }
        }

        val title = composeTestRule.onNodeWithText("Allow Bluetooth access")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .getBoundsInRoot()
        val message = composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.MESSAGE)
            .assertTextEquals(
                "beid needs Bluetooth to find your event and exchange signals with nearby devices. " +
                    "These observations help create your Record.",
            )
            .getBoundsInRoot()
        val note = composeTestRule.onNodeWithText("Your device may ask for permission.").getBoundsInRoot()
        val illustration = composeTestRule.onNodeWithTag(BluetoothOnboardingTestTags.ILLUSTRATION).getBoundsInRoot()
        assertTrue(illustration.bottom <= title.top, "illustration above the title")
        assertTrue(title.bottom <= message.top, "title above the text")
        assertTrue(message.bottom <= note.top, "text above the note")

        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON)
            .assertTextEquals("Continue")
            .performClick()
        assertEquals(1, continueTapped)
    }

    @Test
    fun noExplainerRowsOrOldSetupCopyRemain() {
        composeTestRule.setContent { BeidAppTheme { BluetoothPermissionScreen(onContinue = {}) } }

        listOf("Choose your event", "Private by design", "Keep beid open", "SETUP · 1 / 1", "Allow Bluetooth").forEach {
            composeTestRule.onNodeWithText(it, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun illustrationIsDecorativeAndContentIsCentredInTheReadableColumn() {
        composeTestRule.setContent { BeidAppTheme { BluetoothPermissionScreen(onContinue = {}) } }

        // Hidden from accessibility services, as iOS's `.accessibilityHidden(true)`.
        composeTestRule.onNodeWithTag(BluetoothOnboardingTestTags.STATE_MARK).assertDoesNotExist()
        val content = composeTestRule.onNodeWithTag(BluetoothOnboardingTestTags.CONTENT).getBoundsInRoot()
        // 411dp wide: the 440dp cap does not bind, so the column is the width
        // less the page margins and centred.
        assertEquals(411f - 48f, (content.right - content.left).value, 0.5f)
        assertEquals(24f, content.left.value, 0.5f)
    }
}
