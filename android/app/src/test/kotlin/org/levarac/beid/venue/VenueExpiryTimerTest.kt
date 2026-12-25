package org.levarac.beid.venue

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class VenueExpiryTimerTest {
    private val scope = TestScope(StandardTestDispatcher())
    private var clockOffsetSeconds = 0L
    private val timer = VenueExpiryTimer(scope) { scope.testScheduler.currentTime / 1_000 + clockOffsetSeconds }
    private val runs = mutableListOf<String>()

    @Test
    fun runsTheTaskOnceAtTheStopTimeAndNotBefore() {
        timer.schedule(300) { runs += "stop" }

        pass(299_999)
        assertEquals(emptyList(), runs)
        pass(1)
        assertEquals(listOf("stop"), runs)
        pass(600_000)
        assertEquals(listOf("stop"), runs)
    }

    @Test
    fun aStopTimeThatHasComeRunsWithoutWaiting() {
        clockOffsetSeconds = 1_000
        timer.schedule(1_000) { runs += "now" }
        scope.runCurrent()
        timer.schedule(999) { runs += "before" }
        scope.runCurrent()

        assertEquals(listOf("now", "before"), runs)
        assertEquals(0, scope.testScheduler.currentTime)
    }

    /** Also what a sleeping phone looks like: its clock moves on and the delay does not. */
    @Test
    fun aClockThatJumpsPastTheStopTimeRunsTheTaskAtTheNextCheck() {
        timer.schedule(300) { runs += "stop" }
        pass(10_000)

        clockOffsetSeconds = 3_600
        pass(1_000)

        assertEquals(listOf("stop"), runs)
    }

    @Test
    fun cancelAndANewScheduleDropTheWaitingTask() {
        timer.schedule(300) { runs += "replaced" }
        timer.schedule(400) { runs += "kept" }
        pass(500_000)
        timer.schedule(600) { runs += "cancelled" }
        timer.cancel()
        pass(500_000)

        assertEquals(listOf("kept"), runs)
    }

    /** The main dispatcher can run the task inside schedule(), as the unconfined one does here. */
    @Test
    fun aTaskScheduledByTheTaskItselfCanBeCancelled() {
        val immediate = VenueExpiryTimer(CoroutineScope(UnconfinedTestDispatcher(scope.testScheduler))) {
            scope.testScheduler.currentTime / 1_000
        }
        immediate.schedule(0) {
            runs += "first"
            immediate.schedule(300) { runs += "second" }
        }
        immediate.cancel()
        pass(500_000)

        assertEquals(listOf("first"), runs)
    }

    private fun pass(millis: Long) {
        scope.advanceTimeBy(millis)
        scope.runCurrent()
    }
}
