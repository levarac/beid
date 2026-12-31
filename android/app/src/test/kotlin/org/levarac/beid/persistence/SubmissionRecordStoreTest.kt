package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** The send time of an accepted report (beid#1138) and the build that opened a window (beid#951). */
class SubmissionRecordStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val file: File by lazy { File(tempFolder.root, "submission-records-v1.json") }

    @Test
    fun anUnreadableFilePreventsOpeningAWriterUntilTheFileIsReadable() {
        SubmissionRecordStore(file).add(waitingRecord)
        val original = File(tempFolder.root, "original")
        check(file.renameTo(original) && file.mkdir())

        assertFailsWith<IOException> { SubmissionRecordStore(file) }
        assertTrue(SubmissionRecordStore(file, readOnly = true).records.isEmpty())

        check(file.delete() && original.renameTo(file))
        val reopened = SubmissionRecordStore(file)
        reopened.add(waitingRecord.copy(windowId = "window-2"))
        assertEquals(listOf("window-1", "window-2"), SubmissionRecordStore(file).records.map { it.windowId })
    }

    @Test
    fun theReceiptAndTheSendTimeSurviveReopening() {
        SubmissionRecordStore(file).apply {
            add(waitingRecord)
            assertTrue(recordAcceptance("window-1", "c0ffee", sentAtEpochMilliseconds = 1_800_000_000_123L))
        }

        assertEquals(
            waitingRecord.copy(acceptanceReceiptHex = "c0ffee", sentAtEpochMilliseconds = 1_800_000_000_123L),
            SubmissionRecordStore(file).recordFor("window-1"),
        )
        // With a higher version, this app would not use the files of an earlier one.
        assertTrue(file.readText().startsWith("{\"schemaVersion\":1,"))
    }

    @Test
    fun aReceiptWithoutASendTimeSurvivesReopening() {
        SubmissionRecordStore(file).apply {
            add(waitingRecord)
            assertTrue(recordAcceptance("window-1", "c0ffee", sentAtEpochMilliseconds = null))
        }

        assertEquals(
            waitingRecord.copy(acceptanceReceiptHex = "c0ffee"),
            SubmissionRecordStore(file).recordFor("window-1"),
        )
    }

    /** A lookup after a restart finds the same receipt again, but not when the report was sent. */
    @Test
    fun aLaterAcceptanceWithoutASendTimeKeepsTheStoredOne() {
        val store = SubmissionRecordStore(file)
        store.add(waitingRecord)
        assertTrue(store.recordAcceptance("window-1", "c0ffee", sentAtEpochMilliseconds = 1_800_000_000_123L))
        assertTrue(store.recordAcceptance("window-1", "c0ffee", sentAtEpochMilliseconds = null))

        val accepted = waitingRecord.copy(acceptanceReceiptHex = "c0ffee", sentAtEpochMilliseconds = 1_800_000_000_123L)
        assertEquals(accepted, store.recordFor("window-1"))
        assertEquals(accepted, SubmissionRecordStore(file).recordFor("window-1"))
    }

    /** A file as an app version before beid#1138 wrote it. */
    @Test
    fun anEarlierFileWithoutTheFieldLoadsWithAllItsOtherValues() {
        file.writeText(
            """{"schemaVersion":1,"records":[{"windowId":"window-1","eventIdHex":"21",""" +
                """"submissionEndpoint":"https://operator.example","receiptPublicKeyHex":"02","operatorIdHex":"03",""" +
                """"eventDefinitionDigestHex":"22","validFrom":1700000000,"validUntil":1900000000,""" +
                """"unresolvedReason":null,"acceptanceReceiptHex":"c0ffee","terminalErrorCode":null,""" +
                """"observationDigestHex":"44"}]}""",
        )

        val record = requireNotNull(SubmissionRecordStore(file).recordFor("window-1"))

        assertNull(record.sentAtEpochMilliseconds)
        assertEquals(waitingRecord.copy(acceptanceReceiptHex = "c0ffee"), record)
    }

    @Test
    fun aFailedWriteKeepsNeitherTheReceiptNorTheSendTime() {
        val store = SubmissionRecordStore(file)
        store.add(waitingRecord)
        store.serialization = object : StoreWriteSerialization {
            override fun <T> serialized(action: () -> T): T = throw IOException("no space left on device")
        }

        assertFailsWith<IOException> {
            store.recordAcceptance("window-1", "c0ffee", sentAtEpochMilliseconds = 1_800_000_000_123L)
        }

        assertEquals(waitingRecord, store.recordFor("window-1"))
        assertEquals(waitingRecord, SubmissionRecordStore(file).recordFor("window-1"))
    }

    @Test
    fun theMarkOfTheOpeningBuildSurvivesReopening() {
        SubmissionRecordStore(file).add(waitingRecord.copy(openedByAskingBuild = true))
        assertTrue("\"openedByAskingBuild\":true" in file.readText())
        assertEquals(waitingRecord.copy(openedByAskingBuild = true), SubmissionRecordStore(file).recordFor("window-1"))

        // As an earlier build wrote it.
        file.writeText(file.readText().replace(",\"openedByAskingBuild\":true", ""))
        assertEquals(false, SubmissionRecordStore(file).recordFor("window-1")?.openedByAskingBuild)
    }

    /** Signing may replace what the opening wrote, but not which build opened the window. */
    @Test
    fun replacingARecordKeepsTheMarkOfTheOpeningBuild() {
        val replacement = waitingRecord.copy(eventDefinitionDigestHex = "33")
        for (opened in listOf(false, true)) {
            file.delete()
            val store = SubmissionRecordStore(file)
            store.add(waitingRecord.copy(openedByAskingBuild = opened))
            assertTrue(store.replaceBeforeSigning(replacement.copy(openedByAskingBuild = !opened)))
            assertEquals(replacement.copy(openedByAskingBuild = opened), SubmissionRecordStore(file).recordFor("window-1"))
        }
        file.delete()
        val store = SubmissionRecordStore(file)
        assertTrue(store.replaceBeforeSigning(replacement.copy(openedByAskingBuild = true)))
        assertEquals(replacement, store.recordFor("window-1"), "without a record nothing shows who opened it")
    }

    private val waitingRecord = SubmissionRecord(
        windowId = "window-1",
        eventIdHex = "21",
        submissionEndpoint = "https://operator.example",
        receiptPublicKeyHex = "02",
        operatorIdHex = "03",
        eventDefinitionDigestHex = "22",
        validFrom = 1_700_000_000L,
        validUntil = 1_900_000_000L,
        unresolvedReason = null,
        observationDigestHex = "44",
    )

    @Test
    fun versionOneRecordWithoutSendTimeOpensAndKeepsTimeAcrossRepeatedReceiptWrites() {
        val directory = Files.createTempDirectory("submission-records").toFile()
        val file = SubmissionRecordStore.defaultFile(directory)
        file.writeText(
            """
            {"schemaVersion":1,"records":[
                {"windowId":"w","eventIdHex":"ab","submissionEndpoint":"https://example.org"}
            ]}
            """.trimIndent(),
        )
        val store = SubmissionRecordStore(file)
        assertNull(assertNotNull(store.recordFor("w")).sentAtEpochMilliseconds)
        val startedAt = 1_750_000_000_123L
        assertTrue(store.recordAcceptance("w", "cd", startedAt))

        val reopened = SubmissionRecordStore(file)
        val accepted = assertNotNull(reopened.recordFor("w"))
        assertEquals("cd", accepted.acceptanceReceiptHex)
        assertEquals(startedAt, accepted.sentAtEpochMilliseconds)
        assertTrue(reopened.recordAcceptance("w", "cd", null))
        assertEquals(startedAt, SubmissionRecordStore(file).recordFor("w")?.sentAtEpochMilliseconds)
    }
}
