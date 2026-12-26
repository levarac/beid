package org.levarac.beid.sensing

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.levarac.beid.persistence.SessionCheckpoint
import org.levarac.beid.persistence.StoreWriteSerialization

/**
 * Coalesces immutable prefixes; preparation is independent of session file commits.
 *
 * A save that failed is tried again after [RETRY_DELAY_MILLIS] with the newest
 * state, without waiting for a new detection (beid#1164).
 */
internal class SessionCheckpointWriter(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val persist: (SessionCheckpoint) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val serialization: SessionCheckpointSerialization = SessionCheckpointSerialization(),
    private val preparePersist: (SessionCheckpoint) -> (() -> Unit) = { checkpoint -> { persist(checkpoint) } },
) {
    private val pendingLock = Any()
    private var pending: (() -> SessionCheckpoint)? = null

    /** The newest state of the running recording, which a retry saves, or `null` when none runs. */
    private var latest: (() -> SessionCheckpoint)? = null

    /**
     * Counts the saves that have begun. A background save writes the file only
     * while it is the newest one, and only the newest one plans or cancels the
     * retry.
     */
    private var generation = 0L
    private var retryJob: Job? = null
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var recoveryJob: Job? = null
    private val job = scope.launch(dispatcher) {
        for (signal in signals) {
            delay(1_000)
            save { pending.also { pending = null } }
        }
    }

    /** Saves what [choose] returns under the lock, if anything. A cancelled job saves nothing and has not failed. */
    private suspend fun save(choose: () -> (() -> SessionCheckpoint)?) {
        val context = currentCoroutineContext()
        val (snapshot, version) = synchronized(pendingLock) {
            // Under the lock, because another save cancels a retry under it.
            context.ensureActive()
            val chosen = choose() ?: return
            chosen to ++generation
        }
        try {
            val commit = preparePersist(snapshot())
            backgroundTransaction {
                val isNewest = synchronized(pendingLock) {
                    context.ensureActive()
                    version == generation
                }
                if (isNewest) commit()
            }
            saveEnded(version, failed = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onFailure(error)
            saveEnded(version, failed = true)
        }
    }

    private fun saveEnded(version: Long, failed: Boolean) {
        synchronized(pendingLock) {
            if (version != generation) return
            retryJob?.cancel()
            retryJob = if (failed && latest != null) launchRetry() else null
        }
    }

    /** Leaves [pending] alone: the save of a newer detection still comes after its one second. */
    private fun launchRetry(): Job = scope.launch(dispatcher) {
        delay(RETRY_DELAY_MILLIS)
        save { latest }
    }

    fun schedule(snapshot: () -> SessionCheckpoint) {
        synchronized(pendingLock) {
            pending = snapshot
            latest = snapshot
        }
        signals.trySend(Unit)
    }

    /** Does not depend on dispatching a coroutine while the main thread waits. */
    fun flush(snapshot: () -> SessionCheckpoint): SessionCheckpoint {
        val version = synchronized(pendingLock) {
            pending = null
            if (latest != null) latest = snapshot
            ++generation
        }
        try {
            val checkpoint = snapshot()
            val commit = preparePersist(checkpoint)
            serialized { commit() }
            saveEnded(version, failed = false)
            return checkpoint
        } catch (error: Exception) {
            saveEnded(version, failed = true)
            throw error
        }
    }

    /**
     * Ends the saves and retries of the current recording. Called before its
     * last [flush], which is then not tried again: a later write would bring
     * back a backup that the finished record has replaced.
     */
    fun recordingEnded() {
        synchronized(pendingLock) {
            generation++
            pending = null
            latest = null
            retryJob?.cancel()
            retryJob = null
        }
    }

    /** One foreground recovery at a time; no checkpoint/store work on the caller. */
    fun reconcile(action: suspend () -> Unit) {
        if (recoveryJob?.isActive == true) return
        recoveryJob = scope.launch(dispatcher) {
            coroutineContext.ensureActive()
            action()
        }
    }

    /** Recovery prepares without a lock and uses serialized only for reads and commits. */
    fun recover(action: () -> Unit) = action()

    /**
     * Boundary callers wait only for the transaction already running. Queued
     * background writes and recoveries must yield even if they requested the
     * lock first; simply releasing a monitor between sessions does not ensure this.
     * Reentrant so store adapters can join a file commit transaction.
     */
    fun <T> serialized(action: () -> T): T = serialization.serialized(action)

    private fun <T> backgroundTransaction(action: () -> T): T = serialization.backgroundTransaction(action)

    fun close() {
        job.cancel()
        recoveryJob?.cancel()
        // Only the in-flight transaction may delay disposal, never the backlog.
        serialized {
            recordingEnded()
            signals.cancel()
        }
    }

    private companion object {
        const val RETRY_DELAY_MILLIS = 10_000L
    }
}

/** Shared by every writer touching the same checkpoint directory in this process. */
internal class SessionCheckpointSerialization : StoreWriteSerialization {
    // One finalizer at a time even across Activity replacement. No window
    // admission waits here, and signing never holds the file lock.
    val finalizers = SessionWorkQueue()
    private val writeLock = ReentrantLock()
    private val boundaryWaiters = AtomicInteger()
    private val boundaryFinished = writeLock.newCondition()

    override fun <T> serialized(action: () -> T): T {
        boundaryWaiters.incrementAndGet()
        return writeLock.withLock {
            try {
                action()
            } finally {
                boundaryWaiters.decrementAndGet()
                boundaryFinished.signalAll()
            }
        }
    }

    fun <T> backgroundTransaction(action: () -> T): T = writeLock.withLock {
        while (boundaryWaiters.get() > 0) boundaryFinished.await()
        action()
    }

}
