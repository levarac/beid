package org.levarac.parallax.submission

import org.levarac.beid.shared.clock.parseHttpDateEpochSeconds
import kotlin.math.min
import kotlin.math.pow

/*
 * Resend rules for a stored Observation, moved from iOS
 * `ReportSubmissionRuntime.swift`. Both apps call
 * [failedSubmissionDisposition]. Only iOS uses the growing wait; Android's
 * `WindowObservationSubmissionDrain` waits a fixed time.
 *
 * Scheduling, deadlines, per-operator state, random generation and persistence
 * stay native. The random factor is an input here.
 */

private const val MAXIMUM_BACKOFF_ATTEMPT: Int = 9
private const val MAXIMUM_BACKOFF_SECONDS: Double = 300.0

/** One bad header must not stop sending for good. */
private const val MAXIMUM_OPERATOR_WAIT_MILLISECONDS: Long = 3_600_000L
private const val CLOCK_STEP_TOLERANCE_MILLISECONDS: Long = 5_000L

/**
 * Lower rounds go first, oldest first within a round. Keep the initial send
 * and its first two retries together for short outages. Each further failure
 * gives less frequently tried observations a turn at the next operator wakeup.
 */
public fun submissionRetryRound(failedAttempts: Int): Int = (failedAttempts - 2).coerceAtLeast(0)

/** The operator's earliest permitted request time, at most one hour away, or zero for no further wait. */
public fun submissionRetryAfterEpochMilliseconds(result: SubmissionResult, nowEpochMilliseconds: Long): Long {
    val value = result.retryAfter?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
    val now = nowEpochMilliseconds.coerceAtLeast(0L)
    val limit = now + MAXIMUM_OPERATOR_WAIT_MILLISECONDS
    if (value.all { it in '0'..'9' }) {
        val seconds = value.toLongOrNull() ?: return limit
        if (seconds == 0L) return 0L
        return if (seconds >= MAXIMUM_OPERATOR_WAIT_MILLISECONDS / 1_000L) limit else now + seconds * 1_000L
    }
    val deadline = (parseHttpDateEpochSeconds(value) ?: return 0L) * 1_000L
    return if (deadline > now) minOf(deadline, limit) else 0L
}

/**
 * Cap a saved wait after a small backward clock step. A deadline farther
 * beyond the cap indicates a wrong clock at save time and is ignored.
 */
public fun savedSubmissionWaitEpochMilliseconds(deadline: Long, nowEpochMilliseconds: Long): Long {
    val now = nowEpochMilliseconds.coerceAtLeast(0L)
    if (deadline <= now) return deadline
    val remaining = deadline - now
    return when {
        remaining <= MAXIMUM_OPERATOR_WAIT_MILLISECONDS -> deadline
        remaining <= MAXIMUM_OPERATOR_WAIT_MILLISECONDS + CLOCK_STEP_TOLERANCE_MILLISECONDS ->
            now + MAXIMUM_OPERATOR_WAIT_MILLISECONDS
        else -> 0L
    }
}

/** Keep the longer wait without rounding the host's clock readings. */
private fun <T : Comparable<T>> laterDeadline(local: T, operator: T): T = maxOf(local, operator)

public fun submissionRetryDeadline(localDeadline: Double, operatorDeadline: Double): Double =
    laterDeadline(localDeadline, operatorDeadline)

public fun submissionRetryDeadlineMillis(localDeadline: Long, operatorDeadline: Long): Long =
    laterDeadline(localDeadline, operatorDeadline)

/** Whether a stored Observation is sent again after a failed send. */
public enum class FailedSubmissionDisposition {
    /** Keep the stored Observation and send it again after a wait. */
    RETRY,

    /** Stop automatic sending of the stored Observation. */
    TERMINAL,
}

/**
 * The attempt number for the send that follows [previousAttempt], where 0
 * means nothing has been sent since the last success.
 *
 * The number stops growing at 9. That limits the wait only: a stored
 * Observation stays retryable for as many attempts as it needs.
 *
 * @throws IllegalArgumentException if [previousAttempt] is negative.
 */
public fun nextSubmissionRetryAttempt(previousAttempt: Int): Int {
    require(previousAttempt >= 0) { "previousAttempt must not be negative" }
    return if (previousAttempt >= MAXIMUM_BACKOFF_ATTEMPT) MAXIMUM_BACKOFF_ATTEMPT else previousAttempt + 1
}

/**
 * Seconds to wait before sending again after failed attempt number [attempt].
 *
 * The backoff doubles from 2 seconds up to 300. [jitterUnit], drawn by the
 * host from 0 through 1, picks a point between half the backoff and all of it,
 * which keeps a non-zero minimum wait and spreads retries across devices.
 *
 * There is no wait before the first attempt, so the host must not ask for one.
 * An uncaught exception from Swift Export ends the process, and iOS therefore
 * checks its attempt number before calling.
 *
 * @throws IllegalArgumentException if [attempt] is below 1 or [jitterUnit] is
 *   outside 0..1.
 */
public fun submissionRetryDelaySeconds(attempt: Int, jitterUnit: Double): Double {
    require(attempt >= 1) { "attempt must be at least 1" }
    require(jitterUnit in 0.0..1.0) { "jitterUnit must be between 0 and 1" }
    val backoffSeconds = min(2.0 * 2.0.pow((attempt - 1).toDouble()), MAXIMUM_BACKOFF_SECONDS)
    return backoffSeconds * (0.5 + 0.5 * jitterUnit)
}

/**
 * Classifies a failed send from the fields of its [SubmissionResult].
 *
 * This is deliberately wider than [SubmissionResult.isRetryable]. When no
 * response arrived ([statusCode] 0 with `http_error`), the operator has not
 * refused the Observation, so it must be kept and sent again.
 */
public fun failedSubmissionDisposition(
    isRetryable: Boolean,
    statusCode: Int,
    errorCode: String?,
): FailedSubmissionDisposition {
    val receivedNoResponse = statusCode == 0 && errorCode == SubmissionErrorCode.HTTP_ERROR.wireName
    return if (isRetryable || receivedNoResponse) {
        FailedSubmissionDisposition.RETRY
    } else {
        FailedSubmissionDisposition.TERMINAL
    }
}
