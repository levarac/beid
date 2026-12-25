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
    private var clockSetByMillis = 0L
    private var sleptMillis = 0L
    private val clock = VenueClock(
        wallMillis = { scope.testScheduler.currentTime + sleptMillis + clockSetByMillis },
        sinceBootMillis = { scope.testScheduler.currentTime + sleptMillis },
    )
    private val timer = VenueExpiryTimer(scope, clock)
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
        clockSetByMillis = 1_000_000
        timer.schedule(1_000) { runs += "now" }
        scope.runCurrent()
        timer.schedule(999) { runs += "before" }
        scope.runCurrent()

        assertEquals(listOf("now", "before"), runs)
        assertEquals(0, scope.testScheduler.currentTime)
    }

    /** The delay does not count the time that the phone sleeps. Both clocks do. */
    @Test
    fun aPhoneThatSleepsPastTheStopTimeRunsTheTaskWhenItWakes() {
        timer.schedule(300) { runs += "stop" }
        pass(10_000)

        sleptMillis = 3_600_000
        pass(1_000)

        assertEquals(listOf("stop"), runs)
    }

    @Test
    fun aPhoneThatSleepsBeforeTheStopTimeKeepsWaitingForIt() {
        timer.schedule(300) { runs += "stop" }
        pass(10_000)

        sleptMillis = 200_000
        pass(89_999)
        assertEquals(emptyList(), runs)
        pass(1)

        assertEquals(listOf("stop"), runs)
    }

    @Test
    fun aClockThatIsSetRunsTheTaskOnceWithinASecond() {
        for (setBy in listOf(-600_000L, -1_000L, 1_000L, 3_600_000L)) {
            runs.clear()
            clockSetByMillis = 0
            timer.schedule(clock.nowSeconds() + 300) { runs += "changed" }
            pass(10_000)
            assertEquals(emptyList(), runs)

            clockSetByMillis = setBy
            pass(1_000)
            assertEquals(listOf("changed"), runs, "$setBy")
            pass(4_000_000)
            assertEquals(listOf("changed"), runs, "$setBy")
        }
    }

    @Test
    fun correctionsOfLessThanASecondDoNotRunTheTask() {
        for (setBy in listOf(-999L, 999L)) {
            runs.clear()
            clockSetByMillis = 0
            timer.schedule(clock.nowSeconds() + 300) { runs += "stop" }

            clockSetByMillis = setBy
            pass(290_000)

            assertEquals(emptyList(), runs, "$setBy")
        }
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
        val immediate = VenueExpiryTimer(CoroutineScope(UnconfinedTestDispatcher(scope.testScheduler)), clock)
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
