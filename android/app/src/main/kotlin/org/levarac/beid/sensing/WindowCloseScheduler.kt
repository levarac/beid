package org.levarac.beid.sensing

import android.os.Handler
import android.os.Looper

/**
 * Runs the task that closes a window whose five minutes are over (beid#1121).
 *
 * It has the shape of [WindowObservationSubmissionDrain.RetryScheduler] and is
 * a type of its own on purpose. The app's retry scheduler runs its tasks on a
 * background thread, and windows are opened and closed on the main thread.
 */
internal fun interface WindowCloseScheduler {
    /** Runs [task] once after [delayMillis]. Calling the returned function cancels it. */
    fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit
}

/** Runs the task on the main thread, where Barnard's detections arrive too. */
internal class MainThreadWindowCloseScheduler : WindowCloseScheduler {
    /** Created at the first window, so that building the process-wide owner needs no Looper. */
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
        val runnable = Runnable { task() }
        handler.postDelayed(runnable, delayMillis)
        return { handler.removeCallbacks(runnable) }
    }
}
