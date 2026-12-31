package org.levarac.beid.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendObservationsRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var allowed by mutableStateOf(false)

    /** [allowed] changes only when a test changes it, as when the caller could not store the answer. */
    private fun show(allowed: Boolean, holdsEarlierObservations: Boolean = false) {
        this.allowed = allowed
        compose.setContent {
            BeidAppTheme {
                SendObservationsRow(
                    allowed = this.allowed,
                    onAllow = { calls += "allow" },
                    onWithdraw = { calls += "withdraw" },
                    onOpenPrivacyPolicy = { calls += "privacy policy" },
                    holdsEarlierObservations = holdsEarlierObservations,
                )
            }
        }
    }

    private fun switch() = compose.onNodeWithText("Send observations")

    private fun pressBackInTheNotice() {
        compose.waitForIdle()
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun assertNoticeIsClosed() = compose.onNodeWithText("Send observations?").assertDoesNotExist()

    @Test fun theWholeRowIsOneSwitchOfAtLeast48dp() {
        show(allowed = true)
        switch().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsOn()
        val row = switch().getUnclippedBoundsInRoot()
        assertTrue(row.bottom - row.top >= 47.5.dp, "$row")
        assertEquals(360.dp, row.right - row.left)
    }

    @Test fun theSwitchFollowsThePermission() {
        show(allowed = false)
        switch().assertIsOff()
        compose.runOnIdle { allowed = true }
        switch().assertIsOn()
    }

    @Test fun turningOffWithdrawsAtOnceWithoutTheNotice() {
        show(allowed = true)
        switch().performClick()
        assertEquals(listOf("withdraw"), calls)
        assertNoticeIsClosed()
    }

    @Test fun turningOnOnlyOpensTheNotice() {
        show(allowed = false)
        switch().performClick()
        compose.onNodeWithText("Send observations?").assertExists()
        compose.onNodeWithText("You can join either way.").assertDoesNotExist()
        switch().assertIsOff()
        assertTrue(calls.isEmpty())
    }

    @Test fun theNoticeNamesEarlierObservations() {
        show(allowed = false, holdsEarlierObservations = true)
        switch().performClick()
        compose.onNodeWithText("Observations saved by an earlier version of beid stay on this device", substring = true)
            .assertExists()
    }

    @Test fun allowSendingAllowsOnceAndClosesTheNotice() {
        show(allowed = false)
        switch().performClick()
        compose.onNodeWithText("Allow sending").performClick()
        assertEquals(listOf("allow"), calls)
        assertNoticeIsClosed()
        switch().assertIsOff()
    }

    @Test fun notNowReportsNothingAndTheNoticeCanOpenAgain() {
        show(allowed = false)
        switch().performClick()
        compose.onNodeWithText("Not now").performClick()
        assertNoticeIsClosed()
        switch().assertIsOff()
        assertTrue(calls.isEmpty())
        switch().performClick()
        compose.onNodeWithText("Allow sending").performClick()
        assertEquals(listOf("allow"), calls)
    }

    @Test fun backInTheNoticeReportsNothing() {
        show(allowed = false)
        switch().performClick()
        pressBackInTheNotice()
        assertNoticeIsClosed()
        assertTrue(calls.isEmpty())
    }

    @Test fun backOnTheDetailsReturnsToTheNotice() {
        show(allowed = false)
        switch().performClick()
        compose.onNodeWithContentDescription("Learn more").performClick()
        compose.onNodeWithText("Sending observations").assertExists()
        pressBackInTheNotice()
        compose.onNodeWithText("Send observations?").assertExists()
        assertTrue(calls.isEmpty())
    }

    @Test fun thePrivacyPolicyLeavesTheNoticeOpen() {
        show(allowed = false)
        switch().performClick()
        compose.onNodeWithContentDescription("Privacy Policy").performClick()
        assertEquals(listOf("privacy policy"), calls)
        compose.onNodeWithText("Send observations?").assertExists()
    }
}
