package org.levarac.beid.shared.sensing

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The times in SensingArrivalTests and SensingGravityFieldTests, in milliseconds since admission. */
class SensingArrivalTest {
    @Test fun earlyLateMissingAndUnstoredRecords() {
        val early = SensingArrival(0.0)
        assertEquals(ArrivalStage.LOOKING, early.advance(3_000, false))
        early.createRecord(4_000)
        early.acknowledge()
        assertFalse(early.acknowledged)
        assertEquals(ArrivalStage.CREATED, early.advance(29_900, true))
        assertEquals(ArrivalStage.FINISHED, early.advance(30_000, true))
        early.acknowledge()
        assertTrue(early.acknowledged)
        assertEquals(ArrivalStage.FINISHED, early.advance(5_000, true))

        val late = SensingArrival(0.0)
        assertEquals(ArrivalStage.LOOKING, late.advance(59_900, false))
        assertEquals(ArrivalStage.NOBODY_YET, late.advance(60_000, false))
        late.createRecord(74_000)
        late.createRecord(80_000)
        assertEquals(ArrivalStage.CREATED, late.advance(81_900, true))
        assertEquals(ArrivalStage.FINISHED, late.advance(82_000, true))

        val failed = SensingArrival(0.0)
        failed.createRecord(4_000)
        assertEquals(ArrivalStage.LOOKING, failed.advance(61_000, false))
        assertEquals(ArrivalStage.FINISHED, failed.advance(62_000, true))
        assertEquals(ArrivalStage.NOBODY_YET, SensingArrival(0.0).advance(3_600_000, false))
    }

    private fun heard(vararg seconds: Int) = SensingArrival(0.0).apply {
        seconds.forEach { hear(0, it * 1_000L) }
    }

    @Test fun pullsOnlyAfterTwoSecondsAndReleasesBriefVisitsInOrder() {
        val stayed = heard(1, 2, 3)
        assertTrue(stayed.frame(2_900, false).dots.isEmpty())
        val moving = stayed.frame(3_100, false).dots.single()
        assertTrue(moving.radius > 0.28)
        assertTrue(moving.angle != stayed.frame(3_200, false).dots.single().angle)
        val brief = heard(3).apply { hear(1, 4_000) }
        assertEquals(2, brief.frame(11_900, false).drifters.size)
        assertEquals(1, brief.frame(12_500, false).dots.size)
        assertEquals(listOf(true, true), brief.frame(20_000, false).dots.map { it.hollow })
        assertEquals(listOf(1), heard(9, 10, 11, 12).frame(15_000, false).dots.map { it.ring })
    }

    @Test fun threeRingsWithLinksOnlyBetweenAdjacentFilledDots() {
        fun settled(vararg times: Int) = heard(*times).apply { createRecord(4_000); advance(30_000, true) }.frame(30_000, false)
        val all = settled(*(1..29).toList().toIntArray())
        assertEquals(3, all.rings.size)
        assertEquals(listOf(null, 0, 1), all.dots.map { it.previous })
        listOf(0.28, 0.382, 0.484).forEachIndexed { i, radius -> assertEquals(radius, all.dots[i].radius, 0.001) }
        val missing = settled(5, 8, 21, 23)
        assertEquals(listOf(0, 2), missing.dots.map { it.ring })
        assertEquals(listOf(null, null), missing.dots.map { it.previous })
        assertEquals(listOf(false, true), settled(1, 4, 25).dots.map { it.hollow })
        assertEquals(listOf(false, false), settled(1, 4, 19).dots.map { it.hollow })
    }

    @Test fun settlingCutsOffNewVisitsAndStopNeverOpensAFutureRing() {
        val a = heard(21).apply {
            createRecord(21_000)
            hear(0, 26_900)
            hear(1, 26_000)
            hear(2, 28_000)
            advance(30_000, true)
        }
        val frozen = a.frame(30_000, false)
        assertEquals(listOf(false, true), frozen.dots.map { it.hollow })
        assertTrue(frozen.drifters.isEmpty())
        assertEquals(frozen, a.frame(300_000, false))
        for (stop in listOf(0L, 9_999L, 10_000L, 19_999L, 20_000L)) {
            val session = SensingArrival(0.0).apply { hear(0, stop) }
            val picture = session.frame(stop, false, stopping = true)
            assertEquals((stop / 10_000).toInt(), picture.dots.single().ring)
            assertEquals(picture.dots.single().ring + 1, picture.rings.size)
        }
    }

