package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** beid#951: a held window does not start, and nothing else waits for it. */
class UnsentWindowLedgerHeldWindowsTest {
    @Test
    fun onlyAllowedWindowsStart() {
        val ledger = closed("old", "unknown", "new")

        val started = start(ledger, holdingAllBut("new"))

        assertEquals("new", started.windowId)
        assertNothingStarts(accepted(started), holdingAllBut("new"))
    }

    /** All three have one operator, so without the hold the new window would wait behind the two old ones. */
    @Test
    fun aHeldWaitingReportDelaysNoNewWindowAndSetsNoTime() {
        val everyone = input("old", "older", "new")
        var ledger = waiting(start(closed("old"), everyone), NOW + 30_000L)
        ledger = close(close(ledger, "older"), "new")
        assertNothingStarts(ledger, everyone)
        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(ledger, everyone))

        val held = holdingAllBut("new")
        assertNull(retryNotBeforeEpochMilliseconds(ledger, held))
        val started = start(ledger, held)

        assertEquals("new", started.windowId)
        assertFalse(hasOlderWaitingReport(started.ledger, started.submission.submissionKey, held))
        assertTrue(hasOlderWaitingReport(started.ledger, started.submission.submissionKey, everyone))
        val notPutBack = putBackUnsentWindowSubmission(started.ledger, started.submission.submissionKey, held)
        assertTrue(notPutBack.isSuccess)
        assertFalse(notPutBack.changed)
        ledger = accepted(started)
        assertNothingStarts(ledger, held, NOW + 30_000L)

