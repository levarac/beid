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

    /**
     * A normal join gets the five-minute check. If that check would
     * coincide with admission, read once more a minute before the last
     * second, or halfway to it for a later join. Never read at expiry.
     */
    public fun nextReadAfterJoin(joinedAtMillis: Long): Long? {
        if (validUntil >= Long.MAX_VALUE / 1_000L) return null
        val normalRead = refreshAt * 1_000L
        if (joinedAtMillis < normalRead) return normalRead
        val last = validUntil * 1_000L
        if (joinedAtMillis < last - 60_000L) return last - 60_000L
        // If no millisecond remains before the final second, that second
        // is still in the period. Use it for the halfway check too.
        val limit = if (joinedAtMillis < last - 1L) last else last + 1_000L
        if (joinedAtMillis >= limit - 1L) return null
        return joinedAtMillis + (limit - joinedAtMillis) / 2L
    }

    public fun contains(second: Long): Boolean = second in validFrom..validUntil

    public fun hasEnded(now: Long): Boolean = now > validUntil

    /** A verified reply can extend live coverage through the last covered second, never after it. */
    public fun applyingReply(id: String, from: Long, until: Long, receivedAt: Long): RecordingPeriod =
        if (hasEnded(receivedAt)) this else extending(id, from, until)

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