    @Test fun closedRingAndReducedMotionAreStillAndThePictureIsBounded() {
        val a = heard(*(1..19).toList().toIntArray())
        val before = a.frame(16_000, false).dots
        val after = a.frame(18_000, false).dots
        assertEquals(before.first(), after.first())
        assertTrue(before.last().angle != after.last().angle)
        assertEquals(a.frame(3_100, true).dots.first().angle, a.frame(19_000, true).dots.last().angle)
        val crowd = SensingArrival(0.0)
        repeat(30) { crowd.hear(it, 0) }
        val frame = crowd.frame(60_000, true)
        assertEquals(5, frame.rings.size)
        assertEquals(24, frame.dots.size)
        for (dot in frame.dots) assertEquals(0.28, hypot(dot.x, dot.y), 0.001)
    }

    @Test fun spacedLandingsOnEveryRingEvenWithDifferentDepartureTimes() {
        val arrival = SensingArrival(0.34)
        repeat(24) { slot ->
            // The first pair leaves 1.745 s apart, almost exactly one slot stride at the old relative speed.
            val offset = if (slot == 1) 1_745L else slot * 235L
            arrival.hear(slot, offset)
            if (slot % 4 != 3) {
                arrival.hear(slot, offset + 2_000)
                for (i in 1..4) arrival.hear(slot, 10_000L * i + offset)
            } else {
                arrival.hear(slot, 40_000L + offset)
            }
        }
        arrival.createRecord(48_000)
        arrival.advance(48_000, true)
        arrival.advance(56_000, true)
        val frame = arrival.frame(56_000, false)
        assertEquals(5, frame.rings.size)
        assertEquals(12, frame.dots.count { it.hollow })
        assertEquals(72, frame.dots.count { it.previous != null })
        for ((i, count) in listOf(24, 18, 18, 18, 24).withIndex()) {
            val dots = frame.dots.filter { it.ring == i }
            assertEquals(count, dots.size)
            for ((index, dot) in dots.withIndex()) {
                for (other in dots.take(index)) {
                    val distance = 196 * hypot(dot.x - other.x, dot.y - other.y)
                    assertTrue(distance > 10, "ring $i, centres $distance apart")
                }
            }
        }
    }

    @Test fun continuousForwardSpiralFromTheRimAndFromThePreviousDot() {
        val arrival = heard(1, 3, 11)
        val rim = arrival.frame(2_999, false).drifters.single()
        val departing = arrival.frame(3_000, false).dots.single()
        assertEquals(rim.angle, departing.angle, 0.001)
        assertEquals(rim.radius, departing.radius, 0.001)
        val second = arrival.frame(11_000, false).dots
        assertEquals(second.first().angle, second.last().angle, 0.0001)
        assertEquals(second.first().radius, second.last().radius, 0.0001)
        for ((i, born) in listOf(3_000L, 11_000L).withIndex()) {
            var previous = arrival.frame(born, false).dots[i]
            for (tick in 1..320) {
                val current = arrival.frame(born + tick * 1_000L / 60, false).dots[i]
                val delta = current.angle - previous.angle
                val forward = atan2(sin(delta), cos(delta))
                assertTrue(forward in -0.000001..0.10, "ring $i step $tick turned $forward")
                assertTrue(previous.radius - current.radius <= forward * previous.radius + 0.0001)
                previous = current
            }
            assertEquals(if (i == 0) 0.28 else 0.382, previous.radius, 0.0001)
        }
        assertEquals(arrival.frame(16_000, false).dots.first(), arrival.frame(18_000, false).dots.first())
    }

    @Test fun settlingDoesNotRescheduleDotsAlreadyInFlight() {
        val arrival = heard(24, 26).apply {
            hear(1, 24_000)
            hear(1, 26_000)
            createRecord(4_000)
            advance(4_000, true)
        }
        val before = arrival.frame(27_000, false).dots
        val after = arrival.frame(27_001, false).dots
        assertEquals(2, before.size)
        for (index in before.indices) {
            assertEquals(before[index].angle, after[index].angle, 0.01)
            assertEquals(before[index].radius, after[index].radius, 0.001)
        }
    }

    private fun delayedSave(storedAtCreation: Boolean): SensingArrival = heard(1, 4).apply {
        createRecord(4_000)
        advance(4_000, storedAtCreation)
        hear(1, 44_000)
        hear(1, 46_000)
        hear(2, 97_500)
        hear(2, 99_500)
    }

