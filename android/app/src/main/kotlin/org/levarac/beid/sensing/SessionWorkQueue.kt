package org.levarac.beid.sensing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * A process-owned FIFO. Only replacing the tail takes the lock. A suspended
 * predecessor keeps its place without occupying the worker or the caller.
 */
internal class SessionWorkQueue {
    private val scope = CoroutineScope(SupervisorJob())
    private var tail: Job? = null

    fun submit(dispatcher: CoroutineDispatcher, action: suspend () -> Unit): Job {
        val job = synchronized(this) {
            val previous = tail
            scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                previous?.join()
                action()
            }.also { tail = it }
        }
        job.start()
        return job
    }
}
