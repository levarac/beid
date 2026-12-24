package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * Covers how [JsonRecordFileStore] judges a file when it opens: damaged files
 * are moved aside, unreadable and other-version files stop saving. Also
 * exercises [JsonRecordFileStore.updateRecord] directly — the mutation
 * capability [BindingRecordStore]/[SelfProofRecordStore] never needed (their
 * records are write-once), added for [ProofRecordStore] whose records change
 * in place (growing `peersVerified`, later-set signature status).
 */
class JsonRecordFileStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private data class TestRecord(val id: String, val value: Int)

    private fun store(
        file: File,
        quarantine: (File) -> File = CorruptSnapshotQuarantine::quarantine,
    ) = JsonRecordFileStore(
        file = file,
        schemaVersion = 1,
        toJson = { record: TestRecord ->
            buildJsonObject {
                put("id", record.id)
                put("value", record.value)
            }
        },
        fromJson = { json: JsonObject ->
            TestRecord(
                id = json.getValue("id").jsonPrimitive.content,
                value = json.getValue("value").jsonPrimitive.int,
            )
        },
        quarantine = quarantine,
    )

    private fun movedAside(file: File): List<File> =
        file.absoluteFile.parentFile.listFiles().orEmpty().filter { it.name.startsWith("${file.name}.corrupt-") }

    /** The acceptance criterion for damage: moved aside byte for byte, store empty and writable. */
    private fun assertDamagedFileIsMovedAside(label: String, bytes: ByteArray) {
        val file = File(tempFolder.newFolder(), "test-records.json")
        file.writeBytes(bytes)

        val store = store(file)

        assertFalse(store.isPersistenceSuspended, "$label: a damaged file must not suspend saving")
        assertEquals(emptyList(), store.records, label)
        assertFalse(file.exists(), "$label: the canonical path must be free")
        val moved = movedAside(file).single()
        assertTrue(bytes.contentEquals(moved.readBytes()), "$label: the moved file must keep its bytes")

        store.addRecord(TestRecord("new", 7))
        assertEquals(listOf(TestRecord("new", 7)), store(file).records, "$label: the new record must survive a relaunch")
        assertTrue(bytes.contentEquals(moved.readBytes()), "$label: saving must not touch the moved file")
        assertEquals(listOf(moved), movedAside(file), "$label: a valid relaunch must not move anything")
    }

    /** The acceptance criterion for the three cases that stop saving: nothing moves, nothing is overwritten. */
    private fun assertStaysInPlaceAndSuspended(label: String, file: File, store: JsonRecordFileStore<TestRecord>) {
        assertTrue(store.isPersistenceSuspended, "$label: saving must be suspended")
        assertEquals(emptyList(), store.records, label)
        assertTrue(movedAside(file).isEmpty(), "$label: nothing may be moved aside")
        assertTrue(file.exists(), "$label: the file must stay in place")

        store.addRecord(TestRecord("new", 7))
        assertFalse(store.updateRecord({ true }, { it.copy(value = 9) }), label)
        assertEquals(emptyList(), store.records, "$label: a dropped write must not appear in memory")
        assertNull(store.readBackRecordMatching { true }, label)
    }

    private fun readOnlyStore(file: File) = JsonRecordFileStore(
        file = file,
        schemaVersion = 1,
        toJson = { record: TestRecord -> buildJsonObject { put("id", record.id); put("value", record.value) } },
        fromJson = { json: JsonObject ->
            TestRecord(json.getValue("id").jsonPrimitive.content, json.getValue("value").jsonPrimitive.int)
        },
        quarantine = neverMoved,
        readOnly = true,
    )

    private fun fileFrom(text: String) = File(tempFolder.newFolder(), "test-records.json").also { it.writeText(text) }

    private val neverMoved: (File) -> File = { fail("this file must not be moved aside") }

    @Test
    fun failedUpdateDoesNotPublishAnUnpersistedReceiptOrValue() {
        val file = File(tempFolder.root, "test-records.json")
        val store = store(file)
        store.addRecord(TestRecord("a", 1))
        val saved = file.readBytes()
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        File(file, "occupied").writeText("force atomic replacement failure")

        assertFailsWith<IOException> {
            store.updateRecord({ it.id == "a" }, { it.copy(value = 99) })
        }
        assertEquals(listOf(TestRecord("a", 1)), store.records,
            "a failed durable write must not expose a receipt/value as saved")

        assertTrue(File(file, "occupied").delete())
        assertTrue(file.delete())
        file.writeBytes(saved)
        assertEquals(store(file).records, store.records)
        assertTrue(store.updateRecord({ it.id == "a" }, { it.copy(value = 99) }))
        assertEquals(listOf(TestRecord("a", 99)), store(file).records)
    }

    @Test
    fun failedAddDoesNotPublishOrDuplicateAnUnpersistedRecord() {
        val file = File(tempFolder.root, "test-records.json")
        val store = store(file)
        assertTrue(file.mkdir())
        File(file, "occupied").writeText("force atomic replacement failure")
        assertFailsWith<IOException> { store.addRecord(TestRecord("a", 1)) }
        assertEquals(emptyList(), store.records)
        assertTrue(File(file, "occupied").delete())
        assertTrue(file.delete())
        store.addRecord(TestRecord("a", 1))
        assertEquals(listOf(TestRecord("a", 1)), store(file).records)
    }

    @Test
    fun updateRecordReplacesTheFirstMatchAndPersistsIt() {
        val file = File(tempFolder.root, "test-records.json")
        val store = store(file)
        store.addRecord(TestRecord(id = "a", value = 1))
        store.addRecord(TestRecord(id = "b", value = 2))

        val didUpdate = store.updateRecord(
            predicate = { it.id == "b" },
            transform = { it.copy(value = 20) },
        )

        assertTrue(didUpdate)
        assertEquals(listOf(TestRecord("a", 1), TestRecord("b", 20)), store.records)
    }

    @Test
    fun updateRecordPersistsSoAFreshInstanceReloadsTheUpdatedValue() {
        val file = File(tempFolder.root, "test-records.json")
        store(file).addRecord(TestRecord(id = "a", value = 1))
        store(file).updateRecord(predicate = { it.id == "a" }, transform = { it.copy(value = 99) })

        val reloaded = store(file)

        assertEquals(listOf(TestRecord("a", 99)), reloaded.records)
    }

    @Test
    fun updateRecordIsANoOpWhenNothingMatches() {
        val file = File(tempFolder.root, "test-records.json")
        val store = store(file)
        store.addRecord(TestRecord(id = "a", value = 1))

        val didUpdate = store.updateRecord(
            predicate = { it.id == "does-not-exist" },
            transform = { it.copy(value = 999) },
        )

        assertFalse(didUpdate)
        assertEquals(listOf(TestRecord("a", 1)), store.records)
    }

    @Test
    fun updateRecordIsANoOpWhenPersistenceIsSuspended() {
        val file = File(tempFolder.root, "test-records.json")
        file.writeText("""{"schemaVersion":2,"records":[]}""")
        val store = store(file)
        assertTrue(store.isPersistenceSuspended)

        val didUpdate = store.updateRecord(
            predicate = { true },
            transform = { it.copy(value = 999) },
        )

        assertFalse(didUpdate)
        assertEquals(
            """{"schemaVersion":2,"records":[]}""",
            file.readText(),
            "a suspended store must never overwrite bytes it never captured",
        )
    }

    // --- Judgement 1: empty or not valid JSON is damaged. ---

    @Test
    fun anEmptyFileIsDamagedAndMovedAside() =
        assertDamagedFileIsMovedAside("empty", ByteArray(0))

    @Test
    fun aFileCutOffInTheMiddleIsDamagedAndMovedAside() {
        assertDamagedFileIsMovedAside("cut in the array", """{"schemaVersion":1,"records":[""".toByteArray())
        assertDamagedFileIsMovedAside("cut in a record", """{"schemaVersion":1,"records":[{"id":"a","va""".toByteArray())
    }

    @Test
    fun textThatIsNotJsonIsDamagedAndMovedAside() {
        assertDamagedFileIsMovedAside("garbage", "not valid json{{{".toByteArray())
        assertDamagedFileIsMovedAside("trailing text", """{"schemaVersion":1,"records":[]}x""".toByteArray())
        assertDamagedFileIsMovedAside("binary", byteArrayOf(0, -1, -2, 7))
        assertDamagedFileIsMovedAside("unquoted key", """{schemaVersion:1,"records":[]}""".toByteArray())
    }

    /** kotlinx accepts any unquoted text as a primitive; the store must not let it pass as JSON. */
    @Test
    fun unquotedTextThatIsNotAJsonValueIsDamagedEvenNextToAnotherVersion() {
        listOf(
            """{"schemaVersion":2,"records":garbage}""",
            """{"schemaVersion":01,"records":[]}""",
            """{"schemaVersion":1,"records":[],"x":garbage}""",
            """{"schemaVersion":1,"records":garbage,"records":[]}""",
            """{"schemaVersion":1,"records":[],"x":[1]2]}""",
            """{"schemaVersion":1,"records":[],"x":tru}""",
            """{"schemaVersion":1,"records":[],"x":+1}""",
            """{"schemaVersion":1,"records":[],"x":1.}""",
            """{"schemaVersion":1,"records":[],"x":.5}""",
            """{"schemaVersion":1,"records":[],"x":NaN}""",
            """{"schemaVersion":1,"records":[],"x":Infinity}""",
            """{"schemaVersion":1,"records":[],"x":0x10}""",
        ).forEach { assertDamagedFileIsMovedAside(it, it.toByteArray()) }
    }

    @Test
    fun aBlockOfZeroBytesAcrossSeveralRecordsIsDamagedEvenWhenTheRestStillDecodes() {
        val text = """{"schemaVersion":1,"records":[{"id":"first","value":1},{"id":"second","value":2},""" +
            """{"id":"third","value":3},{"id":"fourth","value":4}]}"""
        val bytes = text.encodeToByteArray()
        bytes.fill(0, text.indexOf("second") + 3, text.indexOf("fourth") + 3)
        // The parser takes the block as part of one string: two of the four records are left, without an error.
        val left = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("records").jsonArray
        assertEquals(listOf(1, 4), left.map { it.jsonObject.getValue("value").jsonPrimitive.int })

        assertDamagedFileIsMovedAside("zero bytes from inside one string to inside another", bytes)
    }

    @Test
    fun aRawControlCharacterIsDamagedInsideAStringAndOutside() {
        assertDamagedFileIsMovedAside(
            "a raw line feed inside a string",
            "{\"schemaVersion\":1,\"records\":[{\"id\":\"a\nb\",\"value\":1}]}".encodeToByteArray(),
        )
        assertDamagedFileIsMovedAside(
            "zero bytes after the end",
            "{\"schemaVersion\":1,\"records\":[{\"id\":\"a\",\"value\":1}]}\u0000\u0000".encodeToByteArray(),
        )
    }

    @Test
    fun escapedControlCharactersAndLineBreaksBetweenTheNamesAreValid() {
        val file = fileFrom(
            "{\r\n\t\"schemaVersion\": 1,\n\t\"records\": [\n" +
                "\t\t{\"id\": \"a\\nb\\u0000\", \"value\": 1},\n" +
                "\t\t{\"id\": \"say \\\"hi\", \"value\": 2},\n" +
                "\t\t{\"id\": \"ends with \\\\\", \"value\": 3}\n\t]\n}\n",
        )

        assertEquals(
            listOf(TestRecord("a\nb\u0000", 1), TestRecord("say \"hi", 2), TestRecord("ends with \\", 3)),
            store(file, neverMoved).records,
        )
    }

    @Test
    fun everyKindOfJsonLiteralInAValidFileIsStillRead() {
        val text = """{"schemaVersion":1,"extra":[1,-2,0,2.5,-0.5e+3,1E2,true,false,null,"01"],""" +
            """"records":[{"id":"a","value":1,"x":-0.5e+3,"y":true,"z":null}]}"""
        val file = fileFrom(text)

        val store = store(file, neverMoved)

        assertFalse(store.isPersistenceSuspended)
        assertEquals(listOf(TestRecord("a", 1)), store.records)
        assertEquals(text, file.readText())
    }

    @Test
    fun aTruncatedFileOfAnotherVersionIsStillDamaged() =
        assertDamagedFileIsMovedAside("cut, version 2", """{"schemaVersion":2,"records":[""".toByteArray())

    // --- Judgement 3: valid JSON that does not decode completely is damaged. ---

    @Test
    fun validJsonThatIsNotAnObjectIsDamagedAndMovedAside() {
        listOf("[]", "[1,2]", "\"text\"", "42", "null", "true").forEach {
            assertDamagedFileIsMovedAside("top level $it", it.toByteArray())
        }
    }

    @Test
    fun aMissingOrNonIntegerSchemaVersionIsDamagedAndMovedAside() {
        listOf(
            """{"records":[]}""",
            """{"schemaVersion":"1","records":[]}""",
            """{"schemaVersion":1.0,"records":[]}""",
            """{"schemaVersion":1.5,"records":[]}""",
            """{"schemaVersion":null,"records":[]}""",
            """{"schemaVersion":true,"records":[]}""",
            """{"schemaVersion":[1],"records":[]}""",
            """{"schemaVersion":{},"records":[]}""",
        ).forEach { assertDamagedFileIsMovedAside(it, it.toByteArray()) }
    }

    @Test
    fun recordsMissingOrNotAnArrayIsDamagedAndMovedAside() {
        listOf(
            """{"schemaVersion":1}""",
            """{"schemaVersion":1,"records":null}""",
            """{"schemaVersion":1,"records":{}}""",
            """{"schemaVersion":1,"records":"x"}""",
        ).forEach { assertDamagedFileIsMovedAside(it, it.toByteArray()) }
    }

    @Test
    fun oneRecordThatCannotBeDecodedMakesTheWholeFileDamaged() {
        listOf(
            """{"schemaVersion":1,"records":[{"id":"a","value":1},{"id":"b"}]}""",
            """{"schemaVersion":1,"records":[{"id":"a","value":"not a number"}]}""",
            """{"schemaVersion":1,"records":[{"id":"a","value":1},7]}""",
            """{"schemaVersion":1,"records":[[]]}""",
        ).forEach { assertDamagedFileIsMovedAside(it, it.toByteArray()) }
    }

    // --- Judgement 2: another version is not damaged. ---

    @Test
    fun aFileFromAnotherVersionStaysInPlaceAndSuspendsSaving() {
        listOf(
            """{"schemaVersion":2,"records":[]}""",
            """{"schemaVersion":0,"records":[]}""",
            """{"schemaVersion":-1,"records":[]}""",
            """{"schemaVersion":99999999999,"records":[]}""",
            """{"schemaVersion":2,"records":[{"id":"a","value":1}]}""",
            // The rest of the file does not decode, but the version decides first.
            """{"schemaVersion":2}""",
            """{"schemaVersion":2,"records":"not an array"}""",
            """{"schemaVersion":2,"records":[{"unknown":true},7]}""",
        ).forEach { text ->
            val file = fileFrom(text)
            assertStaysInPlaceAndSuspended(text, file, store(file, neverMoved))
            assertEquals(text, file.readText(), "$text: the file must not be overwritten")
        }
    }

    // --- The three cases that stop saving. ---

    @Test
    fun aDamagedFileThatCannotBeMovedAsideStaysInPlaceAndSuspendsSaving() {
        val file = fileFrom("""{"schemaVersion":1,"records":[""")
        var attempts = 0

        val store = store(file) { attempts++; throw IOException("simulated rename failure") }

        assertEquals(1, attempts)
        assertStaysInPlaceAndSuspended("failed rename", file, store)
        assertEquals("""{"schemaVersion":1,"records":[""", file.readText())

        // The next launch, with a working rename, recovers.
        val relaunched = store(file)
        assertFalse(relaunched.isPersistenceSuspended)
        assertEquals(1, movedAside(file).size)
    }

    @Test
    fun aFileThatCannotBeReadStaysInPlaceAndSuspendsSaving() {
        // A directory at the path makes the read fail with an I/O error, not a decode error.
        val file = File(tempFolder.newFolder(), "test-records.json")
        assertTrue(file.mkdir())
        File(file, "occupied").writeText("kept")

        val store = store(file, neverMoved)

        assertStaysInPlaceAndSuspended("unreadable", file, store)
        assertTrue(file.isDirectory)
        assertEquals("kept", File(file, "occupied").readText())
    }

    // --- Files that are not damaged. ---

    @Test
    fun aMissingFileStartsEmptyAndCreatesNothing() {
        val file = File(tempFolder.newFolder(), "test-records.json")

        val store = store(file, neverMoved)

        assertFalse(store.isPersistenceSuspended)
        assertEquals(emptyList(), store.records)
        assertFalse(file.exists())
        assertTrue(movedAside(file).isEmpty())
    }

    @Test
    fun aValidFileIsReadWithoutBeingMovedOrRewritten() {
        val file = File(tempFolder.newFolder(), "test-records.json")
        store(file).also { it.addRecord(TestRecord("a", 1)); it.addRecord(TestRecord("b", 2)) }
        val saved = file.readBytes()
        assertEquals("""{"schemaVersion":1,"records":[{"id":"a","value":1},{"id":"b","value":2}]}""", file.readText())

        val reopened = store(file, neverMoved)

        assertFalse(reopened.isPersistenceSuspended)
        assertEquals(listOf(TestRecord("a", 1), TestRecord("b", 2)), reopened.records)
        assertTrue(saved.contentEquals(file.readBytes()), "opening must not rewrite a valid file")
        assertTrue(movedAside(file).isEmpty())
    }

    // --- Reading back during a session never moves a file. ---

    @Test
    fun readingBackADamagedFileDuringASessionDoesNotMoveIt() {
        val file = File(tempFolder.newFolder(), "test-records.json")
        val store = store(file, neverMoved)
        store.addRecord(TestRecord("a", 1))
        file.writeText("""{"schemaVersion":1,"records":[""")

        assertNull(store.readBackRecordMatching { true })

        assertEquals("""{"schemaVersion":1,"records":[""", file.readText())
        assertTrue(movedAside(file).isEmpty())
        assertEquals(listOf(TestRecord("a", 1)), store.records)
        assertFalse(store.isPersistenceSuspended, "a failed read-back is not an opening")
    }

    // --- Two stores on one file; leftovers. ---

    /**
     * Another instance saves while this one is between reading a damaged file and
     * moving it. The save must wait, and the good file it writes must stay in
     * place. The writer reaches the file through a symbolic link to the folder,
     * so the lock must be chosen by the real folder, not by the path as given.
     */
    @Test
    fun aSaveWaitsForAMoveAsideOnTheSameFileEvenThroughASymbolicLink() {
        val real = tempFolder.newFolder()
        val link = File(tempFolder.newFolder(), "link")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val file = File(real, "test-records.json")
        val viaLink = File(link, "test-records.json")
        val writer = store(viaLink)
        val damaged = """{"schemaVersion":1,"records":["""
        file.writeText(damaged)
        val inMove = CountDownLatch(1)
        val releaseMove = CountDownLatch(1)
        val moveEnded = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val opener = pool.submit<JsonRecordFileStore<TestRecord>> {
                store(file) { damagedFile ->
                    inMove.countDown()
                    assertTrue(releaseMove.await(30, TimeUnit.SECONDS))
                    CorruptSnapshotQuarantine.quarantine(damagedFile).also { moveEnded.set(true) }
                }
            }
            assertTrue(inMove.await(30, TimeUnit.SECONDS))
            val sawMoveEnded = AtomicBoolean(false)
            val saver = AtomicReference<Thread>()
            val save = pool.submit<Unit> {
                saver.set(Thread.currentThread())
                writer.addRecord(TestRecord("a", 1))
                sawMoveEnded.set(moveEnded.get())
            }

            // Only a thread seen waiting for a monitor proves that the save has
            // reached the lock; elapsed time alone would also pass without one.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (saver.get()?.state != Thread.State.BLOCKED && !save.isDone && System.nanoTime() < deadline) Thread.sleep(5)
            assertFalse(save.isDone, "the save must wait while the file is being moved aside")
            assertEquals(Thread.State.BLOCKED, saver.get()?.state)
            releaseMove.countDown()
            save.get(30, TimeUnit.SECONDS)
            assertFalse(opener.get(30, TimeUnit.SECONDS).isPersistenceSuspended)

            assertTrue(sawMoveEnded.get(), "the save must finish only after the move ended")
            assertEquals(listOf(TestRecord("a", 1)), store(file, neverMoved).records, "the writer's good file must be in place")
            assertEquals(damaged, movedAside(file).single().readText())
        } finally {
            releaseMove.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun aBrokenByteInsideAStringMakesTheFileDamaged() {
        val head = """{"schemaVersion":1,"records":[{"id":"a""".toByteArray()
        val tail = """","value":1}]}""".toByteArray()
        assertDamagedFileIsMovedAside("broken byte, own version", head + byteArrayOf(0xFF.toByte()) + tail)
        assertDamagedFileIsMovedAside(
            "broken byte, another version",
            """{"schemaVersion":2,"note":"x""".toByteArray() + byteArrayOf(0xC3.toByte()) + """"}""".toByteArray(),
        )
        assertDamagedFileIsMovedAside("a lone continuation byte", byteArrayOf(0x80.toByte()))
    }

    @Test
    fun aReadOnlyStoreNeverMovesPrunesOrSavesAnything() {
        val folder = tempFolder.newFolder()
        val file = File(folder, "test-records.json")
        val seeds = (1..5).map { index ->
            File(folder, "test-records.json.corrupt-${System.currentTimeMillis() + 1_000_000L + index}-seed-$index")
                .also { it.writeText("seed-$index") }
        }
        listOf(
            "damaged" to """{"schemaVersion":1,"records":[""",
            "another version" to """{"schemaVersion":2,"records":[]}""",
        ).forEach { (label, text) ->
            file.writeText(text)

            val observer = readOnlyStore(file)

            assertTrue(observer.isPersistenceSuspended, label)
            assertEquals(emptyList(), observer.records, label)
            observer.addRecord(TestRecord("new", 7))
            assertEquals(text, file.readText(), "$label: the file must stay in place and unchanged")
            assertEquals(5, movedAside(file).size, "$label: nothing may be moved aside or pruned")
            assertTrue(seeds.all { it.exists() }, label)
        }
    }

    @Test
    fun aReadOnlyStoreStillReadsAValidFileButNeverWritesIt() {
        val file = File(tempFolder.newFolder(), "test-records.json")
        store(file).addRecord(TestRecord("a", 1))
        val saved = file.readBytes()

        val observer = readOnlyStore(file)

        assertEquals(listOf(TestRecord("a", 1)), observer.records)
        observer.addRecord(TestRecord("b", 2))
        assertFalse(observer.updateRecord({ true }, { it.copy(value = 9) }))
        assertTrue(saved.contentEquals(file.readBytes()))
        assertEquals(listOf(TestRecord("a", 1)), observer.records)
    }

    @Test
    fun theFileJustMovedAsideIsNeverPrunedEvenWhenFiveOthersCarryLaterTimes() {
        val folder = tempFolder.newFolder()
        val file = File(folder, "test-records.json")
        val later = System.currentTimeMillis() + 1_000_000L
        val others = (1..5).map { index ->
            File(folder, "test-records.json.corrupt-${later + index}-seed-$index").also { it.writeText("seed-$index") }
        }
        val damaged = """{"schemaVersion":1,"records":["""
        file.writeText(damaged)

        store(file)

        val survivors = movedAside(file)
        assertEquals(5, survivors.size, "the limit of five still holds")
        assertTrue(survivors.any { it.readText() == damaged }, "the file just moved must survive")
        assertFalse(others.first().exists(), "the oldest of the others goes instead")
        assertTrue(others.drop(1).all { it.exists() })
    }

    @Test
    fun storesOpeningTheSameDamagedFileAtOnceMoveItOnlyOnce() {
        val folder = tempFolder.newFolder()
        val file = File(folder, "test-records.json")
        val bytes = """{"schemaVersion":1,"records":[""".toByteArray()
        val threadCount = 8
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            repeat(20) { round ->
                file.writeBytes(bytes)
                val barrier = CyclicBarrier(threadCount)
                val stores = (1..threadCount).map {
                    pool.submit<JsonRecordFileStore<TestRecord>> { barrier.await(); store(file) }
                }.map { it.get(30, TimeUnit.SECONDS) }

                assertTrue(stores.none { it.isPersistenceSuspended }, "round $round: no store may be suspended")
                assertTrue(stores.all { it.records.isEmpty() }, "round $round")
                assertFalse(file.exists(), "round $round")
                movedAside(file).also { moved ->
                    assertEquals(1, moved.size, "round $round")
                    assertTrue(bytes.contentEquals(moved.single().readBytes()), "round $round")
                    assertTrue(moved.single().delete())
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aLeftoverTemporaryFileIsNeitherReadNorMovedNorPruned() {
        val folder = tempFolder.newFolder()
        val file = File(folder, "test-records.json")
        val leftover = File(folder, "test-records.json.123456.tmp")
        leftover.writeText("""{"schemaVersion":1,"records":[{"id":"from-tmp","value":1}]}""")

        // Missing main file: the leftover is not mistaken for the records.
        assertEquals(emptyList(), store(file, neverMoved).records)

        // Damaged main file: only the main file moves, and the leftover is not counted as a moved file.
        file.writeText("not valid json{{{")
        val store = store(file)
        assertFalse(store.isPersistenceSuspended)
        assertEquals(1, movedAside(file).size)
        assertEquals(
            """{"schemaVersion":1,"records":[{"id":"from-tmp","value":1}]}""",
            leftover.readText(),
        )

        // The first save deletes the leftover, and the valid main file loads normally.
        store.addRecord(TestRecord("a", 1))
        assertFalse(leftover.exists())
        assertEquals(listOf(TestRecord("a", 1)), store(file, neverMoved).records)
    }
}
