package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.levarac.beid.shared.report.ClosedUnsignedWindow
import org.levarac.beid.shared.report.createClosedUnsignedWindow
import org.levarac.beid.shared.report.createWindowObservationDraft
import org.levarac.beid.shared.report.finalClosedUnsignedWindow

class ClosedUnsignedWindowStoreTest {
    private val directory: File = Files.createTempDirectory("closed-windows").toFile().resolve("store")
    private val store = ClosedUnsignedWindowStore(directory)

    @Test
    fun aFailedDirectoryListingIsNotAnEmptyStore() {
        directory.writeText("not a directory")
        assertFailsWith<IOException> { store.loadAll() }
        assertEquals("not a directory", directory.readText())
    }

    @Test
    fun windowsComeBackInTheOrderOfTheirClosing() {
        assertEquals(emptyList(), store.loadAll())
        store.persist(window(LATER, 1_800_000_600L))
        store.persist(window(EARLIER, 1_800_000_300L))

        val loaded = ClosedUnsignedWindowStore(directory).loadAll()

        assertEquals(listOf(EARLIER, LATER), loaded.map { it.draft.windowId })
        assertEquals(listOf(1_800_000_300L, 1_800_000_600L), loaded.map { it.observedAtEpochSeconds })
    }

    @Test
    fun aLaterWriteReplacesTheSameWindow() {
        store.persist(window(EARLIER, 1_800_000_300L))
        store.persist(assertNotNull(finalClosedUnsignedWindow(window(EARLIER, 1_800_000_300L), "no_definition")))

        assertEquals("no_definition", store.loadAll().single().finalReason)
        assertEquals(1, directory.listFiles().orEmpty().size, "no temporary file may stay")
    }

    @Test
    fun aDamagedFileIsSetAsideAndTheOthersStayReadable() {
        store.persist(window(EARLIER, 1_800_000_300L))
        store.persist(window(LATER, 1_800_000_600L))
        directory.resolve("$EARLIER.snapshot").writeText("damaged")

        assertEquals(listOf(LATER), store.loadAll().map { it.draft.windowId })

        assertNull(store.load(EARLIER))
        val setAside = directory.listFiles().orEmpty().single { it.name.startsWith("$EARLIER.snapshot.corrupt-") }
        assertEquals("damaged", setAside.readText())
    }

    @Test
    fun aFileUnderTheNameOfAnotherWindowIsSetAside() {
        store.persist(window(EARLIER, 1_800_000_300L))
        check(directory.resolve("$EARLIER.snapshot").renameTo(directory.resolve("$LATER.snapshot")))

        assertEquals(emptyList(), store.loadAll())
    }

    @Test
    fun removingAWindowLeavesTheOthersAndCanBeRepeated() {
        store.persist(window(EARLIER, 1_800_000_300L))
        store.persist(window(LATER, 1_800_000_600L))

        repeat(2) { store.remove(EARLIER) }

        assertEquals(listOf(LATER), store.loadAll().map { it.draft.windowId })
    }

    private fun window(windowId: String, observedAt: Long): ClosedUnsignedWindow = assertNotNull(
        createClosedUnsignedWindow(
            assertNotNull(
                createWindowObservationDraft(
                    windowId = windowId,
                    enin = 6_000_000L,
                    eventCode = "event",
                    eventIdHex = "21".repeat(32),
                    eventDefinitionDigestHex = "22".repeat(32),
                    participantCommitmentHex = null,
                    reporterRpidHex = "01" + "10".repeat(16),
                    eventSigningPublicKeyHex = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
                ).draft,
            ),
            observedAt,
        ),
    )

    private companion object {
        const val EARLIER = "11112233-4455-6677-8899-aabbccddeeff"
        const val LATER = "00112233-4455-6677-8899-aabbccddeeff"
    }
}
