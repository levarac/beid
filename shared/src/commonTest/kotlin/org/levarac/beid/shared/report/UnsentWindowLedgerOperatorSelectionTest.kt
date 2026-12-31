package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** beid#1118: a report that waits for its retry holds back only the windows of its own operator. */
class UnsentWindowLedgerOperatorSelectionTest {
    @Test
    fun aWaitingReportHoldsBackOnlyTheWindowsOfItsOperator() {
        val operators = operators("a1" to "A", "a2" to "A", "b1" to "B")
        var ledger = closed("a1", "a2", "b1")

        val first = start(ledger, operators)
        assertEquals("a1", first.windowId)
        ledger = waiting(first, NOW + 30_000L)

        val other = start(ledger, operators)
        assertEquals("b1", other.windowId, "the other operator's window must not wait, and a2 must")
        assertNothingStarts(other.ledger, operators, Long.MAX_VALUE - 1, "only one report may be in flight")
        assertNull(retryNotBeforeEpochMilliseconds(other.ledger, operators), "nothing can start before the result")
        ledger = accepted(other)

        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(ledger, operators))
        assertNothingStarts(ledger, operators, NOW + 29_999L, "a1 is not due and a2 waits behind it")
        val retried = start(ledger, operators, NOW + 30_000L)
        assertEquals("a1", retried.windowId)
        assertEquals(2, retried.submission.attempt)
        assertEquals(first.submission.submissionKey, retried.submission.submissionKey)

