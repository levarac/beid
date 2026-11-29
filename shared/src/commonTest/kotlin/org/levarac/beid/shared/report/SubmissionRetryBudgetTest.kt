package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ported from the decision parts of the iOS ReportSubmissionRetryTests and
 * the runtime's result handling (beid#999). Timer arming, cancellation tokens
 * and callback delivery stay native and stay tested there.
 */
class SubmissionRetryBudgetTest {
    @Test
    fun independentOriginsKeepTheirOwnBackoffAndSuccessOnlyResetsItsOwn() {
        val budget = SubmissionRetryBudget()
        assertTrue(budget.beginAttempt("A", 0.0, false))
        assertEquals(2.0, budget.recordRetryableFailure("A", 0.0, 1.0))
        assertTrue(budget.beginAttempt("B", 0.0, false))
        assertEquals(2.0, budget.recordRetryableFailure("B", 0.0, 1.0))
        assertEquals(2.0, budget.earliestDeadlineSeconds())
        assertFalse(budget.beginAttempt("A", 0.0, false))
        budget.finish("B")
        assertFalse(budget.beginAttempt("A", 0.0, false), "B success must preserve A's deadline")
        assertEquals(2.0, budget.earliestDeadlineSeconds())
        assertTrue(budget.beginAttempt("A", 2.0, false))
        assertEquals(6.0, budget.recordRetryableFailure("A", 2.0, 1.0), "A retains its growing backoff")
        budget.finish("A")
        assertTrue(budget.beginAttempt("A", 2.0, false))
        assertEquals(4.0, budget.recordRetryableFailure("A", 2.0, 1.0), "A success resets A to the first two-second wait")
    }

    @Test
    fun backoffGrowsToFiveMinutesAndEqualJitterNeverDropsBelowHalfTheDelay() {
        for (fraction in listOf(0.0, 1.0)) {
            val budget = SubmissionRetryBudget()
            var now = 0.0
            for (base in listOf(2.0, 4.0, 8.0, 16.0, 32.0, 64.0, 128.0, 256.0, 300.0, 300.0)) {
                assertTrue(budget.beginAttempt("default", now, false))
                val delay = base * (0.5 + fraction * 0.5)
                assertEquals(now + delay, budget.recordRetryableFailure("default", now, fraction))
                now += delay
            }
        }
    }

    @Test
    fun theExponentSaturatesButAttemptsAreNeverLimited() {
        val budget = SubmissionRetryBudget()
        var now = 0.0
        repeat(20) {
            assertTrue(budget.beginAttempt("default", now, false), "a durable record must remain retryable")
            val deadline = budget.recordRetryableFailure("default", now, 1.0)!!
            assertFalse(budget.canBeginAttempt("default", deadline - 0.5, false), "app events respect the deadline")
            now = deadline
        }
        assertEquals(SubmissionRetryBudget.MAXIMUM_BACKOFF_ATTEMPT, budget.attemptCount("default"))
        assertEquals(300.0, retryDelaySeconds(budget.attemptCount("default"), 1.0))
    }

    @Test
    fun anEarlyProbeIgnoresTheDeadlineAndStillCountsTheAttempt() {
        val budget = SubmissionRetryBudget()
        assertTrue(budget.beginAttempt("default", 0.0, false))
        budget.recordRetryableFailure("default", 0.0, 1.0)
        assertFalse(budget.canBeginAttempt("default", 0.0, false))
        assertTrue(budget.beginAttempt("default", 0.0, true))
        assertNull(budget.earliestDeadlineSeconds(), "starting an attempt clears the origin's deadline")
        assertEquals(4.0, budget.recordRetryableFailure("default", 0.0, 1.0))
        budget.finish("default")
        assertTrue(budget.beginAttempt("default", 0.0, false))
        assertEquals(2.0, budget.recordRetryableFailure("default", 0.0, 1.0))
    }

    @Test
    fun aRetryForAnOriginWithNoAttemptChangesNothing() {
        val budget = SubmissionRetryBudget()
        assertNull(budget.recordRetryableFailure("A", 0.0, 1.0))
        assertNull(budget.earliestDeadlineSeconds())
        assertEquals(0, budget.attemptCount("A"))
    }

    @Test
    fun stopRefusesEverythingAfterwards() {
        val budget = SubmissionRetryBudget()
        assertTrue(budget.beginAttempt("default", 0.0, false))
        budget.recordRetryableFailure("default", 0.0, 1.0)
        budget.stop()
        assertTrue(budget.isStopped)
        assertNull(budget.recordRetryableFailure("default", 0.0, 1.0))
        assertNull(budget.earliestDeadlineSeconds())
        assertFalse(budget.canBeginAttempt("default", 1_000.0, true))
        assertFalse(budget.beginAttempt("default", 1_000.0, true))
    }

    @Test
    fun aVerifiedReceiptIsPersistedWhicheverCallProducedIt() {
        for (phase in SubmissionAttemptPhase.entries) {
            assertEquals(
                SubmissionResultDecision.PERSIST_RECEIPT,
                decideSubmissionResult(phase, isSuccess = true, hasReceipt = true, statusCode = 200, isRetryable = false, errorCode = null),
            )
        }
    }

    @Test
    fun onlyALookupsExplicitMissingReceiptPermitsAPost() {
        assertEquals(
            SubmissionResultDecision.POST_AFTER_MISSING_RECEIPT,
            decideSubmissionResult(SubmissionAttemptPhase.RECEIPT_LOOKUP, false, false, 404, false, "receipt_not_found"),
        )
        assertEquals(
            SubmissionResultDecision.STOP_TERMINAL,
            decideSubmissionResult(SubmissionAttemptPhase.POST, false, false, 404, false, "receipt_not_found"),
        )
        assertEquals(
            SubmissionResultDecision.RETRY_LATER,
            decideSubmissionResult(SubmissionAttemptPhase.RECEIPT_LOOKUP, false, false, 503, true, "server_error"),
        )
    }

    @Test
    fun aSuccessWithoutAVerifiedReceiptIsNotAcceptance() {
        assertEquals(
            SubmissionResultDecision.STOP_TERMINAL,
            decideSubmissionResult(SubmissionAttemptPhase.POST, true, false, 200, false, "invalid_receipt"),
        )
    }

    @Test
    fun aNoResponseTransportFailureIsRetriedEvenWhenNotMarkedRetryable() {
        assertEquals(
            SubmissionResultDecision.RETRY_LATER,
            decideSubmissionResult(SubmissionAttemptPhase.POST, false, false, 0, false, "http_error"),
        )
        assertEquals(
            SubmissionResultDecision.STOP_TERMINAL,
            decideSubmissionResult(SubmissionAttemptPhase.POST, false, false, 500, false, "http_error"),
        )
        assertEquals(
            SubmissionResultDecision.STOP_TERMINAL,
            decideSubmissionResult(SubmissionAttemptPhase.POST, false, false, 0, false, "timeout"),
        )
    }

    @Test
    fun aTerminalFailureWithoutACodeRecordsSubmissionFailed() {
        assertEquals("submission_failed", terminalSubmissionErrorCode(null))
        assertEquals("rejected", terminalSubmissionErrorCode("rejected"))
    }
}
