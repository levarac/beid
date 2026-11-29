package org.levarac.beid.shared.report

import kotlin.math.pow

/**
 * Per-operator retry budget for durable report submissions: the decision half
 * of the iOS `ReportSubmissionRetryController`, moved here unchanged (beid#999).
 *
 * One budget per operator origin, irrespective of that operator's queue size.
 * Each started attempt raises the origin's attempt count, saturating at
 * [MAXIMUM_BACKOFF_ATTEMPT]; only the exponent saturates, so a durable record
 * stays retryable indefinitely. A retryable failure sets the origin's deadline
 * to `now + backoff * (0.5 + 0.5 * jitter)` with
 * `backoff = min(2 * 2^(attempt - 1), MAXIMUM_DELAY_SECONDS)` (equal jitter:
 * a non-zero minimum wait that still spreads device retries). Success or a
 * terminal failure forgets the origin.
 *
 * Time is passed in, in seconds, and nothing here schedules, sleeps or reads a
 * clock: the host owns the timer, its cancellation token and the single
 * device-wide in-flight slot. After [stop] every query refuses.
 */
public class SubmissionRetryBudget public constructor() {
    private class OperatorRetry {
        var attempt: Int = 0
        var deadlineSeconds: Double? = null
    }

    private val operators = LinkedHashMap<String, OperatorRetry>()

    // A getter-only property: Swift Export cannot bridge a `private set`.
    private var stopped = false

    public val isStopped: Boolean get() = stopped

    /** Whether [operatorOrigin] may start an attempt now. An early probe ignores a pending deadline. */
    public fun canBeginAttempt(operatorOrigin: String, nowSeconds: Double, allowEarlyProbe: Boolean): Boolean {
        if (isStopped) return false
        val deadline = operators[operatorOrigin]?.deadlineSeconds ?: return true
        return allowEarlyProbe || nowSeconds >= deadline
    }

    /**
     * Starts an attempt when [canBeginAttempt] allows it: clears the origin's
     * deadline and counts the attempt. The host must suspend its wakeup while
     * the attempt occupies the in-flight slot.
     */
    public fun beginAttempt(operatorOrigin: String, nowSeconds: Double, allowEarlyProbe: Boolean): Boolean {
        if (!canBeginAttempt(operatorOrigin, nowSeconds, allowEarlyProbe)) return false
        val state = operators.getOrPut(operatorOrigin) { OperatorRetry() }
        state.deadlineSeconds = null
        state.attempt = minOf(state.attempt + 1, MAXIMUM_BACKOFF_ATTEMPT)
        return true
    }

    /**
     * Records a retryable failure for an origin that has started an attempt and
     * returns its new deadline. Returns null, changing nothing, after [stop] or
     * for an origin with no attempt.
     */
    public fun recordRetryableFailure(operatorOrigin: String, nowSeconds: Double, jitter: Double): Double? {
        if (isStopped) return null
        val state = operators[operatorOrigin] ?: return null
        if (state.attempt <= 0) return null
        val deadline = nowSeconds + retryDelaySeconds(state.attempt, jitter)
        state.deadlineSeconds = deadline
        return deadline
    }

    /** Forgets [operatorOrigin]'s attempts and deadline (accepted or terminally failed). */
    public fun finish(operatorOrigin: String) {
        operators.remove(operatorOrigin)
    }

    /** The earliest pending deadline across origins, or null when none is pending or after [stop]. */
    public fun earliestDeadlineSeconds(): Double? {
        if (isStopped) return null
        return operators.values.mapNotNull { it.deadlineSeconds }.minOrNull()
    }

    /** The attempt count for [operatorOrigin]; 0 when it has none. For diagnostics and tests. */
    public fun attemptCount(operatorOrigin: String): Int = operators[operatorOrigin]?.attempt ?: 0

    public fun stop() {
        stopped = true
        operators.clear()
    }

    public companion object {
        public const val MAXIMUM_BACKOFF_ATTEMPT: Int = 9
        public const val MAXIMUM_DELAY_SECONDS: Double = 300.0
    }
}

/** The wait after the [attempt]-th failed attempt, for a jitter sample in [0, 1]. */
public fun retryDelaySeconds(attempt: Int, jitter: Double): Double {
    val backoff = minOf(2.0 * 2.0.pow(attempt - 1), SubmissionRetryBudget.MAXIMUM_DELAY_SECONDS)
    return backoff * (0.5 + 0.5 * jitter)
}

/** Which operator call produced a submission result. */
public enum class SubmissionAttemptPhase { RECEIPT_LOOKUP, POST }

/** What the host does with one operator result. */
public enum class SubmissionResultDecision {
    /** Persist the verified receipt, finish the origin, drain the next record. */
    PERSIST_RECEIPT,

    /**
     * The lookup proved the operator holds no receipt for these bytes: POST
     * them. A durable SUBMITTING record means an earlier POST may have reached
     * the operator, so only this explicit answer permits sending again.
     */
    POST_AFTER_MISSING_RECEIPT,

    /** Keep the record, mark the waiting notice, record a retryable failure, drain. */
    RETRY_LATER,

    /** Record the terminal failure ([terminalSubmissionErrorCode]), finish the origin, drain. */
    STOP_TERMINAL,
}

/**
 * Decides what one operator result means, from the result's fields. A result
 * with no HTTP response (`statusCode == 0`, `errorCode == "http_error"`) is a
 * transport failure and is retried even when the client did not mark it
 * retryable.
 */
public fun decideSubmissionResult(
    phase: SubmissionAttemptPhase,
    isSuccess: Boolean,
    hasReceipt: Boolean,
    statusCode: Int,
    isRetryable: Boolean,
    errorCode: String?,
): SubmissionResultDecision {
    if (isSuccess && hasReceipt) return SubmissionResultDecision.PERSIST_RECEIPT
    if (phase == SubmissionAttemptPhase.RECEIPT_LOOKUP && errorCode == RECEIPT_NOT_FOUND) {
        return SubmissionResultDecision.POST_AFTER_MISSING_RECEIPT
    }
    val isNoResponseTransportFailure = statusCode == 0 && errorCode == "http_error"
    return if (isRetryable || isNoResponseTransportFailure) {
        SubmissionResultDecision.RETRY_LATER
    } else {
        SubmissionResultDecision.STOP_TERMINAL
    }
}

/** The code recorded for a terminal failure. */
public fun terminalSubmissionErrorCode(errorCode: String?): String = errorCode ?: "submission_failed"

private const val RECEIPT_NOT_FOUND = "receipt_not_found"