        // Without the hold, the old order and the counted attempts are still there.
        val retried = start(ledger, everyone, NOW + 30_000L)
        assertEquals("old", retried.windowId)
        assertEquals(2, retried.submission.attempt)
        assertEquals("older", start(accepted(retried), everyone).windowId)
    }

    @Test
    fun releasingAnOlderWindowStartsItWhileANewerReportWaitsToRetry() {
        val newer = start(closed("old", "new"), holdingAllBut("new"))
        val ledger = waiting(newer, NOW + 30_000L)
        val allowed = input("old", "new")

        val released = start(ledger, allowed)
        assertEquals("old", released.windowId)
        assertEquals(1, released.submission.attempt)
        assertFalse(hasOlderWaitingReport(released.ledger, released.submission.submissionKey, allowed, NOW))

        val remaining = accepted(released)
        assertNothingStarts(remaining, allowed, NOW + 29_999L)
        assertEquals("new", start(remaining, allowed, NOW + 30_000L).windowId)
    }

    @Test
    fun aReportInFlightIsHeldByItsWindow() {
        val started = start(closed("old"), input("old"))
        val key = started.submission.submissionKey

        assertTrue(isUnsentWindowSubmissionHeld(started.ledger, key, holdingAllBut("new")))
        assertFalse(isUnsentWindowSubmissionHeld(started.ledger, key, holdingAllBut("old")))
        assertFalse(isUnsentWindowSubmissionHeld(started.ledger, key, input("old")))
        assertFalse(isUnsentWindowSubmissionHeld(started.ledger, "another key", holdingAllBut("new")))
    }

    /** Android sends one window per report. The rule must not depend on that. */
    @Test
    fun oneHeldWindowHoldsTheWholeReport() {
        val operators = input("old", "new")
        val prepared = prepareNextUnsentWindowSubmission(closed("old", "new"), 2, NOW, operators)
        val emitted = confirmUnsentWindowLedgerPersistence(prepared.ledger, prepared.persistenceRevision)
        val started = Started(emitted.ledger, assertNotNull(emitted.submission))
        assertEquals(2, started.submission.windowCount)

        assertTrue(isUnsentWindowSubmissionHeld(started.ledger, started.submission.submissionKey, holdingAllBut("new")))
        assertNothingStarts(waiting(started, NOW), holdingAllBut("new"))
    }

    @Test
    fun heldWindowsExistOnlyWhileOneCouldStillBeSent() {
        val held = holdingAllBut("new")
        val empty = assertNotNull(createUnsentWindowLedger(LEDGER_ID).ledger)
        assertFalse(hasHeldUnsentWindows(empty, held))
        assertFalse(hasHeldUnsentWindows(durable(openUnsentWindow(empty, "old")), held), "an open window")
        assertFalse(hasHeldUnsentWindows(closed("new"), held), "an allowed window")
        assertFalse(hasHeldUnsentWindows(closed("old"), input("old")), "no hold")
        assertTrue(hasHeldUnsentWindows(closed("new", "old"), held), "a closed window without a report")

        val started = start(closed("old"), input("old"))
        assertTrue(hasHeldUnsentWindows(started.ledger, held), "a report in flight")
        assertTrue(hasHeldUnsentWindows(waiting(started, NOW), held), "a waiting report")
        assertFalse(hasHeldUnsentWindows(accepted(started), held), "an accepted report")
        val stopped = durable(markUnsentWindowSubmissionTerminal(started.ledger, started.submission.submissionKey))
        assertFalse(hasHeldUnsentWindows(stopped, held), "a stopped report")
    }

    @Test
    fun anUnusableWindowIdIsNotAllowed() {
        assertFalse(allowUnsentWindow(createUnsentWindowOperatorInput(), ""))
    }

    private class Started(val ledger: UnsentWindowLedger, val submission: UnsentWindowSubmission) {
        val windowId: String? get() = submission.windowIdAt(0)
    }

    private fun input(vararg windowIds: String): UnsentWindowOperatorInput =
        createUnsentWindowOperatorInput().also { input ->
            windowIds.forEach { assertTrue(addUnsentWindowOperator(input, it, "one operator")) }
        }

    private fun holdingAllBut(vararg windowIds: String): UnsentWindowOperatorInput =
        input("old", "older", "new").also { input ->
            holdUnsentWindowsByDefault(input)
            windowIds.forEach { assertTrue(allowUnsentWindow(input, it)) }
        }

    private fun closed(vararg windowIds: String): UnsentWindowLedger =
        windowIds.fold(assertNotNull(createUnsentWindowLedger(LEDGER_ID).ledger), ::close)

    private fun close(ledger: UnsentWindowLedger, windowId: String): UnsentWindowLedger =
        durable(closeUnsentWindow(durable(openUnsentWindow(ledger, windowId)), windowId, windowId))

    private fun start(ledger: UnsentWindowLedger, input: UnsentWindowOperatorInput, now: Long = NOW): Started {
        val prepared = prepareNextUnsentWindowSubmission(ledger, 1, now, input)
        assertTrue(prepared.isSuccess && prepared.changed, "a report must start (${prepared.errorCode})")
        val emitted = confirmUnsentWindowLedgerPersistence(prepared.ledger, prepared.persistenceRevision)
        return Started(emitted.ledger, assertNotNull(emitted.submission))
    }

    private fun assertNothingStarts(ledger: UnsentWindowLedger, input: UnsentWindowOperatorInput, now: Long = NOW) {
        val prepared = prepareNextUnsentWindowSubmission(ledger, 1, now, input)
        assertTrue(prepared.isSuccess, "prepare failed: ${prepared.errorCode}")
        assertFalse(prepared.changed, "nothing may start")
    }

    private fun waiting(started: Started, until: Long): UnsentWindowLedger =
        durable(markUnsentWindowSubmissionRetryable(started.ledger, started.submission.submissionKey, until))

    private fun accepted(started: Started): UnsentWindowLedger =
        durable(recordUnsentWindowSubmissionAcceptance(started.ledger, started.submission.submissionKey, "receipt"))

    private fun durable(transition: UnsentWindowLedgerTransition): UnsentWindowLedger {
        assertTrue(transition.isSuccess, "transition failed: ${transition.errorCode}")
        return confirmUnsentWindowLedgerPersistence(transition.ledger, transition.persistenceRevision).ledger
    }

    private companion object {
        const val LEDGER_ID = "000102030405060708090a0b0c0d0e0f"
        const val NOW = 1_800_000_000_000L
    }
}
