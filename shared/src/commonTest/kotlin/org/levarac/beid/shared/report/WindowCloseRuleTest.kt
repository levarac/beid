package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals

/** beid#1121. The window ends at [END], so it closes at `END + 30_000` when it was complete before that. */
class WindowCloseRuleTest {
    @Test
    fun aWindowClosesThirtySecondsAfterItsEndOrAfterTheDetectionThatCompletesItTooLate() {
        listOf(
            // completed at, closes at
            END - 240_000 to END + 30_000,
            END to END + 30_000,
            END + 29_999 to END + 30_000,
            // Exactly at the closing time is too late for it.
            END + 30_000 to END + 60_000,
            END + 30_001 to END + 60_001,
            END + 100_000 to END + 130_000,
        ).forEach { (completedAt, closesAt) ->
            assertEquals(1L, wait(completedAt, closesAt - 1), "completed at END + ${completedAt - END}")
            assertEquals(0L, wait(completedAt, closesAt), "completed at END + ${completedAt - END}")
            assertEquals(0L, wait(completedAt, closesAt + 1), "completed at END + ${completedAt - END}")
        }
    }

    @Test
    fun oneWaitIsNeverLongerThanThirtySeconds() {
        val completedAt = END - 240_000
        assertEquals(29_999L, wait(completedAt, END + 1))
        assertEquals(30_000L, wait(completedAt, END))
        assertEquals(30_000L, wait(completedAt, END - 1))
        assertEquals(30_000L, wait(completedAt, completedAt))
    }

    /** The clock was set back below the time at which a late detection completed the window. */
    @Test
    fun aClockSetBackDoesNotCloseTheWindowEarlier() {
        assertEquals(30_000L, wait(completedAt = END + 100_000, now = END + 40_000))
        assertEquals(1L, wait(completedAt = END + 100_000, now = END + 129_999))
    }

    private fun wait(completedAt: Long, now: Long): Long = windowCloseWaitMillis(END, completedAt, now)

    private companion object {
        const val END = 1_800_000_300_000L
    }
}
