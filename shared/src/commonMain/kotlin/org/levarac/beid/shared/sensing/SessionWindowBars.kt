package org.levarac.beid.shared.sensing

import org.levarac.beid.shared.aggregation.SessionAggregate

private const val BAR_COUNT = 6
private const val EMPTY_HEIGHT = 4
private const val ONE_DEVICE_HEIGHT = 16
private const val HEIGHT_PER_DEVICE = 2
private const val MAX_HEIGHT = 40

/** How a window bar is drawn. The host maps each tone to a color. */
public enum class SessionWindowBarTone {
    /** The rightmost bar, with or without a detection. */
    CURRENT,

    /** An earlier window in which at least one device was heard. */
    HEARD,

    /** An earlier window without a detection. */
    EMPTY,
}

/** One of the six bars. [peerCount] is null when the window has no detection. */
public class SessionWindowBar internal constructor(
    public val peerCount: Int?,
    /** In dp or pt. */
    public val height: Int,
    public val tone: SessionWindowBarTone,
)

/**
 * The bars for the last six windows of a session, oldest first, and the numbers
 * that a screen reader speaks for them.
 *
 * The spoken numbers cover only windows of the session: one without a detection
 * counts as 0, and bars from before the session are left out. There is nothing
 * to speak while the session has no window.
 */
public class SessionWindowBars internal constructor(
    internal val bars: List<SessionWindowBar>,
    internal val spokenPeerCounts: List<Int>,
    /** Start of the oldest bar's window in Unix seconds, or null when no window ends the bars. */
    public val oldestWindowStart: Long?,
) {
    public val barCount: Int
        get() = bars.size

    public fun barAt(index: Int): SessionWindowBar? = bars.getOrNull(index)

    public val spokenWindowCount: Int
        get() = spokenPeerCounts.size

    public fun spokenPeerCountAt(index: Int): Int? = spokenPeerCounts.getOrNull(index)
}

/**
 * Builds the bars of a session.
 *
 * [currentWindowIndex] is the window of the host's clock while sensing. Null is
 * for a saved Record, whose bars end at its last observed window. [eninSeconds]
 * is the length of one window.
 */
public fun sessionWindowBars(
    aggregate: SessionAggregate?,
    currentWindowIndex: Long?,
    eninSeconds: Int,
): SessionWindowBars {
    val windows = aggregate?.windows.orEmpty()
    val end = currentWindowIndex ?: windows.lastOrNull()?.windowIndex
        ?: return SessionWindowBars(List(BAR_COUNT) { windowBar(null, isCurrent = false) }, emptyList(), null)

    val oldest = end - (BAR_COUNT - 1)
    val peerCounts = windows.associate { it.windowIndex to it.peerCount }
    val bars = (oldest..end).map { windowBar(peerCounts[it], isCurrent = it == end) }

    val firstOfSession = windows.firstOrNull()?.windowIndex
    val spoken = if (firstOfSession == null) {
        emptyList()
    } else {
        (maxOf(oldest, firstOfSession)..end).map { peerCounts[it] ?: 0 }
    }
    return SessionWindowBars(bars, spoken, oldest * eninSeconds)
}

private fun windowBar(peerCount: Int?, isCurrent: Boolean): SessionWindowBar {
    val heard = peerCount ?: 0
    return SessionWindowBar(
        peerCount = peerCount,
        height = if (heard > 0) minOf(MAX_HEIGHT, ONE_DEVICE_HEIGHT + (heard - 1) * HEIGHT_PER_DEVICE) else EMPTY_HEIGHT,
        tone = when {
            isCurrent -> SessionWindowBarTone.CURRENT
            heard > 0 -> SessionWindowBarTone.HEARD
            else -> SessionWindowBarTone.EMPTY
        },
    )
}
