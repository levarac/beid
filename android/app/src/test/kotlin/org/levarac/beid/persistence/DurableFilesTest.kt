package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.levarac.beid.sensing.AggregationRuntime
import org.levarac.beid.shared.report.confirmUnsentWindowLedgerPersistence
import org.levarac.beid.shared.report.createClosedUnsignedWindow
import org.levarac.beid.shared.report.createUnsentWindowLedger
import org.levarac.beid.shared.report.createWindowObservationDraft
import org.levarac.beid.shared.report.openUnsentWindow

/**
 * beid#1164: every store that replaces a file also writes its folder, and
 * removes what an earlier process left there. The eighth place, the signed
 * observation, is in `WindowWriteFailureTest`.
 */
class DurableFilesTest {
    private val root: File = Files.createTempDirectory("durable-files").toFile()

    /** Every call of [save] gives [file] another content. [leftover] is a temporary file of an earlier process. */
    private class Place(val file: File, val leftover: File, val save: () -> Unit) {
        val folder: File get() = file.parentFile
    }

    @Test
    fun theFolderIsWrittenAfterTheFileHasItsNewContent() = places().forEach { place ->
        place.save()
        val before = place.file.readText()
        val seen = mutableListOf<String>()

        withFolderSync({ folder -> if (folder == place.folder) seen += place.file.readText() }) { place.save() }

        assertNotEquals(before, place.file.readText(), place.file.name)
        assertEquals(listOf(place.file.readText()), seen, place.file.name)
    }

    @Test
    fun aFolderThatCannotBeWrittenFailsTheSaveAndTheNextSaveIsPossible() = places().forEach { place ->
        place.save()
        val before = place.file.readText()

        withFolderSync({ throw IOException("folder not written") }) {
            assertFailsWith<IOException>(place.file.name) { place.save() }
        }
        val renamed = place.file.readText()
        assertNotEquals(before, renamed, "the renamed file stays: ${place.file.name}")

        place.save()
        assertNotEquals(renamed, place.file.readText(), place.file.name)
    }

    /** These three write their whole list from memory. */
    @Test
    fun aRowWhoseFolderCannotBeWrittenIsKeptByTheNextChange() = listOf(records(), sigils(), links()).forEach { place ->
        withFolderSync({ if (it == place.folder) throw IOException("folder not written") }) {
            assertFailsWith<FolderNotSyncedException>(place.file.name) { place.save() }
        }

        place.save()

        val rows = Json.parseToJsonElement(place.file.readText()).jsonObject.getValue("records").jsonArray
        assertEquals(2, rows.size, place.file.name)
    }

    /** The folder is there and empty, as after a process that ended before it wrote the folder above. */
    @Test
    fun theFolderAboveIsWrittenBeforeTheFirstFileAlsoWhenTheFolderIsNotNew() =
        listOf(checkpoints(), sigils(), closedWindows()).forEach { place ->
            assertTrue(place.folder.mkdir())
            withFolderSync({ if (it == root) throw IOException("folder not written") }) {
                repeat(2) { assertFailsWith<IOException>(place.file.name) { place.save() } }
            }
            assertFalse(place.file.exists(), place.file.name)

            val seen = mutableListOf<File>()
            withFolderSync({ seen += it }) { repeat(2) { place.save() } }
            assertEquals(listOf(root, place.folder, place.folder), seen, place.file.name)
        }

    /** Only a snapshot that reached the file without its folder may be replaced under its own number. */
    @Test
    fun aLedgerSaveThatFailedBeforeItsRenameCannotReplaceTheSnapshotOfAnotherStore() {
        val file = root.resolve("shared").apply { check(mkdir()) }.resolve("ledger.snapshot")
        val empty = assertNotNull(createUnsentWindowLedger("000102030405060708090a0b0c0d0e0f").ledger)
        val store = UnsentWindowLedgerStore(file)
        assertTrue(file.parentFile.setWritable(false))
        try {
            assertFailsWith<IOException> { store.persist(openUnsentWindow(empty, "window-1")) }
        } finally {
            file.parentFile.setWritable(true)
        }
        UnsentWindowLedgerStore(file).persist(openUnsentWindow(empty, "window-2"))
        val saved = file.readText()

        assertFailsWith<IOException> { store.persist(openUnsentWindow(empty, "window-1")) }
        assertEquals(saved, file.readText())
    }

