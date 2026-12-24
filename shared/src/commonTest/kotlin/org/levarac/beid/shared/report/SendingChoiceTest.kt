package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals

class SendingChoiceTest {
    private val undecided = sendingChoiceAtStart(isAllowed = false)

    @Test
    fun aWaitingReportAsksOnlyWithoutPermission() {
        assertEquals(state(allowed = false, asking = false), undecided.state())
        assertEquals(state(allowed = false, asking = true), sendingChoiceWhenReportWaits(undecided).state())
        val allowed = sendingChoiceAtStart(isAllowed = true)
        assertEquals(state(allowed = true, asking = false), sendingChoiceWhenReportWaits(allowed).state())
    }

    @Test
    fun aNoAtTheJoinIsNotAskedAgainBeforeTheSessionEnds() {
        val declined = sendingChoiceAfterJoinAnswer(undecided, allows = false)

        assertEquals(state(allowed = false, asking = false), sendingChoiceWhenReportWaits(declined).state())
        val ended = sendingChoiceAfterSession(declined)
        assertEquals(state(allowed = false, asking = true), sendingChoiceWhenReportWaits(ended).state())
    }

    @Test
    fun aNoToTheQuestionLastsForARunningSessionOnly() {
        val asking = sendingChoiceWhenReportWaits(undecided)

        val during = sendingChoiceAfterAnswer(asking, allows = false, isInSession = true)
        assertEquals(state(allowed = false, asking = false), during.state())
        assertEquals(state(allowed = false, asking = false), sendingChoiceWhenReportWaits(during).state())

        val outside = sendingChoiceAfterAnswer(asking, allows = false, isInSession = false)
        assertEquals(state(allowed = false, asking = false), outside.state())
        assertEquals(state(allowed = false, asking = true), sendingChoiceWhenReportWaits(outside).state())
    }

    @Test
    fun aYesEndsTheQuestionAndStays() {
        val asking = sendingChoiceWhenReportWaits(undecided)

        val allowed = sendingChoiceAfterAnswer(asking, allows = true, isInSession = false)
        assertEquals(state(allowed = true, asking = false), allowed.state())
        assertEquals(state(allowed = true, asking = false), sendingChoiceAfterJoinAnswer(undecided, allows = true).state())
        assertEquals(state(allowed = true, asking = false), sendingChoiceAfterJoinAnswer(allowed, allows = false).state())
    }

    @Test
    fun turningSendingOffAsksAgainOnlyAfterTheSession() {
        val during = sendingChoiceAfterWithdrawal(isInSession = true)
        assertEquals(state(allowed = false, asking = false), during.state())
        assertEquals(state(allowed = false, asking = false), sendingChoiceWhenReportWaits(during).state())
        val ended = sendingChoiceAfterSession(during)
        assertEquals(state(allowed = false, asking = true), sendingChoiceWhenReportWaits(ended).state())

        val outside = sendingChoiceAfterWithdrawal(isInSession = false)
        assertEquals(state(allowed = false, asking = true), sendingChoiceWhenReportWaits(outside).state())
    }

    @Test
    fun theEndOfASessionKeepsThePermissionAndAnOpenQuestion() {
        assertEquals(state(allowed = true, asking = false), sendingChoiceAfterSession(sendingChoiceAtStart(isAllowed = true)).state())
        val asking = sendingChoiceWhenReportWaits(undecided)
        assertEquals(state(allowed = false, asking = true), sendingChoiceAfterSession(asking).state())
    }

    private fun state(allowed: Boolean, asking: Boolean) = allowed to asking

    private fun SendingChoice.state() = isAllowed to isAsking
}
