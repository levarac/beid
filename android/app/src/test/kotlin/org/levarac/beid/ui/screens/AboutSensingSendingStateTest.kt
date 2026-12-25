package org.levarac.beid.ui.screens

import java.io.File
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.levarac.beid.sensing.ReportSending

/**
 * [aboutSensingSendingState] against real [ReportSending]s on a temporary
 * grant file (iOS `SensingCoordinator.reportSendingState`, main ca243bd6):
 * no sender or a build that cannot send is Unavailable, whatever is stored;
 * otherwise the person's choice decides.
 */
class AboutSensingSendingStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun grantFile(stored: Boolean): File =
        File(folder.root, "report-sending-allowed-v1").also { if (stored) it.writeBytes(ByteArray(0)) }

    private fun stateOf(sending: ReportSending?) = aboutSensingSendingState(sending, sending?.choice?.value)

    @Test
    fun noSenderIsUnavailable() {
        assertEquals(AboutSensingSendingState.Unavailable, stateOf(null))
    }

    @Test
    fun aBuildThatCannotSendIsUnavailableEvenWithAStoredGrant() {
        val sending = ReportSending(grantFile(stored = true), enabled = false)

        assertEquals(AboutSensingSendingState.Unavailable, stateOf(sending))
    }

    @Test
    fun aBuildThatCanSendWithTheStoredGrantIsAllowed() {
        val sending = ReportSending(grantFile(stored = true), enabled = true)

        assertEquals(AboutSensingSendingState.Allowed, stateOf(sending))
    }

    @Test
    fun aBuildThatCanSendWithoutAGrantIsNotAllowed() {
        val sending = ReportSending(grantFile(stored = false), enabled = true)

        assertEquals(AboutSensingSendingState.NotAllowed, stateOf(sending))
    }

    // The flag decides before the choice, so even a choice that says allowed
    // cannot make a build that cannot send read "Sending is on.".
    @Test
    fun theBuildFlagIsCheckedBeforeTheChoice() {
        val allowedChoice = ReportSending(grantFile(stored = true), enabled = true).choice.value
        val cannotSend = ReportSending(File(folder.root, "other"), enabled = false)

        assertEquals(AboutSensingSendingState.Unavailable, aboutSensingSendingState(cannotSend, allowedChoice))
    }
}
