package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordingPeriodTest {
    @Test
    fun lastSecondAndEarlierQueuedSamplesBelongToTheSession() {
        val period = RecordingPeriod("aa", 100, 600)
        assertTrue(period.contains(600))
        assertFalse(period.hasEnded(600))
        assertTrue(period.hasEnded(601))
        assertFalse(period.contains(601))
        assertFalse(period.contains(99))
        assertTrue(period.contains(599))
        assertEquals(301L, period.refreshAt)
    }

    @Test
    fun onlyKnownContinuousCoverageExtendsTheSameSession() {
        val period = RecordingPeriod("aa", 100, 600)
        assertTrue(period.extending("0xAA", 601, 700).contains(650))
        assertTrue(period.extending("aa", 599, 700).contains(700))
        assertFalse(period.extending("aa", 602, 700).contains(650))
        assertFalse(period.extending("bb", 601, 700).contains(650))
        assertEquals(600L, period.extending("aa", 601, 599).validUntil)
        assertEquals(600L, period.extending("aa", 100, 500).validUntil)
    }

    @Test
    fun detectionExtremesAndDisplayPrecision() {
        val one = DetectionSpan(50.25, 50.25)
        assertEquals(0.0, one.last - one.first)
        val span = one.including(70.5).including(10.0).including(50.25)
        assertEquals(10.0, span.first)
        assertEquals(70.5, span.last)
        assertFalse(elapsedShowsHours(3599))
        assertTrue(elapsedShowsHours(3600))
        assertTrue(elapsedShowsHours(95126))
        assertFalse(recordingShowsDates(1.0, 1.0))
        assertTrue(recordingShowsDates(1.0, 82801.0))
    }
}
