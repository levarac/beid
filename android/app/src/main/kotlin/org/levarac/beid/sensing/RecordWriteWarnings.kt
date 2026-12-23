package org.levarac.beid.sensing

import android.util.Log
import java.io.IOException

/** The record files a recording writes, as named in the system log. */
internal enum class RecordWriteKind(val label: String) {
    EVENT_RECORD("event_record"),
    WINDOW_DRAFT("window_draft"),
    WINDOW_LEDGER("window_ledger"),
    SIGNED_OBSERVATION("signed_observation"),
    SUBMISSION_RECORD("submission_record"),
    CLOSED_WINDOW("closed_window"),
}

/**
 * Logs the first failed write of each kind in a session and stays quiet about
 * the later ones (beid#1114). Not thread-safe: each owner calls it under its
 * own monitor.
 */
internal class RecordWriteWarnings {
    private val warned = mutableSetOf<RecordWriteKind>()

    fun beginSession() = warned.clear()

    fun warn(kind: RecordWriteKind, error: IOException) {
        if (!warned.add(kind)) return
        try {
            // The message of a file exception holds paths with window ids, so
            // only its type is logged.
            Log.w("BeidRecordWrites", "write_failed kind=${kind.label} type=${error.javaClass.simpleName}")
        } catch (_: RuntimeException) {
            // android.util.Log is unavailable in plain JVM tests.
        }
    }
}
