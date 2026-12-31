package org.levarac.beid.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle

/**
 * JUnit port of iOS `HomeStandbyStateTests` (`ios/BeidTests/HomeStandbyStateTests.swift`,
 * PR #795). Times are uptime milliseconds; [s] keeps the iOS values readable.
 */
class HomeStandbyStateTest {
    private fun s(seconds: Long): Long = seconds * 1_000L

    @Test
    fun theSmallControlShowsOnlyWhileAnIntervalRunsBelowThirtySeconds() {
        assertEquals(HomeStandbyCodeEntryStyle.HIDDEN, HomeStandbyState().codeEntryStyle(atMillis = s(300)))
        val state = HomeStandbyState().update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(100)))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(130) - 1))
        assertEquals(HomeStandbyCodeEntryStyle.PRIMARY, state.codeEntryStyle(atMillis = s(130)))
    }

    @Test
    fun codeEntryGainsEmphasisAtThirtySeconds() {
        val state = HomeStandbyState().update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(129)))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(130) - 1))
        assertEquals(HomeStandbyCodeEntryStyle.PRIMARY, state.codeEntryStyle(atMillis = s(130)))
    }

    @Test
    fun candidateArrivalCancelsAndRemovalRestartsTheInterval() {
        var state = HomeStandbyState()
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        state = state.update(isEnabled = true, hasJoinableCandidates = true, nowMillis = s(129))
        assertEquals(HomeStandbyCodeEntryStyle.HIDDEN, state.codeEntryStyle(atMillis = s(200)))
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(300))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(329)))
        assertEquals(HomeStandbyCodeEntryStyle.PRIMARY, state.codeEntryStyle(atMillis = s(330)))
    }

    @Test
    fun leavingHomeOrPausingDiscoveryDiscardsTheInterval() {
        var state = HomeStandbyState()
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        state = state.update(isEnabled = false, hasJoinableCandidates = false, nowMillis = s(129))
        assertEquals(HomeStandbyCodeEntryStyle.HIDDEN, state.codeEntryStyle(atMillis = s(500)))
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(600))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(629)))
        assertEquals(HomeStandbyCodeEntryStyle.PRIMARY, state.codeEntryStyle(atMillis = s(630)))
    }

    @Test
    fun repeatedUpdatesDoNotRestartAnUninterruptedInterval() {
        var state = HomeStandbyState()
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(115))
        state = state.update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(129))
        assertEquals(HomeStandbyCodeEntryStyle.PRIMARY, state.codeEntryStyle(atMillis = s(130)))
        assertEquals(s(30), state.elapsedMillis(atMillis = s(130)))
    }

    @Test
    fun noFallbackBeforeDiscoveryBeginsOrWhileCandidatesExist() {
        var state = HomeStandbyState()
        assertEquals(HomeStandbyCodeEntryStyle.HIDDEN, state.codeEntryStyle(atMillis = s(300)))
        state = state.update(isEnabled = true, hasJoinableCandidates = true, nowMillis = s(100))
        assertEquals(HomeStandbyCodeEntryStyle.HIDDEN, state.codeEntryStyle(atMillis = s(300)))
        assertEquals(0L, state.elapsedMillis(atMillis = s(300)))
        assertNull(state.listeningStartedAtMillis)
    }

    @Test
    fun aClockReadingBeforeTheStartNeverYieldsNegativeElapsedTime() {
        val state = HomeStandbyState().update(isEnabled = true, hasJoinableCandidates = false, nowMillis = s(100))
        assertEquals(0L, state.elapsedMillis(atMillis = s(90)))
        assertEquals(HomeStandbyCodeEntryStyle.COMPACT, state.codeEntryStyle(atMillis = s(90)))
    }
}
