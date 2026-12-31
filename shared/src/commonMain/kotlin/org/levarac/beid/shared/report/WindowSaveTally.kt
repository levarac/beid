package org.levarac.beid.shared.report

/**
 * One recording, one outcome per window ID. A durable save supersedes a
 * failure, even if another write for the same window subsequently fails.
 * Neither delivery status nor a possible interruption is a save outcome.
 */
public class WindowSaveTally {
    private val savedIds = linkedSetOf<String>()
    private val failedIds = linkedSetOf<String>()

    public val savedCount: Int get() = savedIds.size
    public val failedCount: Int get() = failedIds.size

    public fun record(windowId: String, saved: Boolean) {
        if (saved) {
            failedIds.remove(windowId)
            savedIds.add(windowId)
        } else if (windowId !in savedIds) {
            failedIds.add(windowId)
        }
    }

    public fun savedAt(index: Int): String? = savedIds.elementAtOrNull(index)
    public fun failedAt(index: Int): String? = failedIds.elementAtOrNull(index)
}
