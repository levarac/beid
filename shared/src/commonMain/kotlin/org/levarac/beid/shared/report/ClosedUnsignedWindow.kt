package org.levarac.beid.shared.report

private const val CLOSED_WINDOW_HEADER = "beid-closed-window\t1"

/**
 * A window that has closed and has no signature yet, because no Event
 * Definition for its closing time is known (beid#1150).
 *
 * It holds everything a later signature needs: the evidence of the window and
 * the time at which it closed. That time is taken once, when the window
 * closes, and becomes `observedAt` whenever the window is signed. The digest
 * in [draft] is the one of the definition the window was opened with. The
 * signature uses the digest of the definition in force at
 * [observedAtEpochSeconds] instead.
 *
 * It is not part of [UnsentWindowLedger]. Nothing here can be sent, so it must
 * never count as waiting to be sent.
 */
public class ClosedUnsignedWindow internal constructor(
    public val draft: WindowObservationDraft,
    public val observedAtEpochSeconds: Long,
    /** Why the window is never signed, or `null` while it still can be. */
    public val finalReason: String?,
)

/**
 * Returns `null` for a draft without an event signing public key, because
 * nothing could tell later whether the window may still be signed, and for a
 * time before 1970.
 */
public fun createClosedUnsignedWindow(
    draft: WindowObservationDraft,
    observedAtEpochSeconds: Long,
): ClosedUnsignedWindow? {
    if (draft.eventSigningPublicKeyHex == null || observedAtEpochSeconds < 0L) return null
    return ClosedUnsignedWindow(draft, observedAtEpochSeconds, finalReason = null)
}

/** The same window, never to be signed. [reason] is a short code of lowercase letters and `_`, for diagnosis. */
public fun finalClosedUnsignedWindow(
    window: ClosedUnsignedWindow,
    reason: String,
): ClosedUnsignedWindow? =
    if (reason.isFinalReason()) {
        ClosedUnsignedWindow(window.draft, window.observedAtEpochSeconds, reason)
    } else {
        null
    }

/** The canonical text native storage must write atomically: three lines, then the text of the draft. */
public fun encodeClosedUnsignedWindow(window: ClosedUnsignedWindow): String = buildString {
    append(CLOSED_WINDOW_HEADER).append('\n')
    append("observed-at\t").append(window.observedAtEpochSeconds).append('\n')
    append("final\t").append(window.finalReason ?: "-").append('\n')
    append(encodeWindowObservationDraftSnapshot(window.draft))
}

/** Returns `null` for anything but the canonical text. A damaged file is never read as an empty window. */
public fun decodeClosedUnsignedWindow(encoded: String): ClosedUnsignedWindow? = try {
    val lines = encoded.split('\n', limit = 4)
    require(lines.size == 4 && lines[0] == CLOSED_WINDOW_HEADER)
    val observedAt = lines[1].valueOf("observed-at").parseDraftCanonicalLong()
    val reason = lines[2].valueOf("final").takeIf { it != "-" }
    val draft = requireNotNull(decodeWindowObservationDraftSnapshot(lines[3]).draft)
    val window = requireNotNull(createClosedUnsignedWindow(draft, observedAt))
    if (reason == null) window else finalClosedUnsignedWindow(window, reason)
} catch (_: IllegalArgumentException) {
    null
}

private fun String.valueOf(name: String): String {
    require(startsWith("$name\t"))
    return substring(name.length + 1)
}

private fun String.isFinalReason(): Boolean =
    length in 1..64 && all { it in 'a'..'z' || it == '_' }