    @Test fun lateSuccessfulWriteKeepsEvenTheMostRecentVisit() {
        val arrival = delayedSave(false)
        val live = arrival.frame(99_900, false)
        assertEquals(5, live.rings.size)
        assertEquals(listOf(0, 4, 4), live.dots.map { it.ring })
        assertEquals(ArrivalStage.FINISHED, arrival.advance(100_000, true))
        val saved = arrival.frame(100_000, false)
        assertEquals(5, saved.rings.size)
        assertEquals(listOf(0, 4, 4), saved.dots.map { it.ring })
        assertEquals(0.0, saved.motion)
        assertEquals(saved, arrival.frame(120_000, false, stopping = true))
    }

    @Test fun stopRecoveringAFailedWriteKeepsTheVisibleRingsAndDots() {
        val stopped = delayedSave(false).frame(100_000, false, stopping = true)
        assertEquals(5, stopped.rings.size)
        assertEquals(listOf(0, 4, 4), stopped.dots.map { it.ring })
        assertEquals(0.0, stopped.motion)
    }

    @Test fun delayedEvaluationOfAnAlreadyStoredRecordKeepsTheScheduledPicture() {
        val arrival = delayedSave(true)
        val scheduled = arrival.frame(30_000, false)
        assertEquals(3, scheduled.rings.size)
        assertEquals(listOf(0), scheduled.dots.map { it.ring })
        assertEquals(scheduled, arrival.frame(100_000, false, stopping = true))
        assertEquals(ArrivalStage.FINISHED, arrival.advance(100_000, true))
        assertEquals(scheduled, arrival.frame(100_000, false))
    }

    private fun continuousVisits() = SensingArrival(0.34).apply {
        repeat(24) { slot ->
            hear(slot, slot * 100L)
            hear(slot, 2_000L + slot * 100L)
            for (i in 1..4) hear(slot, i * 10_000L)
        }
    }

    private fun assertShortLinks(frame: ArrivalFrame, links: Int, still: Boolean = false) {
        assertEquals(links, frame.dots.count { it.previous != null })
        for (dot in frame.dots) {
            val inner = frame.dots[dot.previous ?: continue]
            val delta = dot.angle - inner.angle
            val angle = abs(atan2(sin(delta), cos(delta)))
            assertTrue(angle <= 0.5, "ring ${dot.ring} link turns $angle radians")
            if (still) assertEquals(0.0, angle)
        }
    }

    @Test fun stopAroundEachBoundaryKeepsLinksPointingOutwards() {
        val arrival = continuousVisits()
        for (boundary in 1..4) {
            for (offset in listOf(-100, 0, 100)) {
                val at = boundary * 10_000L + offset
                val links = 24 * (if (offset < 0) boundary - 1 else boundary)
                assertShortLinks(arrival.frame(at, false, stopping = true), links)
                assertShortLinks(arrival.frame(at, true, stopping = true), links, still = true)
            }
        }
    }

    @Test fun partialAndLastRingsKeepShortLinksAtRest() {
        for ((end, links) in listOf(30_000L to 48, 33_100L to 72, 56_000L to 96)) {
            val arrival = continuousVisits()
            arrival.createRecord(end - 8_000)
            arrival.advance(end - 8_000, true)
            arrival.advance(end, true)
            assertShortLinks(arrival.frame(end, false), links)
        }
    }

    @Test fun lateWriteKeepsShortLinksEvenAfterSeveralTurnsOfTheLastRing() {
        val arrival = continuousVisits()
        arrival.createRecord(4_000)
        arrival.advance(4_000, false)
        assertShortLinks(arrival.frame(120_000, false, stopping = true), 96)
        arrival.advance(120_000, true)
        assertShortLinks(arrival.frame(120_000, false), 96)
    }

    @Test fun forwardMotionStaysBoundedThroughTheLastThreeSeconds() {
        for (end in listOf(30_000L, 33_100L, 56_000L)) {
            val arrival = continuousVisits()
            arrival.createRecord(end - 8_000)
            arrival.advance(end - 8_000, true)
            var previous = arrival.frame(end - 8_000, false)
            for (tick in 1..480) {
                val now = end - 8_000 + tick * 1_000L / 60
                val frame = arrival.frame(now, false)
                for ((i, dot) in previous.dots.withIndex()) {
                    val step = frame.dots[i].angle - dot.angle
                    assertTrue(step in -0.000001..0.10, "ring ${dot.ring} turned $step at $now")
                }
                previous = frame
            }
            assertEquals(0.0, previous.motion)
        }
    }
}
