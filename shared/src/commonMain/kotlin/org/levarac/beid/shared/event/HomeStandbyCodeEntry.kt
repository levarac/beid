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
 * code entry becomes the primary action. This is product timing and nothing on the wire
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

/** Presentation of the single manual entry action on Now. */
public enum class HomeStandbyCodeEntryStyle { HIDDEN, COMPACT, PRIMARY }

/**
 * While listening with nothing joinable, show the action immediately and
 * promote it at 30 seconds. The host supplies elapsed uptime in seconds.
 */
public fun homeStandbyCodeEntryStyle(
    isListening: Boolean,
    elapsedSeconds: Double,
): HomeStandbyCodeEntryStyle = when {
    !isListening -> HomeStandbyCodeEntryStyle.HIDDEN
    elapsedSeconds >= HOME_CODE_ENTRY_DELAY_SECONDS -> HomeStandbyCodeEntryStyle.PRIMARY
    else -> HomeStandbyCodeEntryStyle.COMPACT
}

/** Android still shows only the primary action. */
public fun homeStandbyOffersCodeEntry(isListening: Boolean, elapsedSeconds: Double): Boolean =
    homeStandbyCodeEntryStyle(isListening, elapsedSeconds) == HomeStandbyCodeEntryStyle.PRIMARY
