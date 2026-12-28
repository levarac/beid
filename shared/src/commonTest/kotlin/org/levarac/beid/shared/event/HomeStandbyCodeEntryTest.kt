package org.levarac.beid.shared.event

import kotlin.test.Test
import kotlin.test.assertEquals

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

        val whileListening = listOf(
            0.0 to "COMPACT",
            // The earlier 20-second rescue timing must not reach Home.
            20.0 to "COMPACT",
            29.0 to "COMPACT",
            // Android's last millisecond before the boundary.
            29.999 to "COMPACT",
            // The largest Double below 30.
            29.999999999999996 to "COMPACT",
            30.0 to "PRIMARY",
            30.000000000000004 to "PRIMARY",
            31.0 to "PRIMARY",
            300.0 to "PRIMARY",
            86_400.0 to "PRIMARY",
        )
        for ((seconds, expected) in whileListening) {
            assertEquals(expected, style(true, seconds), "at $seconds s")
            assertEquals("HIDDEN", style(false, seconds), "without an interval, at $seconds s")
        }
    }
}
