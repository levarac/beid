package org.levarac.beid.persistence

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubmissionRecordStoreTest {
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