    @Test
    fun leftoversAreDeletedBeforeTheFirstWriteOnlyAndOnlyThoseOfThePlace() = places().forEach { place ->
        val folder = place.leftover.parentFile
        val otherPlace = File(folder, "other-place.json.1.tmp")
        folder.mkdirs()
        place.leftover.writeText("left behind")
        otherPlace.writeText("being written")

        place.save()

        assertFalse(place.leftover.exists(), place.file.name)
        assertTrue(otherPlace.delete(), "the file of another place must stay: ${place.file.name}")

        folder.mkdirs()
        place.leftover.writeText("being written by another store on the same file")
        place.save()
        assertTrue(place.leftover.exists(), place.file.name)
    }

    @Test
    fun aFolderThatIsMissingCannotBeWritten() {
        DurableFiles.syncDirectory(root)
        assertFailsWith<IOException> { DurableFiles.syncDirectory(root.resolve("missing")) }
    }

    private fun places(): List<Place> =
        listOf(records(), checkpoints(), ledger(), drafts(), sigils(), links(), closedWindows())

    private fun records(): Place {
        val file = root.resolve("records.json")
        val store = JsonRecordFileStore(
            file = file,
            schemaVersion = 1,
            toJson = { value: Int -> buildJsonObject { put("value", value) } },
            fromJson = { it.getValue("value").jsonPrimitive.int },
        )
        var next = 0
        return Place(file, root.resolve("records.json.1.tmp")) { store.addRecord(++next) }
    }

    private fun checkpoints(): Place {
        val directory = root.resolve("checkpoints")
        val store = SessionCheckpointStore(directory)
        val runtime = AggregationRuntime()
        runtime.recordObservation(7, "peer", "device")
        val checkpoint = SessionCheckpoint(PROOF, "event", 7, 7, runtime.snapshotAggregate()())
        var end = 7L
        return Place(directory.resolve("$PROOF.json"), directory.resolve("checkpoint-1.tmp")) {
            store.persist(checkpoint.copy(eninEnd = ++end))
        }
    }

    /** Goes on from the last saved ledger, as the accumulator does, so a failed revision number is used again. */
    private fun ledger(): Place {
        val file = root.resolve("ledger.snapshot")
        val store = UnsentWindowLedgerStore(file)
        var saved = assertNotNull(createUnsentWindowLedger("000102030405060708090a0b0c0d0e0f").ledger)
        var next = 0
        return Place(file, root.resolve("ledger.snapshot.1.tmp")) {
            val opened = openUnsentWindow(saved, "window-${++next}")
            saved = confirmUnsentWindowLedgerPersistence(opened.ledger, store.persist(opened)).ledger
        }
    }

    private fun drafts(): Place {
        val file = root.resolve("draft.snapshot")
        val store = WindowObservationDraftStore(file)
        var enin = 6_000_000L
        return Place(file, root.resolve("draft.snapshot.1.tmp")) { store.persist(draft(++enin)) }
    }

    private fun sigils(): Place {
        val file = root.resolve("sigils").resolve("sigils.json")
        val store = SigilPresenceStore(file)
        return Place(file, file.resolveSibling("sigils.json.1.tmp")) { store.seedDetectedSigil(UUID.randomUUID()) }
    }

    private fun links(): Place {
        val file = root.resolve("links.json")
        val store = ReportProofLinkStore(file)
        return Place(file, root.resolve("report-proof-links-staging").resolve("links-1.tmp")) {
            store.add(UUID.randomUUID(), PROOF)
        }
    }

    private fun closedWindows(): Place {
        val directory = root.resolve("closed")
        val store = ClosedUnsignedWindowStore(directory)
        var closing = 1_800_000_000L
        return Place(directory.resolve("$WINDOW.snapshot"), directory.resolve("window-1.tmp")) {
            store.persist(assertNotNull(createClosedUnsignedWindow(draft(6_000_000L), ++closing)))
        }
    }

    private fun draft(enin: Long) = assertNotNull(
        createWindowObservationDraft(
            windowId = WINDOW,
            enin = enin,
            eventCode = "event",
            eventIdHex = "21".repeat(32),
            eventDefinitionDigestHex = "22".repeat(32),
            participantCommitmentHex = null,
            reporterRpidHex = "01" + "10".repeat(16),
            eventSigningPublicKeyHex = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
        ).draft,
    )

    private companion object {
        const val WINDOW = "00112233-4455-6677-8899-aabbccddeeff"
        val PROOF: UUID = UUID(0, 1)
    }
}
