package org.levarac.beid.sensing

import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.SessionCheckpoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SessionCheckpointWriterTest {
    @Test
    fun backgroundAggregationDoesNotHoldTheSharedStorageLock() = aggregationLeavesStorageFree(background = true)

    @Test
    fun boundaryAggregationDoesNotHoldTheSharedStorageLock() = aggregationLeavesStorageFree(background = false)

    @Test
    fun boundaryFlushSupersedesAnOlderCheckpointStillBeingMaterialized() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val writes = java.util.Collections.synchronizedList(mutableListOf<SessionCheckpoint>())
        val runtime = AggregationRuntime()
        runtime.recordObservation(7, "peer", "device")
        val old = SessionCheckpoint(UUID(0, 1), "event", 7, 7, runtime.snapshotAggregate()())
        val latest = old.copy(eninEnd = 9)
        val writer = SessionCheckpointWriter(backgroundScope, StandardTestDispatcher(testScheduler),
            { writes += it }, { throw it })
        val boundary = Executors.newSingleThreadExecutor()
        try {
            writer.schedule {
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS))
                old
            }
            runCurrent()
            advanceTimeBy(1_000)
            val background = worker.submit { testScheduler.runCurrent() }
            assertTrue(entered.await(30, TimeUnit.SECONDS))
            boundary.submit { writer.flush { latest } }.get(2, TimeUnit.SECONDS)
            release.countDown()
            background.get(30, TimeUnit.SECONDS)
            assertEquals(listOf(latest), writes.toList(), "old work must not recreate finalized checkpoint input")
        } finally {
            release.countDown()
            worker.shutdown()
            worker.awaitTermination(30, TimeUnit.SECONDS)
            boundary.shutdown()
            boundary.awaitTermination(30, TimeUnit.SECONDS)
            writer.close()
        }
    }

    // beid#1164: a failed save is tried again without a new detection.

    @Test
    fun aFailedSaveIsTriedAgainTenSecondsAfterEachFailureWithTheNewestState() = runTest {
        val storage = Storage(this)
        val writer = storage.writer()
        writer.schedule { checkpoint(7) }
        runCurrent()
        pass(1_000)
        assertEquals(listOf(1_000L to 7L), storage.attempts)
        pass(9_999)
        assertEquals(1, storage.attempts.size)
        pass(1)
        assertEquals(listOf(1_000L to 7L, 11_000L to 7L), storage.attempts)

        // A new detection still saves after one second. Its failure starts the ten seconds again.
        writer.schedule { checkpoint(8) }
        pass(1_000)
        storage.fails = false
        pass(9_999)
        assertEquals(listOf(12_000L to 8L), storage.attempts.drop(2))
        pass(1)
        assertEquals(listOf(12_000L to 8L, 22_000L to 8L), storage.attempts.drop(2))

        pass(60_000)
        assertEquals(4, storage.attempts.size, "nothing is planned after a save that succeeded")
        writer.close()
    }

    @Test
    fun aSaveThatSucceedsCancelsTheRetry() = runTest {
        val storage = Storage(this)
        val writer = storage.writer()
        writer.schedule { checkpoint(7) }
        runCurrent()
        pass(1_000)
        storage.fails = false
        writer.schedule { checkpoint(8) }
        pass(60_000)
        assertEquals(listOf(1_000L to 7L, 2_000L to 8L), storage.attempts)
        writer.close()
    }

    @Test
    fun aRetryLeavesTheSaveOfANewDetectionInPlace() = runTest {
        val storage = Storage(this)
        val writer = storage.writer()
        writer.schedule { checkpoint(7) }
        runCurrent()
        pass(1_000)
        pass(9_500)
        writer.schedule { checkpoint(8) }
        pass(500)
        assertEquals(listOf(1_000L to 7L, 11_000L to 8L), storage.attempts, "the retry already has the newest state")
        storage.fails = false
        pass(60_000)
        assertEquals(listOf(1_000L to 7L, 11_000L to 8L, 11_500L to 8L), storage.attempts)
        writer.close()
    }

    @Test
    fun aCancelledSaveWritesNothingAndIsNotAFailure() = runTest {
        val scope = CoroutineScope(Job())
        val saved = mutableListOf<SessionCheckpoint>()
        val failures = mutableListOf<Exception>()
        val writer = SessionCheckpointWriter(
            scope, StandardTestDispatcher(testScheduler), persist = { saved += it }, onFailure = { failures += it },
        )
        writer.schedule {
            scope.cancel()
            checkpoint(7)
        }
        runCurrent()
        pass(60_000)
        assertEquals(emptyList(), saved)
        assertEquals(emptyList(), failures)
        writer.close()
    }

    @Test
    fun aFailedFlushInTheBackgroundIsTriedAgainToo() = runTest {
        val storage = Storage(this)
        val writer = storage.writer()
        writer.schedule { checkpoint(7) }
        assertFailsWith<IOException> { writer.flush { checkpoint(8) } }
        storage.fails = false
        pass(60_000)
        assertEquals(listOf(0L to 8L, 10_000L to 8L), storage.attempts)
        writer.close()
    }

    @Test
    fun nothingIsTriedAgainAfterTheRecordingEnded() = runTest {
        val storage = Storage(this)
        val writer = storage.writer()
        writer.schedule { checkpoint(7) }
        runCurrent()
        pass(1_000)
        writer.recordingEnded()
        assertFailsWith<IOException> { writer.flush { checkpoint(8) } }
        pass(60_000)
        assertEquals(listOf(1_000L to 7L, 1_000L to 8L), storage.attempts)
        writer.close()
    }

    /** The time of every attempt and the last window of the state it tried to save. */
    private class Storage(private val scope: TestScope) {
        var fails = true
        val attempts = mutableListOf<Pair<Long, Long>>()

        fun writer() = SessionCheckpointWriter(
            scope.backgroundScope,
            StandardTestDispatcher(scope.testScheduler),
            persist = {
                attempts += scope.testScheduler.currentTime to it.eninEnd
                if (fails) throw IOException("no space left on device")
            },
            onFailure = {},
        )
    }

    private fun TestScope.pass(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun checkpoint(eninEnd: Long): SessionCheckpoint {
        val runtime = AggregationRuntime()
        runtime.recordObservation(7, "peer", "device")
        return SessionCheckpoint(UUID(0, 1), "event", 7, eninEnd, runtime.snapshotAggregate()())
    }

    private fun aggregationLeavesStorageFree(background: Boolean) = runTest {
        val serialization = SessionCheckpointSerialization()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val acquired = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val detector = Executors.newSingleThreadExecutor()
        val runtime = AggregationRuntime()
        repeat(1_000) { runtime.recordObservation(7, "peer-$it", "device-$it") }
        val aggregate = runtime.snapshotAggregate()
        val writes = mutableListOf<SessionCheckpoint>()
        val writer = SessionCheckpointWriter(
            backgroundScope, StandardTestDispatcher(testScheduler), { writes += it }, { throw it }, serialization,
        )
        val snapshot = {
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS))
            SessionCheckpoint(UUID(0, 1), "event", 7, 7, aggregate())
        }
        try {
            val writing = if (background) {
                writer.schedule(snapshot)
                runCurrent()
                advanceTimeBy(1_000)
                worker.submit { testScheduler.runCurrent() }
            } else {
                worker.submit { writer.flush(snapshot) }
            }
            assertTrue(entered.await(30, TimeUnit.SECONDS), "aggregation must be in flight")
            val detection = detector.submit { serialization.serialized { acquired.countDown() } }
            assertTrue(acquired.await(2, TimeUnit.SECONDS), "detection must acquire storage while aggregation is paused")
            release.countDown()
            writing.get(30, TimeUnit.SECONDS)
            detection.get(30, TimeUnit.SECONDS)
            assertEquals(1_000, writes.single().aggregate.observationCount)
        } finally {
            release.countDown()
            worker.shutdown()
            detector.shutdown()
            check(worker.awaitTermination(30, TimeUnit.SECONDS))
            check(detector.awaitTermination(30, TimeUnit.SECONDS))
            writer.close()
        }
    }
}
