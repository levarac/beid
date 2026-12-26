package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowSaveTallyTest {
    @Test
    fun aRetryOrAnotherWriteForOneWindowCannotCountItTwice() {
        val tally = WindowSaveTally()
        assertEquals(0, tally.savedCount)
        assertEquals(0, tally.failedCount)
        repeat(2) { tally.record("first", saved = false) }
        assertEquals(1, tally.failedCount)
        tally.record("second", saved = false)
        tally.record("first", saved = true)
        tally.record("first", saved = false)
        assertEquals(1, tally.savedCount)
        assertEquals(1, tally.failedCount)
        assertEquals("first", tally.savedAt(0))
        assertEquals("second", tally.failedAt(0))
    }
}
