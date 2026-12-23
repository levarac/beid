package org.levarac.beid.shared.event

/** What an update does to Home's current wait for something to join. */
public enum class HomeStandbyIntervalAction {
    /** Record the current clock reading as the start of a new interval. */
    START,

    /** Leave the recorded start as it is, so the interval keeps running. */
    KEEP,

    /** Discard the recorded start; the next interval is timed from scratch. */
    RESET,
}

/**
 * Seconds of uninterrupted listening on Home, with nothing joinable, before
 * code entry is offered. This is product timing and nothing on the wire
 * depends on it.
 */
private const val HOME_CODE_ENTRY_DELAY_SECONDS: Double = 30.0

/**
 * Decides whether an update starts, keeps or discards the listening interval.
 *
 * [isListening] says whether the host already holds a start time. Only a
 * joinable candidate ends the wait: a nearby event whose JOIN is disabled
 * leaves nothing to tap, so the host reports it as [hasJoinableCandidates]
 * `false`.
 */
public fun homeStandbyIntervalAction(
    isListening: Boolean,
    isEnabled: Boolean,
    hasJoinableCandidates: Boolean,
): HomeStandbyIntervalAction = when {
    !isEnabled || hasJoinableCandidates -> HomeStandbyIntervalAction.RESET
    isListening -> HomeStandbyIntervalAction.KEEP
    else -> HomeStandbyIntervalAction.START
}

/**
 * Whether Home offers code entry after [elapsedSeconds] of the current
 * interval. A host that is not listening never offers it.
 *
 * The input is elapsed time, never a clock reading. Each host owns its uptime
 * clock, the stored start and the subtraction, including the clamp at zero.
 */
public fun homeStandbyOffersCodeEntry(isListening: Boolean, elapsedSeconds: Double): Boolean =
    isListening && elapsedSeconds >= HOME_CODE_ENTRY_DELAY_SECONDS
