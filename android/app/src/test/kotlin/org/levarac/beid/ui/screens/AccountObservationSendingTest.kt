package org.levarac.beid.ui.screens

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Account and a real [ReportSending] on a temporary folder (beid#951). Tags and copy are literals. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountObservationSendingTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val permission: File get() = folder.root.resolve("report-sending-allowed-v2")
    private val agreement: File get() = folder.root.resolve("earlier-observations-allowed-v1")
    private lateinit var sending: ReportSending

    private fun launch(enabled: Boolean = true) = ReportSending(ReportSending.defaultFile(folder.root), enabled)

    @Composable
    private fun Account(reportSending: ReportSending?) {
        BeidAppTheme { AccountRoute(isBluetoothOn = true, reportSending = reportSending) }
    }

    private fun show(allowed: Boolean, holdsEarlier: Boolean = false) {
        if (allowed) permission.createNewFile()
        sending = launch()
        sending.earlierObservationsExist(holdsEarlier)
        compose.setContent { Account(sending) }
    }

    /** Shows the dialog about a withdrawal that the phone could not store. */
    private fun showFailedWithdrawal() {
        makeUndeletable(permission)
        show(allowed = false)
        switch().assertIsOn()
        switch().performScrollTo().performClick()
        assertDialogIsOpen()
    }

    // A folder that is not empty exists, so it counts as the permission, and it cannot be deleted.
    private fun makeUndeletable(file: File) = check(file.mkdir() && file.resolve("entry").createNewFile())

    private fun makeDeletable(file: File) = check(file.resolve("entry").delete())

    private fun switch() = compose.onNodeWithTag("send_observations_switch")
    private fun earlierRow() = compose.onNodeWithTag("send_observations_earlier_row")

    private fun assertDialogIsOpen() {
        compose.onNodeWithText("beid could not save this change").assertExists()
        compose.onNodeWithText("Sending is off now, but it may be on again when you reopen beid.").assertExists()
        compose.onNodeWithText("Close").assertExists()
        compose.onNodeWithText("Try again").assertExists()
    }

    private fun assertDialogIsClosed() = compose.onNodeWithText("beid could not save this change").assertDoesNotExist()

    @Test fun theRowsStandBetweenPrivacyPolicyAndShareSupport() {
        show(allowed = true, holdsEarlier = true)
        val order = listOf(
            "account_about_sensing_button",
            "account_privacy_policy_button",
            "send_observations_switch",
            "send_observations_earlier_row",
            "account_support_share",
            "account_venue_broadcast_button",
        )
        val bounds = order.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        bounds.zipWithNext().forEachIndexed { i, (upper, lower) ->
            assertTrue(upper.bottom < lower.top, "${order[i]} $upper must sit above ${order[i + 1]} $lower")
        }
    }

    @Test fun withoutASenderThereAreNoRows() {
        compose.setContent { Account(null) }
        switch().assertDoesNotExist()
        earlierRow().assertDoesNotExist()
        compose.onNodeWithTag("account_support_share").assertExists()
    }

    @Test fun aBuildThatCannotSendShowsNoRows() {
        permission.createNewFile()
        sending = launch(enabled = false)
        sending.earlierObservationsExist(true)
        compose.setContent { Account(sending) }
        switch().assertDoesNotExist()
        earlierRow().assertDoesNotExist()
        compose.onNodeWithTag("account_support_share").assertExists()
    }

    @Test fun turningOnStoresThePermissionOnlyAfterAllowSending() {
        show(allowed = false)
        switch().assertIsOff()
        switch().performScrollTo().performClick()
        assertFalse(sending.isAllowed)

        compose.onNodeWithText("Allow sending").performClick()

        switch().assertIsOn()
        assertTrue(sending.isAllowed)
        assertTrue(permission.exists())
    }

    @Test fun theNoticeNamesEarlierObservationsOnlyWhenThereAreSome() {
        val sentence = "Observations saved by an earlier version of beid stay on this device"
        show(allowed = false)
        switch().performScrollTo().performClick()
        compose.onAllNodesWithText(sentence, substring = true).assertCountEquals(0)
        compose.runOnIdle { sending.earlierObservationsExist(true) }
        compose.onAllNodesWithText(sentence, substring = true).assertCountEquals(1)
    }

    @Test fun thePrivacyPolicyInTheNoticeOpensThePage() {
        show(allowed = false)
        switch().performScrollTo().performClick()
        compose.onNodeWithTag("send_observations_privacy_policy").performScrollTo().performClick()
        val started = checkNotNull(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://levarac.org/privacy"), started.data)
    }

    @Test fun turningOffEndsThePermissionWithoutADialog() {
        show(allowed = true)
        switch().assertIsOn()
        switch().performScrollTo().performClick()
        switch().assertIsOff()
        assertFalse(sending.isAllowed)
        assertFalse(permission.exists())
        assertDialogIsClosed()
    }

    @Test fun agreeingToEarlierObservationsStoresItAndRemovesTheRow() {
        show(allowed = true, holdsEarlier = true)
        earlierRow().performScrollTo().performClick()
        assertFalse(agreement.exists())

        compose.onNodeWithTag("send_observations_accept").performClick()

        assertTrue(sending.isEarlierAllowed)
        assertTrue(agreement.exists())
        earlierRow().assertDoesNotExist()
        switch().assertIsOn()
    }

    @Test fun theRowsFollowAChangeFromOutside() {
        show(allowed = false)
        compose.runOnIdle { sending.answer(allows = true) }
        switch().assertIsOn()
        earlierRow().assertDoesNotExist()
        compose.runOnIdle { sending.earlierObservationsExist(true) }
        earlierRow().assertExists()
        compose.runOnIdle { sending.withdraw() }
        switch().assertIsOff()
        earlierRow().assertDoesNotExist()
        assertDialogIsClosed()
    }

    @Test fun aWithdrawalThatCannotBeStoredSaysSo() {
        showFailedWithdrawal()
        switch().assertIsOff()
        assertFalse(sending.isAllowed)
        assertTrue(permission.exists())
    }

    @Test fun tryAgainKeepsTheDialogUntilTheChangeIsStored() {
        showFailedWithdrawal()
        compose.onNodeWithText("Try again").performClick()
        assertDialogIsOpen()
        assertTrue(permission.exists())

        makeDeletable(permission)
        compose.onNodeWithText("Try again").performClick()

        assertDialogIsClosed()
        assertFalse(permission.exists())
        switch().assertIsOff()
    }

    @Test fun closeDoesNotTryAgain() {
        showFailedWithdrawal()
        makeDeletable(permission)
        compose.onNodeWithText("Close").performClick()
        assertDialogIsClosed()
        assertTrue(permission.exists())
    }

    @Test fun backClosesTheDialogAndDoesNotTryAgain() {
        showFailedWithdrawal()
        makeDeletable(permission)
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        assertDialogIsClosed()
        assertTrue(permission.exists())
    }

    @Test fun theDialogStaysAfterARotation() {
        val restoration = StateRestorationTester(compose)
        makeUndeletable(permission)
        sending = launch()
        restoration.setContent { Account(sending) }
        switch().performScrollTo().performClick()
        assertDialogIsOpen()

        restoration.emulateSavedInstanceStateRestore()

        assertDialogIsOpen()
        makeDeletable(permission)
        compose.onNodeWithText("Try again").performClick()
        assertDialogIsClosed()
        assertFalse(permission.exists())
    }

    /** Android also restores saved state after it has ended the process. Sending is then on again. */
    @Test fun afterARestartThatTurnedSendingOnAgainTheDialogIsGone() {
        val restoration = StateRestorationTester(compose)
        makeUndeletable(permission)
        sending = launch()
        restoration.setContent { Account(sending) }
        switch().performScrollTo().performClick()
        assertDialogIsOpen()

        sending = launch()
        restoration.emulateSavedInstanceStateRestore()

        switch().assertIsOn()
        assertDialogIsClosed()
        makeDeletable(permission)
        compose.runOnIdle { assertTrue(sending.withdraw()) }
        switch().assertIsOff()
        assertDialogIsClosed()
    }
}
