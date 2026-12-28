package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.sensing.SessionWindowBarTone.CURRENT
import org.levarac.beid.shared.sensing.SessionWindowBarTone.EMPTY
import org.levarac.beid.shared.sensing.SessionWindowBarTone.HEARD

/** The cases of iOS `SensingWindowBarsTests`, except its texts and its demo clock. */
class SessionWindowBarsTest {
    /** A session in which each window of [counts] heard that many devices. */
    private fun session(vararg counts: Pair<Long, Int>): SessionAggregate {
        val input = createAggregationObservationInput()
        for ((window, count) in counts) {
            repeat(count) { assertTrue(addAggregationObservation(input, window, "peer-$it", null, false)) }
        }
        return aggregateObservationsForSession(input, windowsPerBand = 1)
    }

    private fun bars(aggregate: SessionAggregate?, current: Long?) = sessionWindowBars(aggregate, current, 300)

    private fun SessionWindowBars.list() = (0 until barCount).map { barAt(it)!! }
    private fun SessionWindowBars.counts() = list().map { it.peerCount }
    private fun SessionWindowBars.heights() = list().map { it.height }
    private fun SessionWindowBars.tones() = list().map { it.tone }
    private fun SessionWindowBars.spoken() = (0 until spokenWindowCount).map { spokenPeerCountAt(it) }

    @Test
    fun sixBarsEndAtTheCurrentWindow() {
        val bars = bars(session(95L to 1, 96L to 2, 97L to 3, 98L to 4, 99L to 5, 100L to 6), 100)
        assertEquals(listOf<Int?>(1, 2, 3, 4, 5, 6), bars.counts())
        assertEquals(listOf(16, 18, 20, 22, 24, 26), bars.heights())
        assertEquals(listOf(HEARD, HEARD, HEARD, HEARD, HEARD, CURRENT), bars.tones())
        assertEquals(listOf<Int?>(1, 2, 3, 4, 5, 6), bars.spoken())
        assertNull(bars.barAt(6))
        assertNull(bars.barAt(-1))
        assertNull(bars.spokenPeerCountAt(6))
    }

    @Test
    fun aWindowWithoutADetectionStaysAThinBar() {
        val bars = bars(session(96L to 2, 98L to 4), 100)
        assertEquals(listOf(null, 2, null, 4, null, null), bars.counts())
        assertEquals(listOf(4, 18, 4, 22, 4, 4), bars.heights())
        assertEquals(listOf(EMPTY, HEARD, EMPTY, HEARD, EMPTY, CURRENT), bars.tones())
        assertEquals(listOf<Int?>(2, 0, 4, 0, 0), bars.spoken())
    }

    @Test
    fun heightGrowsByTwoForEachDeviceUpToForty() {
        fun height(count: Int) = bars(session(100L to count), 100).barAt(5)!!.height
        assertEquals(16, height(1))
        assertEquals(18, height(2))
        assertEquals(20, height(3))
        assertEquals(38, height(12))
        assertEquals(40, height(13))
        assertEquals(40, height(14))
        assertEquals(40, height(100))
    }

    @Test
    fun theCurrentBarHasItsToneAtAnyCount() {
        for (count in listOf(0, 1, 20)) {
            assertEquals(CURRENT, bars(session(100L to count), 100).barAt(5)!!.tone, "count $count")
        }
    }

    @Test
    fun aSeventhWindowMovesTheBarsLeftAndDropsTheOldest() {
        val session = session(95L to 1, 96L to 2, 97L to 3, 98L to 4, 99L to 5, 100L to 6, 101L to 7)
        val bars = bars(session, 101)
        assertEquals(listOf<Int?>(2, 3, 4, 5, 6, 7), bars.counts())
        assertEquals(listOf<Int?>(2, 3, 4, 5, 6, 7), bars.spoken())
        assertEquals(28_800L, bars.oldestWindowStart)
    }

    @Test
    fun barsFromBeforeTheSessionAreNotSpoken() {
        val bars = bars(session(98L to 4), 100)
        assertEquals(listOf(null, null, null, 4, null, null), bars.counts())
        assertEquals(listOf<Int?>(4, 0, 0), bars.spoken())
        assertEquals(listOf<Int?>(3), bars(session(100L to 3), 100).spoken())
    }

    @Test
    fun aSessionSilentForLongerThanTheBarsSpeaksSixZeros() {
        val bars = bars(session(90L to 4), 100)
        assertEquals(listOf<Int?>(null, null, null, null, null, null), bars.counts())
        assertEquals(listOf<Int?>(0, 0, 0, 0, 0, 0), bars.spoken())
    }

    @Test
    fun withoutAWindowThereIsNothingToSpeakButTheCurrentBarStands() {
        for (aggregate in listOf(null, session())) {
            val bars = bars(aggregate, 100)
            assertEquals(listOf<Int?>(null, null, null, null, null, null), bars.counts())
            assertEquals(listOf(4, 4, 4, 4, 4, 4), bars.heights())
            assertEquals(listOf(EMPTY, EMPTY, EMPTY, EMPTY, EMPTY, CURRENT), bars.tones())
            assertEquals(28_500L, bars.oldestWindowStart)
            assertEquals(0, bars.spokenWindowCount)
        }
    }

    @Test
    fun aSavedRecordEndsAtItsLastObservedWindow() {
        val bars = bars(session(5L to 1, 7L to 3), null)
        assertEquals(listOf(null, null, null, 1, null, 3), bars.counts())
        assertEquals(listOf(EMPTY, EMPTY, EMPTY, HEARD, EMPTY, CURRENT), bars.tones())
        assertEquals(listOf<Int?>(1, 0, 3), bars.spoken())
        assertEquals(600L, bars.oldestWindowStart)
    }

    @Test
    fun aSavedRecordWithoutAWindowHasNoCurrentBarAndNoStart() {
        for (aggregate in listOf(null, session())) {
            val bars = bars(aggregate, null)
            assertEquals(listOf(4, 4, 4, 4, 4, 4), bars.heights())
            assertEquals(listOf(EMPTY, EMPTY, EMPTY, EMPTY, EMPTY, EMPTY), bars.tones())
            assertNull(bars.oldestWindowStart)
            assertEquals(0, bars.spokenWindowCount)
        }
    }

    @Test
    fun aClockBeforeTheFirstWindowSpeaksNothing() {
        val bars = bars(session(101L to 2), 100)
        assertEquals(listOf<Int?>(null, null, null, null, null, null), bars.counts())
        assertEquals(0, bars.spokenWindowCount)
    }

    @Test
    fun theOldestStartFollowsTheWindowLength() {
        assertEquals(5_700L, sessionWindowBars(null, 100, 60).oldestWindowStart)
    }
}
