package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration

/**
 * beid#951, beid#1229: what an earlier build stored under the promise to keep
 * it on the phone. Each launch is a new production runtime over the same files,
 * and [transport] sees every request, a POST as well as a question for a
 * receipt. It has no receipt for any observation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EarlierObservationsTest {
    private val directory: File = Files.createTempDirectory("earlier-observations").toFile()
    private val recordFile = SubmissionRecordStore.defaultFile(directory)
    private val transport = JoinSubmissionFixture()
    private val runtimes = mutableListOf<WindowObservationRuntime>()
    private val windowIds = ArrayDeque(listOf(FIRST, SECOND))

    @AfterTest
    fun endProcesses() {
        runtimes.forEach { it.submissionDrain.close() }
        directory.deleteRecursively()
    }

    @Test
    fun aNewInstallationHoldsNothing() = runTest {
        val runtime = launch()
        runtime.closeWindow()
        assertTrue(runtime.reportSending.choice.value.isAsking)
        assertFalse(runtime.reportSending.holdsEarlierObservations.value)

        runtime.reportSending.answer(allows = true)
        runCurrent()

        assertSent(FIRST)
        assertFalse(runtime.reportSending.holdsEarlierObservations.value)
    }

    @Test
    fun anOldPermissionSendsNothingAndThePersonIsAskedOnceANewObservationWaits() = runTest {
        val oldPermission = directory.resolve("report-sending-allowed-v1").also { it.writeText("old") }
        val runtime = launch()
        assertFalse(runtime.reportSending.choice.value.isAsking)

        runtime.closeWindow()
        runCurrent()

        assertTrue(runtime.reportSending.choice.value.isAsking)
        assertFalse(runtime.reportSending.choice.value.isAllowed)
        assertEquals(emptyList(), requests())
        assertEquals("old", oldPermission.readText())
        assertFalse(directory.resolve("report-sending-allowed-v2").exists())
    }

    /** The build before the one that turns sending on has all the code, but it asks nobody. */
    @Test
    fun aWindowOfABuildThatCannotSendIsHeldByTheNextBuild() = runTest {
        val local = launch(sendingEnabled = false)
        local.closeWindow()
        local.submissionDrain.close()
        assertTrue("\"openedByAskingBuild\":false" in recordFile.readText())

        val runtime = launch()
        assertFalse(runtime.reportSending.choice.value.isAsking, "a held window raises no question")
        runtime.reportSending.answer(allows = true)
        runCurrent()
        assertEquals(emptyList(), requests())
        assertTrue(runtime.reportSending.holdsEarlierObservations.value)

        runtime.closeWindow()
        runCurrent()
        assertSent(SECOND)

        runtime.reportSending.allowEarlierObservations()
        runCurrent()
        assertSent(SECOND, FIRST)
        assertFalse(runtime.reportSending.holdsEarlierObservations.value)
    }

    /** The earlier process ends while its window is open. The new one signs what it left. */
    @Test
    fun aWindowOpenedByAnEarlierBuildAndSignedByThisOneIsHeld() = runTest {
        val local = launch(sendingEnabled = false)
        local.observe()
        local.submissionDrain.close()
        assertEquals(0, signedFiles().size)

        val runtime = launch()
        assertEquals(1, signedFiles().size)
        runtime.reportSending.answer(allows = true)
        runCurrent()

        assertEquals(emptyList(), requests())
        assertTrue(runtime.reportSending.holdsEarlierObservations.value)
    }

    /** Nothing shows which build opened a window without a record. */
    @Test
    fun aWindowWithoutARecordIsHeld() = runTest {
        val first = launch()
        first.submissionDrain.close()
        first.closeWindow()
        assertTrue(recordFile.delete())

        val runtime = launch()
        runtime.reportSending.answer(allows = true)
        runCurrent()

        assertEquals(emptyList(), requests())
        assertTrue(runtime.reportSending.holdsEarlierObservations.value)
    }

    /** This also happens to a window of this build when a crash loses the record. Then it is held, the safe side. */
    @Test
    fun theRecordThatRecoveryAddsForADraftHasNoMark() = runTest {
        val first = launch()
        first.observe()
        first.submissionDrain.close()
        assertTrue(recordFile.delete())

        launch()

        assertEquals(listOf(false), SubmissionRecordStore(recordFile).records.map { it.openedByAskingBuild })
    }

    /** The restart after an attempt with an unknown result, in both kinds of build and with a yes on the phone. */
    @Test
    fun aRestartContactsNobodyForAnEarlierReportInFlight() = runTest {
        ReportSending(ReportSending.defaultFile(directory), enabled = true).answer(allows = true)
        leaveEarlierReportInFlight()
        val signed = signedFiles().single().readBytes()

        for (sendingEnabled in listOf(false, true)) {
            val runtime = launch(sendingEnabled)
            runtime.drainPendingSubmissions()
            runCurrent()
            runtime.submissionDrain.close()

            assertEquals(emptyList(), requests(), "sending enabled: $sendingEnabled")
            assertTrue("\t1\tretryable_failed\t$NOW\t" in ledger(), "it waits with its one attempt")
            assertEquals(sendingEnabled, runtime.reportSending.holdsEarlierObservations.value)
        }
        assertContentEquals(signed, signedFiles().single().readBytes())
    }

    /** No recovery runs here, so the opening of the next window is what brings the report up. */
    @Test
    fun anEarlierReportThatALedgerWriteBringsUpContactsNobody() = runTest {
        ReportSending(ReportSending.defaultFile(directory), enabled = true).answer(allows = true)
        leaveEarlierReportInFlight()

        val runtime = launch(recovers = false)
        runtime.observe()
        runCurrent()

        assertEquals(emptyList(), requests())
        assertTrue("\t1\tretryable_failed\t$NOW\t" in ledger(), "it waits with its one attempt")
        assertTrue(runtime.accumulator.close())
        runCurrent()
        assertSent(SECOND)
    }

    private fun TestScope.launch(sendingEnabled: Boolean = true, recovers: Boolean = true): WindowObservationRuntime {
        val runtime = WindowObservationRuntimeOwner(
            newWindowId = { UUID.fromString(windowIds.removeFirst()) },
            sendingEnabled = sendingEnabled,
        ).acquire(directory, Signer(), { NOW / 1_000.0 }, transport.client(backgroundScope))
        runtimes += runtime
        if (recovers) runtime.recoverAfterRelaunch()
        runCurrent()
        runtime.updateContext(
            WindowObservationContext(
                eventCode = "event",
                eventIdHex = EVENT_ID,
                eventDefinitionDigestHex = DEFINITION_DIGEST,
                definitionPeriod = 1_700_000_000L..1_900_000_000L,
                participantCommitmentHex = "ab".repeat(32),
                submissionConfiguration = createSubmissionOperatorConfiguration(
                    endpoint = "https://operator.example",
                    receiptPublicKeyHex = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
                    eventIdHex = EVENT_ID,
                    eventDefinitionDigestHex = DEFINITION_DIGEST,
                    validFrom = 1_700_000_000L,
                    validUntil = 1_900_000_000L,
                ),
            ),
        )
        return runtime
    }

    private fun WindowObservationRuntime.observe() =
        accumulator.observe(6_000_000L, "0133333333333333333333333333333333", "0110101010101010101010101010101010", recording = true)

    private fun WindowObservationRuntime.closeWindow() {
        observe()
        assertTrue(accumulator.close())
    }

    private fun TestScope.leaveEarlierReportInFlight() {
        val earlier = launch()
        earlier.submissionDrain.close()
        earlier.closeWindow()
        assertNotNull(earlier.accumulator.beginNextSubmissionAttempt(NOW))
        removeMarks()
        assertTrue("\tin_flight\t" in ledger())
    }

    /** The records as a build wrote them that did not know the mark. */
    private fun removeMarks() {
        val records = recordFile.readText()
        check(",\"openedByAskingBuild\":true" in records)
        recordFile.writeText(records.replace(",\"openedByAskingBuild\":true", ""))
    }

    private fun ledger(): String = UnsentWindowLedgerStore.defaultFile(directory).readText()

    private fun signedFiles(): List<File> = directory.resolve("canonical-observations-v1").listFiles().orEmpty().toList()

    private fun requests(): List<String> = transport.requests.map { it.method }

    /** One POST for each window, in this order, with its stored bytes, and no other request. */
    private fun assertSent(vararg windows: String) {
        assertEquals(windows.map { "POST" }, requests())
        windows.zip(transport.requests).forEach { (windowId, request) ->
            assertContentEquals(signedFiles().single { it.name.startsWith(windowId) }.readBytes(), request.body)
        }
    }

    private class Signer : FakeSensingCryptography(
        eventSigningPublicKeyResult = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798".hexToByteArray(),
    ) {
        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val FIRST = "00112233-4455-6677-8899-aabbccddeeff"
        const val SECOND = "11112233-4455-6677-8899-aabbccddeeff"
        val EVENT_ID = "21".repeat(32)
        val DEFINITION_DIGEST = "22".repeat(32)
    }
}
