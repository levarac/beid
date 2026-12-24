package org.levarac.beid.persistence

import java.io.File

/** Runs [block] with [sync] in place of the writing of a folder to the storage. */
internal inline fun <T> withFolderSync(noinline sync: (File) -> Unit, block: () -> T): T {
    val original = DurableFiles.syncDirectory
    DurableFiles.syncDirectory = sync
    try {
        return block()
    } finally {
        DurableFiles.syncDirectory = original
    }
}
