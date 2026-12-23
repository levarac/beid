package org.levarac.beid.persistence

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
        val file = fileFor(window.draft.windowId)
        val temporary = File.createTempFile("${file.name}.", ".tmp", directory)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(encodeClosedUnsignedWindow(window).toByteArray(StandardCharsets.UTF_8))
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                throw IOException("Closed-window storage does not support atomic replacement", error)
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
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
    fun loadAll(): List<ClosedUnsignedWindow> =
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(SUFFIX) }
            .mapNotNull { load(it.name.removeSuffix(SUFFIX)) }
            .sortedWith(compareBy({ it.observedAtEpochSeconds }, { it.draft.windowId }))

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
