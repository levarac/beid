package org.levarac.beid.shared.sensing

/**
 * The last registered second belongs to the session. Use only periods
 * established by the registry. A failed read leaves this value unchanged.
 * At expiry there is no wait for another read and no silence timeout.
 */
public class RecordingPeriod(
    public val eventId: String,
    public val validFrom: Long,
    public val validUntil: Long,
) {
    /** The first of the final 300 seconds, or the start of a shorter period. */
    public val refreshAt: Long = maxOf(validFrom, validUntil - 299L)

    public fun contains(second: Long): Boolean = second in validFrom..validUntil

    public fun hasEnded(now: Long): Boolean = now > validUntil

    public fun extending(id: String, from: Long, until: Long): RecordingPeriod {
        if (!eventId.removePrefix("0x").equals(id.removePrefix("0x"), ignoreCase = true)) return this
        if (until <= validUntil || from > validUntil + 1) return this
        return RecordingPeriod(eventId, validFrom, until)
    }
}

/** Every timestamped detection counts, including repeats and delayed callbacks. */
public class DetectionSpan(public val first: Double, public val last: Double) {
    public fun including(second: Double): DetectionSpan =
        DetectionSpan(minOf(first, second), maxOf(last, second))
}

public fun elapsedShowsHours(seconds: Long): Boolean = seconds >= 3600L

/** Native calendars supply local day starts, including on daylight-saving transitions. */
public fun recordingShowsDates(firstDay: Double, lastDay: Double): Boolean = firstDay != lastDay