        assertEquals("a2", start(accepted(retried), operators).windowId)
    }

    @Test
    fun repeatedFailuresYieldAtTheOperatorDeadlineAndKeepTheOriginalReport() {
        val operators = operators("a" to "A", "b" to "A")
        var ledger = closed("a", "b")
        val first = start(ledger, operators)
        ledger = waiting(first, NOW + 1)
        ledger = waiting(start(ledger, operators, NOW + 1), NOW + 2)
        ledger = waiting(start(ledger, operators, NOW + 2), NOW + 3)
        assertNothingStarts(ledger, operators, NOW + 2, "the operator is still waiting")
        val next = start(ledger, operators, NOW + 3)
        assertEquals("b", next.windowId)
        assertEquals(1, next.submission.attempt)
        val retry = start(accepted(next), operators, NOW + 3)
        assertEquals(first.submission.submissionKey, retry.submission.submissionKey)
        assertEquals(4, retry.submission.attempt)
    }

    @Test
    fun aWaitSavedWithAClockFarAheadDoesNotStopSending() {
        val operators = operators("a" to "A")
        val aYear = 365L * 24 * 3_600_000
        val first = start(closed("a"), operators)
        val ledger = waiting(first, NOW + aYear + 1)
        val retry = start(ledger, operators, NOW)
        assertEquals(first.submission.submissionKey, retry.submission.submissionKey)
    }

    @Test
    fun aStoppedReportReleasesTheNextWindowOfItsOperator() {
        val operators = operators("a1" to "A", "a2" to "A")
        val retried = start(waiting(start(closed("a1", "a2"), operators), NOW + 1L), operators, NOW + 1L)

        val stopped = markUnsentWindowSubmissionTerminal(retried.ledger, retried.submission.submissionKey)

        assertEquals("a2", start(durable(stopped), operators).windowId)
    }

    @Test
    fun newWindowsGoFirstAndThenDueReportsByTimeAndAge() {
        val operators = operators("a" to "A", "b" to "B", "c" to "C", "d" to "D")
        var ledger = closed("a", "b", "c")
        ledger = waiting(start(ledger, operators), NOW + 40_000L)
        ledger = waiting(start(ledger, operators), NOW + 30_000L)
        ledger = waiting(start(ledger, operators), NOW + 30_000L)
        ledger = close(ledger, "d")
        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(ledger, operators), "the earliest time of all")

        val order = List(4) {
            val started = start(ledger, operators, NOW + 40_000L)
            ledger = accepted(started)
            started.windowId
        }

        assertEquals(listOf("d", "b", "c", "a"), order)
    }

    /** Nine timeouts of 4 s take longer than the wait of 30 s, so a retry is due at every moment. */
    @Test
    fun aHealthyOperatorIsReachedWhileManyOthersAreAlwaysDue() {
        val failing = List(9) { "failing-$it" }
        val operators = operators(*(failing + "healthy").map { it to "operator of $it" }.toTypedArray())
        var ledger = closed(*failing.toTypedArray())
        var now = NOW
        fun fail(): String? {
            val started = start(ledger, operators, now)
            now += 4_000L
            ledger = waiting(started, now + 30_000L)
            return started.windowId
        }
        assertEquals(failing + failing, List(18) { fail() }, "each has its turn, without a pause")

        ledger = close(ledger, "healthy")

        val next = start(ledger, operators, now)
        assertEquals("healthy", next.windowId)
        ledger = accepted(next)
        assertEquals(failing, List(9) { fail() }, "the retries go on")
    }

    @Test
    fun aReportIsPutBackBehindAnOlderWaitingReportOfItsOperator() {
        val before = operators("a" to "A", "b" to "event of b")
        var ledger = waiting(start(closed("a", "b"), before), NOW + 30_000L)
        val second = start(ledger, before)
        assertEquals("b", second.windowId)
        assertFalse(
            putBackUnsentWindowSubmission(second.ledger, second.submission.submissionKey, before).changed,
            "nothing waits for the operator of b yet",
        )
        val known = operators("a" to "A", "b" to "A")

        ledger = durable(putBackUnsentWindowSubmission(second.ledger, second.submission.submissionKey, known))

        assertEquals(UnsentWindowSubmissionSummary(queued = 1, retrying = 1), summarizeUnsentWindowSubmissions(ledger))
        val restored = decodeUnsentWindowLedgerSnapshot(encodeUnsentWindowLedgerSnapshot(ledger))
        ledger = assertNotNull(restored.ledger, "the queue file must load (${restored.errorCode})")
        assertNothingStarts(ledger, known, NOW, "b waits behind a")
        val first = start(ledger, known, NOW + 30_000L)
        assertEquals("a", first.windowId)
        val next = start(accepted(first), known, NOW + 30_000L)
        assertEquals("b", next.windowId)
        assertEquals(1, next.submission.attempt, "the start that was undone does not count")
        assertNotEquals(second.submission.submissionKey, next.submission.submissionKey)
    }

    /** The older window was selected first, but its operator became known only after the newer one was sent. */
    @Test
    fun ofTheWaitingReportsOfOneOperatorOnlyTheOldestIsRetried() {
        val before = operators("old" to "event of old", "new" to "A")
        var ledger = waiting(start(closed("old", "new"), before), NOW + 40_000L)
        ledger = waiting(start(ledger, before), NOW + 30_000L)
        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(ledger, before))
        val known = operators("old" to "A", "new" to "A")

        assertEquals(NOW + 40_000L, retryNotBeforeEpochMilliseconds(ledger, known), "the time of new starts nothing")
        assertNothingStarts(ledger, known, NOW + 39_999L, "new must wait behind old")
        val first = start(ledger, known, NOW + 40_000L)
        assertEquals("old", first.windowId)
        assertFalse(
            putBackUnsentWindowSubmission(first.ledger, first.submission.submissionKey, known).changed,
            "only an older report holds back",
        )
        assertEquals("new", start(accepted(first), known, NOW + 40_000L).windowId)
    }

    @Test
    fun aDueReportStartsWhenThereIsNoRoomForANewOne() {
        val operators = operators("a" to "A", "b" to "B")
        val waiting = waiting(start(closed("a", "b"), operators), NOW + 30_000L)
        val full = UnsentWindowLedger(waiting.state.copy(nextReportSequence = Long.MAX_VALUE))

        val refused = prepareNextUnsentWindowSubmission(full, 1, NOW, operators)
        assertFalse(refused.isSuccess)
        assertEquals("ledger_capacity_exceeded", refused.errorCode)

        assertEquals("a", start(full, operators, NOW + 30_000L).windowId)
    }

    @Test
    fun windowsWithoutANamedOperatorWaitForEachOther() {
        val operators = operators("b" to "B")
        val ledger = waiting(start(closed("x", "y", "b"), operators), NOW + 30_000L)

        val next = start(ledger, operators)

        assertEquals("b", next.windowId)
        assertNothingStarts(accepted(next), operators, NOW, "y must wait behind x")
    }

    @Test
    fun oneReportCarriesTheWindowsOfOneOperator() {
        val operators = operators("a1" to "A", "b1" to "B", "a2" to "A")

        val prepared = prepareNextUnsentWindowSubmission(closed("a1", "b1", "a2"), 10, NOW, operators)

        val submission = assertNotNull(
            confirmUnsentWindowLedgerPersistence(prepared.ledger, prepared.persistenceRevision).submission,
        )
        assertEquals(listOf("a1", "a2"), List(submission.windowCount) { submission.windowIdAt(it) })
    }

    @Test
    fun theFirstNamedOperatorOfAWindowStays() {
        val operators = operators("a1" to "A", "a2" to "A")
        assertTrue(addUnsentWindowOperator(operators, "a2", "A"))
        assertFalse(addUnsentWindowOperator(operators, "a2", "B"))
        assertFalse(addUnsentWindowOperator(operators, "a3", ""))

        val ledger = waiting(start(closed("a1", "a2"), operators), NOW + 30_000L)

        assertNothingStarts(ledger, operators, NOW, "a2 still belongs to A")
    }

    @Test
    fun waitingReportsAndTheirTimesSurviveARestart() {
        val operators = operators("a" to "A", "b" to "B")
        var ledger = closed("a", "b")
        ledger = waiting(start(ledger, operators), NOW + 30_000L)
        ledger = waiting(start(ledger, operators), NOW + 40_000L)
        val snapshot = encodeUnsentWindowLedgerSnapshot(ledger)
        assertEquals(TWO_WAITING_SNAPSHOT, snapshot)

        val decoded = decodeUnsentWindowLedgerSnapshot(snapshot)

        assertTrue(decoded.isSuccess, "two waiting reports must load (${decoded.errorCode})")
        val restored = assertNotNull(decoded.ledger)
        assertEquals(snapshot, encodeUnsentWindowLedgerSnapshot(restored))
        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(restored, operators))
        val first = start(restored, operators, NOW + 30_000L)
        assertEquals("a", first.windowId)
        assertTrue(
            decodeUnsentWindowLedgerSnapshot(encodeUnsentWindowLedgerSnapshot(first.ledger)).isSuccess,
            "one report in flight beside a waiting one must load",
        )
        val rest = accepted(first)
        assertEquals(NOW + 40_000L, retryNotBeforeEpochMilliseconds(rest, operators))
        assertNothingStarts(rest, operators, NOW + 39_999L, "b keeps its own time")
        assertEquals("b", start(rest, operators, NOW + 40_000L).windowId)
    }

    @Test
    fun aSnapshotWithTwoReportsInFlightIsRefused() {
        val twoInFlight = TWO_WAITING_SNAPSHOT
            .replace("retryable_failed\t${NOW + 30_000L}", "in_flight\t-")
            .replace("retryable_failed\t${NOW + 40_000L}", "in_flight\t-")

        val decoded = decodeUnsentWindowLedgerSnapshot(twoInFlight)

        assertFalse(decoded.isSuccess)
        assertEquals("invalid_snapshot", decoded.errorCode)
    }

    @Test
    fun aQueueFileFromBeforeThisChangeKeepsItsWaitingReportAndTime() {
        val decoded = decodeUnsentWindowLedgerSnapshot(SNAPSHOT_AT_61A25DF5)

        assertTrue(decoded.isSuccess, "the old file must load (${decoded.errorCode})")
        val ledger = assertNotNull(decoded.ledger)
        assertEquals(SNAPSHOT_AT_61A25DF5, encodeUnsentWindowLedgerSnapshot(ledger))
        val sameOperator = operators("a" to "A", "b" to "A")
        assertNothingStarts(ledger, sameOperator, NOW, "b waits behind its own operator")
        val operators = operators("a" to "A", "b" to "B")
        assertEquals(NOW + 30_000L, retryNotBeforeEpochMilliseconds(ledger, operators))
        val other = start(ledger, operators)
        assertEquals("b", other.windowId)
        assertEquals("a", start(accepted(other), operators, NOW + 30_000L).windowId)
    }

    private data class Started(val ledger: UnsentWindowLedger, val submission: UnsentWindowSubmission) {
        val windowId: String? get() = submission.windowIdAt(0)
    }

    private fun operators(vararg keys: Pair<String, String>): UnsentWindowOperatorInput {
        val input = createUnsentWindowOperatorInput()
        keys.forEach { (windowId, key) -> assertTrue(addUnsentWindowOperator(input, windowId, key)) }
        return input
    }

    private fun closed(vararg windowIds: String): UnsentWindowLedger =
        windowIds.fold(assertNotNull(createUnsentWindowLedger(LEDGER_ID).ledger), ::close)

    private fun close(ledger: UnsentWindowLedger, windowId: String): UnsentWindowLedger =
        durable(closeUnsentWindow(durable(openUnsentWindow(ledger, windowId)), windowId, windowId))

    private fun start(
        ledger: UnsentWindowLedger,
        operators: UnsentWindowOperatorInput,
        now: Long = NOW,
    ): Started {
        val prepared = prepareNextUnsentWindowSubmission(ledger, 1, now, operators)
        assertTrue(prepared.isSuccess && prepared.changed, "a report must start (${prepared.errorCode})")
        val emitted = confirmUnsentWindowLedgerPersistence(prepared.ledger, prepared.persistenceRevision)
        return Started(emitted.ledger, assertNotNull(emitted.submission))
    }

    private fun assertNothingStarts(
        ledger: UnsentWindowLedger,
        operators: UnsentWindowOperatorInput,
        now: Long,
        message: String,
    ) {
        val prepared = prepareNextUnsentWindowSubmission(ledger, 1, now, operators)
        assertTrue(prepared.isSuccess, "prepare failed: ${prepared.errorCode}")
        assertFalse(prepared.changed, message)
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

        /** Open and close a (r2) and b (r4), then each is sent and has to wait (r6, r8). */
        val TWO_WAITING_SNAPSHOT = """
            beid-ledger-snapshot\t1
            revision\t8
            ledger-id\t000102030405060708090a0b0c0d0e0f
            next-window-sequence\t3
            next-report-sequence\t3
            windows\t2
            window\t61\t1\t2\t61
            window\t62\t2\t4\t62
            reports\t2
            report\t000102030405060708090a0b0c0d0e0f0000000000000001\t6\t1\tretryable_failed\t1800000030000\t-\t61
            report\t000102030405060708090a0b0c0d0e0f0000000000000002\t8\t1\tretryable_failed\t1800000040000\t-\t62
            end
        """.trimIndent().replace("\\t", "\t") + "\n"

        /**
         * What the encoder of commit 61a25df5 writes when a waits (r4) and b
         * was closed after it (r6). No file of that commit is checked in with
         * this content, so the text follows its encoder, which is unchanged.
         */
        val SNAPSHOT_AT_61A25DF5 = """
            beid-ledger-snapshot\t1
            revision\t6
            ledger-id\t000102030405060708090a0b0c0d0e0f
            next-window-sequence\t3
            next-report-sequence\t2
            windows\t2
            window\t61\t1\t2\t61
            window\t62\t2\t6\t62
            reports\t1
            report\t000102030405060708090a0b0c0d0e0f0000000000000001\t4\t1\tretryable_failed\t1800000030000\t-\t61
            end
        """.trimIndent().replace("\\t", "\t") + "\n"
    }
}
