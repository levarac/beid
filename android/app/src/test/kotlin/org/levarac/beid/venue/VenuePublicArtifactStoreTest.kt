package org.levarac.beid.venue

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.beid.persistence.withFolderSync

class VenuePublicArtifactStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val first = record("first.example", bundle = byteArrayOf(0, 1, -1, -128))
    private val second = record("second.example", bundle = byteArrayOf(9))

    @Test
    fun theFileIsTheAgreedOneInFilesDir() {
        assertEquals(File("files/venue-public-artifact.json"), VenuePublicArtifactStore.defaultFile(File("files")))
    }

    @Test
    fun withoutAFileThereIsNoPackAndNothingIsCreated() {
        val file = newFile()

        val store = VenuePublicArtifactStore(file)

        assertNull(store.record)
        assertEquals(SavedPackState.None, store.savedPack)
        assertEquals(emptyList(), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun aStoredPackIsReadBackByANewInstance() {
        val file = newFile()
        val stored = record(
            "first.example", bundle = byteArrayOf(0, 1, -1, -128),
            refreshSource = VenueRefreshSource("https://first.example/pack.cbor", byteArrayOf(-5, 0, 7)),
        )

        val store = VenuePublicArtifactStore(file)
        store.store(stored)

        assertEquals(SavedPackState.Saved("first.example", STORED_AT), store.savedPack)
        val reopened = VenuePublicArtifactStore(file)
        assertEquals(SavedPackState.Saved("first.example", STORED_AT), reopened.savedPack)
        assertHolds(stored, reopened)
        val source = assertNotNull(reopened.record?.refreshSource)
        assertEquals("https://first.example/pack.cbor", source.bundleUrl)
        assertContentEquals(byteArrayOf(-5, 0, 7), source.handoffBytes)
    }

    @Test
    fun aPackWithoutARefreshSourceStaysWithoutOne() {
        val file = newFile()

        VenuePublicArtifactStore(file).store(first)

        val reopened = VenuePublicArtifactStore(file)
        assertHolds(first, reopened)
        assertNull(reopened.record?.refreshSource)
    }

    @Test
    fun aNewPackReplacesTheOldOne() {
        val file = newFile()
        val store = VenuePublicArtifactStore(file)
        store.store(first)

        store.store(second)

        assertHolds(second, store)
        assertHolds(second, VenuePublicArtifactStore(file))
        assertEquals(1, recordsIn(file).size)
        VenuePublicArtifactStore(file).store(first)
        assertHolds(first, VenuePublicArtifactStore(file))
        assertEquals(1, recordsIn(file).size)
    }

    /** A verdict, a name or a deadline in this file could let a later run trust an earlier check. */
    @Test
    fun theFileHoldsPublicInputsOnly() {
        val file = newFile()
        val store = VenuePublicArtifactStore(file)

        store.store(first)
        assertEquals(setOf("schemaVersion", "records"), Json.parseToJsonElement(file.readText()).jsonObject.keys)
        assertEquals(
            setOf("bundleBytes", "handoffBytes", "sourceDescription", "storedAt"),
            recordsIn(file).single().jsonObject.keys,
        )

        store.store(record("s", byteArrayOf(1), VenueRefreshSource("https://first.example/pack.cbor", byteArrayOf(2))))
        val written = recordsIn(file).single().jsonObject
        assertEquals(
            setOf("bundleBytes", "handoffBytes", "sourceDescription", "storedAt", "refreshSource"), written.keys,
        )
        assertEquals(setOf("bundleUrl", "handoffBytes"), written.getValue("refreshSource").jsonObject.keys)
    }

    @Test
    fun aFailedWriteKeepsTheNewPackInMemoryAndTheOldOneInTheFile() {
        val file = newFile()
        val store = VenuePublicArtifactStore(file)
        store.store(first)

        withoutWriting(file.parentFile!!) { store.store(second) }

        assertEquals(SavedPackState.NotSaved("second.example"), store.savedPack)
        assertHolds(second, store)
        assertHolds(first, VenuePublicArtifactStore(file))

        store.store(second)

        assertEquals(SavedPackState.Saved("second.example", STORED_AT), store.savedPack)
        assertHolds(second, VenuePublicArtifactStore(file))
        assertEquals(1, recordsIn(file).size)
    }

    @Test
    fun aFirstWriteThatFailsIsNotSavedAndCanBeRepeated() {
        val file = newFile()
        val store = VenuePublicArtifactStore(file)

        withoutWriting(file.parentFile!!) { store.store(first) }

        assertEquals(SavedPackState.NotSaved("first.example"), store.savedPack)
        assertHolds(first, store)
        store.store(first)
        assertEquals(SavedPackState.Saved("first.example", STORED_AT), store.savedPack)
    }

    @Test
    fun aFolderThatIsNotSyncedCountsAsNotSavedAlthoughTheFileIsNew() {
        val file = newFile()
        val store = VenuePublicArtifactStore(file)
        store.store(first)

        withFolderSync({ throw IOException("no sync") }) { store.store(second) }

        assertEquals(SavedPackState.NotSaved("second.example"), store.savedPack)
        assertHolds(second, store)
        assertHolds(second, VenuePublicArtifactStore(file))
        store.store(second)
        assertEquals(SavedPackState.Saved("second.example", STORED_AT), store.savedPack)
        assertEquals(1, recordsIn(file).size)
    }

    @Test
    fun aDamagedFileIsSetAsideAndANewPackCanBeSaved() {
        val damaged = mapOf(
            "empty" to "",
            "cut off" to valid().dropLast(5),
            "not JSON" to "garbage",
            "a field is missing" to valid().replace("\"handoffBytes\":\"BAUG\",", ""),
            "bytes that are not base64" to valid().replace("BAUG", "*"),
            "null instead of bytes" to valid().replace("\"BAUG\"", "null"),
            "a number instead of text" to valid().replace("\"first.example\"", "5"),
            "a refresh source without its handoff" to
                valid().replace("\"storedAt\"", "\"refreshSource\":{\"bundleUrl\":\"https://a.example\"},\"storedAt\""),
        )
        for ((label, text) in damaged) {
            assertFalse(text == valid(), "$label: precondition: the text differs")
            val file = newFile().apply { writeText(text) }

            val store = VenuePublicArtifactStore(file)

            assertEquals(SavedPackState.Unreadable, store.savedPack, label)
            assertNull(store.record, label)
            assertFalse(file.exists(), "$label: the path is free")
            assertEquals(text, movedAside(file).single().readText(), label)
            store.store(second)
            assertEquals(SavedPackState.Saved("second.example", STORED_AT), store.savedPack, label)
            assertHolds(second, VenuePublicArtifactStore(file))
        }
    }

    @Test
    fun aFileFromAnotherVersionStaysAndStopsWriting() {
        val text = valid().replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        val file = newFile().apply { writeText(text) }

        assertStopsWriting(VenuePublicArtifactStore(file))

        assertEquals(text, file.readText())
        assertEquals(emptyList(), movedAside(file))
    }

    @Test
    fun aFileThatCannotBeReadStaysAndStopsWriting() {
        val file = newFile().apply { mkdir() }

        assertStopsWriting(VenuePublicArtifactStore(file))

        assertTrue(file.isDirectory)
        assertEquals(emptyList(), movedAside(file))
    }

    @Test
    fun aDamagedFileThatCannotBeSetAsideStaysAndStopsWriting() {
        val file = newFile().apply { writeText("garbage") }

        assertStopsWriting(VenuePublicArtifactStore(file, quarantine = { throw IOException("no rename") }))

        assertEquals("garbage", file.readText())
    }

    @Test
    fun theStateNeverClaimsASaveThatFailed() {
        val saved = SavedPackState.Saved("first.example", STORED_AT)
        val notSaved = SavedPackState.NotSaved("first.example")

        assertEquals(saved, resolve(first))
        assertEquals(saved, resolve(first, quarantined = true))
        assertEquals(notSaved, resolve(first, writeFailed = true))
        assertEquals(notSaved, resolve(first, writingSuspended = true))
        assertEquals(notSaved, resolve(first, writeFailed = true, writingSuspended = true, quarantined = true))
        assertEquals(SavedPackState.Unreadable, resolve(null, quarantined = true))
        assertEquals(SavedPackState.Unreadable, resolve(null, writingSuspended = true))
        assertEquals(SavedPackState.None, resolve(null))
    }

    @Test
    fun theProcessHasOneStorePerFile() {
        val file = newFile()

        val store = VenuePublicArtifactStore.shared(file)
        store.store(first)

        assertSame(store, VenuePublicArtifactStore.shared(File(file.path)))
        assertNull(VenuePublicArtifactStore.shared(newFile()).record)
    }

    private fun withoutWriting(folder: File, action: () -> Unit) {
        assertTrue(folder.setWritable(false))
        try {
            action()
        } finally {
            folder.setWritable(true)
        }
    }

    private fun assertStopsWriting(store: VenuePublicArtifactStore) {
        assertEquals(SavedPackState.Unreadable, store.savedPack)
        assertNull(store.record)

        store.store(second)

        assertEquals(SavedPackState.NotSaved("second.example"), store.savedPack)
        assertHolds(second, store)
    }

    private fun assertHolds(expected: VenuePublicArtifactRecord, store: VenuePublicArtifactStore) {
        val actual = assertNotNull(store.record)
        assertContentEquals(expected.bundleBytes, actual.bundleBytes)
        assertContentEquals(expected.handoffBytes, actual.handoffBytes)
        assertEquals(expected.sourceDescription, actual.sourceDescription)
        assertEquals(expected.storedAtEpochMillis, actual.storedAtEpochMillis)
    }

    private fun resolve(
        record: VenuePublicArtifactRecord?,
        writeFailed: Boolean = false,
        writingSuspended: Boolean = false,
        quarantined: Boolean = false,
    ) = SavedPackState.resolve(record, writeFailed, writingSuspended, quarantined)

    private fun record(source: String, bundle: ByteArray, refreshSource: VenueRefreshSource? = null) =
        VenuePublicArtifactRecord(bundle, byteArrayOf(4, 5, 6), source, STORED_AT, refreshSource)

    private fun newFile() = File(tempFolder.newFolder(), "venue-public-artifact.json")

    private fun recordsIn(file: File) =
        Json.parseToJsonElement(file.readText()).jsonObject.getValue("records").jsonArray

    private fun movedAside(file: File) =
        file.parentFile!!.listFiles()!!.filter { it.name.startsWith("venue-public-artifact.json.corrupt-") }

    /** What [first] looks like in the file, written out so that a changed format is noticed. */
    private fun valid() = "{\"schemaVersion\":1,\"records\":[{\"bundleBytes\":\"AAH/gA==\"," +
        "\"handoffBytes\":\"BAUG\",\"sourceDescription\":\"first.example\",\"storedAt\":1790294400123}]}"

    @Test
    fun theFormatIsReadAsItIsWrittenToday() {
        val file = newFile().apply { writeText(valid()) }
        assertHolds(first, VenuePublicArtifactStore(file))

        VenuePublicArtifactStore(file).store(first)

        assertEquals(valid(), file.readText())
    }

    private companion object {
        const val STORED_AT = 1_790_294_400_123L
    }
}
