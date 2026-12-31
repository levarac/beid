package org.levarac.beid.shared.report

/**
 * How long after its five minutes a window closes by itself. Long enough for a
 * detection that is still being delivered at the boundary, and short against
 * the 300 seconds before the end of the event in which an operator no longer
 * accepts an observation.
 */
private const val WINDOW_CLOSE_GRACE_MILLIS = 30_000L

/**
 * The longest single wait before the clock is read again. A wait follows
 * neither a clock that is set forward nor the time the phone sleeps or the app
 * is suspended, so this is how late the closing can be after either.
 */
private const val WINDOW_CLOSE_LONGEST_WAIT_MILLIS = 30_000L

/**
 * How long the timer of a window waits before it asks again, or 0 when the
 * window closes now (beid#1121).
 *
 * A window closes 30 seconds after its end. One that a late detection
 * completes at that time or after it closes 30 seconds after that detection.
 * Later detections do not move the closing time, and a clock that is set back
 * does.
 *
 * All times are the phone's date and time in milliseconds since 1970. The
 * native timer keeps the first two for as long as it waits for the window.
 *
 * @param windowEndEpochMillis the end of the five minutes.
 * @param completedAtEpochMillis when the timer was started. That is the
 *   detection which gave the window everything that its observation needs, and
 *   on Android before that also its first detection.
 */
public fun windowCloseWaitMillis(
    windowEndEpochMillis: Long,
    completedAtEpochMillis: Long,
    nowEpochMillis: Long,
): Long {
    val closesAt = windowCloseEpochMillis(windowEndEpochMillis, completedAtEpochMillis)
    return (closesAt - nowEpochMillis).coerceIn(0L, WINDOW_CLOSE_LONGEST_WAIT_MILLIS)
}

/** Preserve the timer's closing time if the app restarts after the window has ended. */
public fun windowCloseEpochMillis(windowEndEpochMillis: Long, completedAtEpochMillis: Long): Long {
    val regular = windowEndEpochMillis + WINDOW_CLOSE_GRACE_MILLIS
    return if (completedAtEpochMillis < regular) regular else completedAtEpochMillis + WINDOW_CLOSE_GRACE_MILLIS
}
