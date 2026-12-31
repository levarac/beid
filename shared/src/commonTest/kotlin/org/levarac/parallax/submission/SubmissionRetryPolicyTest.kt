package org.levarac.parallax.submission

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Expected values are literals, so a changed production constant turns these red. */
class SubmissionRetryPolicyTest {
    @Test
    fun operatorWaitNeverShortensTheLocalDelay() {
        assertEquals(1.625, submissionRetryDeadline(1.625, 1.0))
        assertEquals(90.0, submissionRetryDeadline(1.625, 90.0))
        assertEquals(30_000L, submissionRetryDeadlineMillis(30_000L, 1_000L))
        assertEquals(90_000L, submissionRetryDeadlineMillis(30_000L, 90_000L))
    }

    @Test
    fun savedWaitAllowsASmallBackwardClockStepButDropsDistantDeadlines() {
        assertEquals(3_601_000L, savedSubmissionWaitEpochMilliseconds(3_601_000L, 1_000L))
        assertEquals(3_601_000L, savedSubmissionWaitEpochMilliseconds(3_601_001L, 1_000L))
        assertEquals(3_601_000L, savedSubmissionWaitEpochMilliseconds(3_603_000L, 1_000L))
        assertEquals(3_601_000L, savedSubmissionWaitEpochMilliseconds(3_606_000L, 1_000L))
        assertEquals(0L, savedSubmissionWaitEpochMilliseconds(3_606_001L, 1_000L))
        assertEquals(500L, savedSubmissionWaitEpochMilliseconds(500L, 1_000L))
        assertEquals(0L, savedSubmissionWaitEpochMilliseconds(Long.MAX_VALUE, -1L))
    }

    @Test
    fun attemptCountGrowsByOneAndStopsAtNine() {
        val counted = generateSequence(0) { nextSubmissionRetryAttempt(it) }.drop(1).take(12).toList()
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 9, 9, 9), counted)
        assertEquals(9, nextSubmissionRetryAttempt(10))
        assertEquals(9, nextSubmissionRetryAttempt(Int.MAX_VALUE))
    }

    @Test
    fun aNegativeAttemptCountIsRejected() {
        assertFailsWith<IllegalArgumentException> { nextSubmissionRetryAttempt(-1) }
        assertFailsWith<IllegalArgumentException> { nextSubmissionRetryAttempt(Int.MIN_VALUE) }
    }

    @Test
    fun waitDoublesToTheFiveMinuteCapAndJitterCoversItsUpperHalf() {
        // attempt, wait at jitter 0, 0.5 and 1
        val expected = listOf(
            listOf(1.0, 1.0, 1.5, 2.0),
            listOf(2.0, 2.0, 3.0, 4.0),
            listOf(3.0, 4.0, 6.0, 8.0),
            listOf(4.0, 8.0, 12.0, 16.0),
            listOf(5.0, 16.0, 24.0, 32.0),
            listOf(6.0, 32.0, 48.0, 64.0),
            listOf(7.0, 64.0, 96.0, 128.0),
            listOf(8.0, 128.0, 192.0, 256.0),
            listOf(9.0, 150.0, 225.0, 300.0),
            listOf(10.0, 150.0, 225.0, 300.0),
        )
        for ((attempt, atZero, atHalf, atOne) in expected) {
            assertEquals(atZero, submissionRetryDelaySeconds(attempt.toInt(), 0.0), "attempt $attempt, jitter 0")
            assertEquals(atHalf, submissionRetryDelaySeconds(attempt.toInt(), 0.5), "attempt $attempt, jitter 0.5")
            assertEquals(atOne, submissionRetryDelaySeconds(attempt.toInt(), 1.0), "attempt $attempt, jitter 1")
        }
        assertEquals(300.0, submissionRetryDelaySeconds(Int.MAX_VALUE, 1.0))
    }

    @Test
    fun waitHasTheSameBitsAsTheSwiftFormulaItReplaced() {
        assertEquals(0x3ff1f9add3739636L, submissionRetryDelaySeconds(1, 0.123456789).toRawBits())
        assertEquals(0x4011f9add3739636L, submissionRetryDelaySeconds(3, 0.123456789).toRawBits())
        assertEquals(0x4061f9add3739636L, submissionRetryDelaySeconds(8, 0.123456789).toRawBits())
        assertEquals(0x40651097b3cb7407L, submissionRetryDelaySeconds(9, 0.123456789).toRawBits())
    }

    @Test
    fun waitRejectsAttemptsBelowOneAndJitterOutsideTheUnitInterval() {
        for (attempt in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("attempt $attempt") {
                submissionRetryDelaySeconds(attempt, 0.5)
            }
        }
        for (jitterUnit in listOf(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException>("jitter $jitterUnit") {
                submissionRetryDelaySeconds(1, jitterUnit)
            }
        }
    }

    @Test
    fun aRetryableResultIsAlwaysSentAgain() {
        for (statusCode in listOf(0, 400, 408, 429, 503)) {
            for (errorCode in listOf(null, "timeout", "rate_limited", "server_error", "http_error", "rejected")) {
                assertEquals(
                    "RETRY",
                    failedSubmissionDisposition(true, statusCode, errorCode).name,
                    "status $statusCode, error $errorCode",
                )
            }
        }
    }

    @Test
    fun onlyAMissingResponseIsSentAgainWithoutTheRetryableFlag() {
        val expected = listOf(
            Triple(0, "http_error", "RETRY"),
            // No status, but a different failure than a missing response.
            Triple(0, "cancelled", "TERMINAL"),
            Triple(0, "protocol_error", "TERMINAL"),
            Triple(0, "timeout", "TERMINAL"),
            Triple(0, "HTTP_ERROR", "TERMINAL"),
            Triple(0, "", "TERMINAL"),
            Triple(0, null, "TERMINAL"),
            // The operator did answer.
            Triple(400, "http_error", "TERMINAL"),
            Triple(503, "http_error", "TERMINAL"),
            Triple(-1, "http_error", "TERMINAL"),
            Triple(1, "http_error", "TERMINAL"),
            Triple(409, "conflict", "TERMINAL"),
            Triple(422, "rejected", "TERMINAL"),
            Triple(422, null, "TERMINAL"),
        )
        for ((statusCode, errorCode, disposition) in expected) {
            assertEquals(
                disposition,
                failedSubmissionDisposition(false, statusCode, errorCode).name,
                "status $statusCode, error $errorCode",
            )
        }
    }
}
