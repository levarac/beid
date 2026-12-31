package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.levarac.beid.shared.report.ClosedUnsignedWindow
import org.levarac.beid.shared.report.decodeClosedUnsignedWindow
import org.levarac.beid.shared.report.encodeClosedUnsignedWindow

/**
 * The windows that have closed and have no signature yet, one file for each
 * (beid#1150). What a file contains is decided in `shared`. This class only
 * replaces files atomically.
 *
 * One file per window, so that a damaged file costs that window alone. It is
 * set aside under another name and the others stay readable.
 *
 * Not synchronized: only `WindowObservationAccumulator` uses it, under its
 * own monitor.
 */
internal class ClosedUnsignedWindowStore(private val directory: File) {
    /** Returns only after the window is on the disk, because the caller then drops the other copy. */
    fun persist(window: ClosedUnsignedWindow) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create the closed-window directory")
        }
        DurableFiles.replace(
            target = fileFor(window.draft.windowId),
            bytes = encodeClosedUnsignedWindow(window).toByteArray(StandardCharsets.UTF_8),
            // The same for every window, so that the leftovers of all of them are found.
            temporaryPrefix = "window-",
        )
    }

    /** `null` when there is no such window, or when its file is damaged and was therefore set aside. */
    fun load(windowId: String): ClosedUnsignedWindow? {
        val file = fileFor(windowId)
        if (!file.exists()) return null
        val window = decodeClosedUnsignedWindow(file.readText(StandardCharsets.UTF_8))
        if (window == null || window.draft.windowId != windowId) {
            CorruptSnapshotQuarantine.quarantine(file)
            return null
        }
        return window
    }

    /** Every readable window, the one that closed first at the front. */
    fun loadAll(onReadFailure: (IOException) -> Unit = { throw it }): List<ClosedUnsignedWindow> {
        val files = directory.listFiles() ?: run {
            if (Files.notExists(directory.toPath())) return emptyList()
            throw IOException("Unable to list closed windows")
        }
        return files
            .filter { it.isFile && it.name.endsWith(SUFFIX) }
            .mapNotNull { file ->
                try {
                    load(file.name.removeSuffix(SUFFIX))
                } catch (error: IOException) {
                    // Leave the file in place for the next pass.
                    onReadFailure(error)
                    null
                }
            }
            .sortedWith(compareBy({ it.observedAtEpochSeconds }, { it.draft.windowId }))
    }

    fun remove(windowId: String) {
        val file = fileFor(windowId)
        if (file.exists() && !file.delete() && file.exists()) {
            throw IOException("Unable to remove a closed window")
        }
    }

    private fun fileFor(windowId: String): File = File(directory, "$windowId$SUFFIX")

    companion object {
        private const val SUFFIX = ".snapshot"

        /** Excluded from backups in `backup_rules.xml` and `data_extraction_rules.xml`. */
        fun defaultDirectory(filesDir: File): File = File(filesDir, "closed-unsigned-windows-v1")
    }
}
