package org.levarac.beid.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * beid#1164: Android lets the app sync the folders its stores use, and the
 * folders above them. The unit tests cannot show this, because they run on
 * the file system of the computer.
 *
 * Needs no arguments. Every file has a random name of its own and is deleted
 * afterwards, so the data of the app stays as it is.
 */
@RunWith(AndroidJUnit4::class)
class DurableFilesInstrumentationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "durable-files-test-${UUID.randomUUID()}"
    private val newFolder = File(context.filesDir, name)

    @After
    fun deleteNewFolder() {
        newFolder.deleteRecursively()
    }

    @Test
    fun aFileInFilesDirIsSavedTwice() = saveTwice(File(context.filesDir, "$name.txt"))

    @Test
    fun aFileInNoBackupFilesDirIsSavedTwice() = saveTwice(File(context.noBackupFilesDir, "$name.txt"))

    @Test
    fun aFileInANewFolderIsSavedTwice() {
        assertTrue(newFolder.mkdir())
        saveTwice(File(newFolder, "$name.txt"))
    }

    private fun saveTwice(target: File) {
        val folder = requireNotNull(target.parentFile)
        try {
            // `replace` does this once per process, and the app may already have saved something in this one.
            DurableFiles.syncDirectory(requireNotNull(folder.parentFile))
            for (content in listOf("first", "second")) {
                DurableFiles.replace(target, content.encodeToByteArray())

                assertEquals(content, target.readText())
                val left = folder.list().orEmpty().filter { it.startsWith(name) }
                assertEquals("no temporary file may stay", listOf(target.name), left)
            }
        } finally {
            target.delete()
        }
    }
}
