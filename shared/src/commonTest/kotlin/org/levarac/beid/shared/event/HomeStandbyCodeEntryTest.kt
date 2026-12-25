package org.levarac.beid.shared.event

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Expected values are literals, so a changed production constant turns these red. */
class HomeStandbyCodeEntryTest {
    @Test
    fun intervalActionCoversEveryInputCombination() {
        val expected = listOf(
            // isListening, isEnabled, hasJoinableCandidates
            Triple(false, false, false) to "RESET",
            Triple(false, false, true) to "RESET",
            Triple(false, true, false) to "START",
            Triple(false, true, true) to "RESET",
            Triple(true, false, false) to "RESET",
            Triple(true, false, true) to "RESET",
            Triple(true, true, false) to "KEEP",
            Triple(true, true, true) to "RESET",
        )
        for ((input, action) in expected) {
            val (isListening, isEnabled, hasJoinableCandidates) = input
            assertEquals(
                action,
                homeStandbyIntervalAction(isListening, isEnabled, hasJoinableCandidates).name,
                "listening=$isListening enabled=$isEnabled joinable=$hasJoinableCandidates",
            )
        }
    }

    @Test
    fun codeEntryStyleTracksTheListeningInterval() {
        fun style(listening: Boolean, seconds: Double) =
            homeStandbyCodeEntryStyle(listening, seconds).name

        for (seconds in listOf(0.0, 29.0, 29.999, 29.999999999999996, 30.0, 31.0)) {
            assertEquals("HIDDEN", style(false, seconds))
            assertEquals(if (seconds < 30.0) "COMPACT" else "PRIMARY", style(true, seconds), "at $seconds s")
        }
    }

    @Test
    fun codeEntryIsOfferedFromExactlyThirtySeconds() {
        assertFalse(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 0.0))
        // The earlier 20-second rescue timing must not reach Home.
        assertFalse(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 20.0))
        assertFalse(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 29.0))
        // Android's last millisecond before the boundary.
        assertFalse(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 29.999))
        // The largest Double below 30.
        assertFalse(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 29.999999999999996))
        assertTrue(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 30.0))
        assertTrue(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 30.000000000000004))
        assertTrue(homeStandbyOffersCodeEntry(isListening = true, elapsedSeconds = 86_400.0))
    }

    @Test
    fun codeEntryIsNeverOfferedWithoutAListeningInterval() {
        for (elapsedSeconds in listOf(0.0, 29.0, 30.0, 300.0)) {
            assertFalse(homeStandbyOffersCodeEntry(isListening = false, elapsedSeconds = elapsedSeconds))
        }
    }
}
