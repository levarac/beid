package org.levarac.beid.navigation

import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.shared.event.HomeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyCodeEntryStyle

/**
 * A visible, uninterrupted empty-discovery interval, measured by uptime.
 * Counterpart of iOS `HomeStandbyState` (`ios/Beid/Navigation/HomeStandbyState.swift`,
 * PR #795). Shared code decides when the interval starts, continues or resets and
 * how to present code entry; this class owns the clock readings only.
 *
 * Times are uptime milliseconds (`SystemClock.uptimeMillis()` in production),
 * never wall-clock time, so a clock change cannot shorten or extend the wait.
 */
data class HomeStandbyState(val listeningStartedAtMillis: Long? = null) {
    /**
     * Starts the interval the first time Now is enabled with nothing to join
     * and keeps it through repeated updates; any disabled update, or one with
     * a joinable candidate, discards it, so the next interval is timed from
     * scratch. Only a joinable candidate ends the wait: a nearby event whose
     * JOIN is disabled leaves nothing to tap, so it does not (iOS
     * `update(isEnabled:hasJoinableCandidates:now:)`).
     */
    fun update(isEnabled: Boolean, hasJoinableCandidates: Boolean, nowMillis: Long): HomeStandbyState =
        when (homeStandbyIntervalAction(listeningStartedAtMillis != null, isEnabled, hasJoinableCandidates)) {
            HomeStandbyIntervalAction.START -> HomeStandbyState(nowMillis)
            HomeStandbyIntervalAction.KEEP -> this
            HomeStandbyIntervalAction.RESET -> HomeStandbyState()
        }

    fun elapsedMillis(atMillis: Long): Long {
        val startedAt = listeningStartedAtMillis ?: return 0L
        return maxOf(0L, atMillis - startedAt)
    }

    fun codeEntryStyle(atMillis: Long): HomeStandbyCodeEntryStyle =
        homeStandbyCodeEntryStyle(
            isListening = listeningStartedAtMillis != null,
            elapsedSeconds = elapsedMillis(atMillis) / 1_000.0,
        )
}

/** The two Home tabs, as iOS `HomeTab`. */
enum class HomeTab { Now, Records }
