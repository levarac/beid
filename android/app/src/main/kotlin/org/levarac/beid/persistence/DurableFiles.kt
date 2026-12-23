package org.levarac.beid.persistence

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * The file already has its new content, but its folder could not be written.
 * The save has failed all the same, because a power loss can still undo it.
 */
internal class FolderNotSyncedException(cause: IOException) :
    IOException("The folder of a replaced file could not be written", cause)

/** The one way in which the stores of this app replace a file (beid#1164). */
internal object DurableFiles {
    private const val TEMPORARY_SUFFIX = ".tmp"

    /** Writes a folder to the storage. Without it, a power loss can undo a rename. Only tests replace it. */
    @Volatile
    var syncDirectory: (File) -> Unit = this::fsync

    private val foldersOnStorage = ConcurrentHashMap<String, Boolean>()
    private val cleanedPlaces = ConcurrentHashMap<String, Boolean>()

    /**
     * Returns only when the content and the name of [target] and the folder
     * that holds it are on the storage. The caller creates that folder, one
     * level below a folder of the system. When only writing the folder fails, this throws
     * [FolderNotSyncedException], and [target] already has the new content.
     *
     * Several stores share one folder, so each place has a
     * [temporaryPrefix] of its own.
     */
    fun replace(
        target: File,
        bytes: ByteArray,
        temporaryPrefix: String = "${target.name}.",
        temporaryDirectory: File = parentOf(target),
    ) {
        val folder = parentOf(target)
        // Once for each folder and process, also when the folder is not new:
        // the process that created it may have ended before this. A failure
        // is not remembered, so the next save tries again.
        foldersOnStorage.computeIfAbsent(folder.canonicalPath) {
            syncDirectory(parentOf(folder))
            true
        }
        deleteLeftovers(temporaryDirectory, temporaryPrefix)
        val temporary = File.createTempFile(temporaryPrefix, TEMPORARY_SUFFIX, temporaryDirectory)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                throw IOException("The storage does not support atomic replacement", error)
            }
        } finally {
            temporary.delete()
        }
        try {
            syncDirectory(folder)
        } catch (error: IOException) {
            throw FolderNotSyncedException(error)
        }
    }

    /**
     * Deletes what an earlier process left behind. It runs once for each place
     * and process, before the first temporary file of this process exists
     * there, so it never deletes one that is being written. A second store on
     * the same file waits here until the first one is done.
     */
    private fun deleteLeftovers(directory: File, prefix: String) {
        cleanedPlaces.computeIfAbsent(File(directory.canonicalFile, prefix).path) {
            directory.listFiles().orEmpty()
                .filter { it.name.startsWith(prefix) && it.name.endsWith(TEMPORARY_SUFFIX) }
                .forEach { it.delete() }
            true
        }
    }

    private fun parentOf(file: File): File = requireNotNull(file.absoluteFile.parentFile)

    // FileChannel opens a folder on API 26 and later and in JVM tests; FileInputStream refuses one, and so does Robolectric's Os.open.
    private fun fsync(directory: File) {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}
