package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.ReportProofLinkStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.wireProofRecording
import org.levarac.parallax.submission.restoreStoredObservation
import org.levarac.parallax.submission.storedObservationDefinition

/**
 * beid#1114: a window file that cannot be written costs at most its own
 * five-minute window, never the recording.
 *
 * The failures are injected where every store hands over its writes, so a
 * test can fail exactly one of the writes that a single detection makes.
 *
 * If signing fails, the closed window survives separately from the next draft.
 */
class WindowWriteFailureTest {
    private val directory: File = Files.createTempDirectory("window-write-failure").toFile()
    private val proofId = UUID.randomUUID()

    private fun assertOutcomes(saved: List<String>, failed: List<String>) {
        val file = directory.resolve("window-saves-v1/$proofId.json")
        assertTrue(file.isFile, "the recording must retain its window counts after launch")
        val row = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(saved, row.getValue("saved").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(failed, row.getValue("failed").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun normalEndSavesOneWindowAndNoLoss() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        assertTrue(accumulator.close())
        assertOutcomes(listOf(FIRST_WINDOW), emptyList())
    }

    @Test
    fun aSubmissionRecordFailureCountsOnceUntilItsDraftIsRecovered() {
        val accumulator = accumulator(withLinks = true)
        submissionRecordWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        assertOutcomes(emptyList(), listOf(FIRST_WINDOW))
        accumulator(withLinks = true).recoverAfterRelaunch()
        assertOutcomes(listOf(FIRST_WINDOW), emptyList())
    }

    @Test
    fun countsSurviveAFailedCountWriteInMemoryAndTheNextSuccessfulCloseFlushesBoth() {
        val accumulator = accumulator()
        val folder = directory.resolve("window-saves-v1")
        folder.writeText("not a directory")
        ledgerWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertEquals(0 to 1, accumulator.windowSaves.counts(proofId))
        assertTrue(folder.delete())
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        assertOutcomes(listOf(NEXT_WINDOW), listOf(FIRST_WINDOW))
        assertEquals(1 to 1, relaunch().windowSaves.counts(proofId))
    }

    @Test
    fun aFailedLinkDoesNotLeaveARecoveredDraftInTheLossCount() {
        val linkFile = ReportProofLinkStore.defaultFile(directory)
        linkFile.mkdir()
        val accumulator = accumulator(withLinks = true)
        submissionRecordWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        assertOutcomes(emptyList(), listOf(FIRST_WINDOW))
        accumulator(withLinks = true).recoverAfterRelaunch()
        assertOutcomes(listOf(FIRST_WINDOW), emptyList())
    }

    @Test
    fun stopRetriesTheCountEvenIfNoNewWindowOpened() {
        val accumulator = accumulator()
        val folder = directory.resolve("window-saves-v1")
        folder.writeText("blocked")
        ledgerWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(folder.delete())
        assertTrue(accumulator.close())
        assertOutcomes(emptyList(), listOf(FIRST_WINDOW))
    }

    @Test
    fun aRenamedObservationCanBeSubmittedAfterTheNextDraftOverwroteItsOwn() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        withFolderSync({ if (it == observationFolder) throw IOException("folder not written") }) {
            accumulator.detect(NEXT_ENIN, PEER_TWO)
        }
        assertTrue(accumulator.close())
        val restarted = relaunch()
        assertNotNull(restarted.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(2 to 0, restarted.windowSaves.counts(proofId))
    }

    @Test
    fun signingARenamedClosedWindowClearsItsFailureAfterItsDraftWasOverwritten() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        signer.failNext = 1
        withFolderSync({ if (it.name == "closed-unsigned-windows-v1") throw IOException("folder not written") }) {
            accumulator.detect(NEXT_ENIN, PEER_TWO)
        }
        assertTrue(accumulator.close())
        assertEquals(ClosedWindowStep.Signed, accumulator.signClosedWindow(FIRST_WINDOW))
        assertEquals(2 to 0, accumulator.windowSaves.counts(proofId))
    }

    private val ledgerFile = directory.resolve("ledger.snapshot")
    private val draftFile = directory.resolve("draft.snapshot")
    private val submissionRecordFile = directory.resolve("submission-records.json")

    private val ledgerWrites = FaultyWrites()
    private val draftWrites = FaultyWrites()
    private val observationWrites = FaultyWrites()
    private val submissionRecordWrites = FaultyWrites()
    private val signer = Signer()
    private var drainTriggers = 0
    private var now = 1_800_000_000.75
    private val observationFolder = directory.resolve("observations")

    @Test
    fun aFailedDraftWriteIsIgnoredAndTheSameWindowIsSignedAndSaved() {
        val accumulator = accumulator()

        draftWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertNull(draft(), "the first draft write must have failed")

        accumulator.detect(FIRST_ENIN, PEER_TWO)
        assertEquals(2, draft()?.observedRpidCount, "the next draft write carries the whole window")

        // This one fails while dropping the draft of the finished window.
        draftWrites.failNext = 1
        assertTrue(accumulator.close())

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertTrue(PEER_ONE in signer.signed.single() && PEER_TWO in signer.signed.single())
        assertEquals(2L, ledgerRevision(), "one open and one close")
        assertEquals(1, drainTriggers)
    }

    @Test
    fun aFailedLedgerWriteAtTheOpeningGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()

        ledgerWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        accumulator.detect(FIRST_ENIN, PEER_THREE)
        assertEquals(1, ledgerWrites.attempts, "a given-up window must not try its ledger write again")
        assertEquals(0, draftWrites.attempts)
        assertEquals(0, submissionRecordWrites.attempts)

        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        assertOutcomes(listOf(NEXT_WINDOW), listOf(FIRST_WINDOW))

        assertOnlyTheNextWindowIsSaved()
        assertEquals(2L, ledgerRevision(), "only the next window was opened and closed")
    }

    @Test
    fun aFailedLedgerWriteAtTheClosingGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        ledgerWrites.failNext = 1
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertEquals(0, drainTriggers, "a window the ledger did not close has nothing to send")
        assertTrue(accumulator.close())
        assertOutcomes(listOf(FIRST_WINDOW, NEXT_WINDOW), emptyList())

        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows(), "the file already written stays")
        assertFalse(PEER_ONE in signer.signed.last(), "the next window must start without the failed one's people")
        assertEquals(1, drainTriggers)

        relaunch()
        val rows = ledgerFile.readText()
        observations().forEach { observation ->
            val digest = observation.nameWithoutExtension.substringAfterLast("--")
            assertTrue(digest.encodeToByteArray().toHex() in rows, "the next launch must close every row from its file")
        }
    }

    @Test
    fun aFailedObservationWriteGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        observationWrites.failNext = 1
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        assertOutcomes(listOf(NEXT_WINDOW), listOf(FIRST_WINDOW))

        assertOnlyTheNextWindowIsSaved()
        assertEquals(3L, ledgerRevision(), "the failed window's row must stay open")
    }

    @Test
    fun anObservationFolderThatCannotBeCreatedGivesUpTheWindowAndTheNextOneIsSaved() {
        val blocker = directory.resolve("blocked").apply { writeText("a file where a folder is needed") }
        val accumulator = accumulator(observationDirectory = blocker.resolve("observations"))
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(blocker.delete())

        assertTrue(accumulator.close())

        assertEquals(listOf(NEXT_WINDOW), savedWindows(blocker.resolve("observations")))
    }

    @Test
    fun aWindowThatFailsAtTheSessionEndKeepsItsDraftForTheNextLaunch() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        observationWrites.failNext = 1
        assertTrue(accumulator.close(), "the session must be able to end")
        assertTrue(accumulator.close(), "ending with no open window must not drop the kept draft either")
        assertEquals(emptyList(), savedWindows())
        assertNotNull(draft())

        relaunch()
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertNull(draft())
    }

    /** beid#1164, and the same for the four tests below. */
    @Test
    fun theDraftIsDroppedOnlyAfterTheObservationAndItsFolderAreWritten() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        val seen = mutableListOf<Pair<List<String>, Boolean>>()

        withFolderSync({ if (it == observationFolder) seen += savedWindows() to draftFile.exists() }) {
            assertTrue(accumulator.close())
        }

        assertEquals(listOf(listOf(FIRST_WINDOW) to true), seen)
        assertNull(draft())
    }

    @Test
    fun anObservationWhoseFolderCannotBeWrittenKeepsItsDraftUntilTheFolderIsWritten() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        withFolderSync({ if (it == observationFolder) throw IOException("folder not written") }) {
            assertTrue(accumulator.close(), "the session must be able to end")
            assertEquals(listOf(FIRST_WINDOW), savedWindows(), "the renamed file stays")
            assertEquals(0, drainTriggers)
            assertFailsWith<IOException> { relaunch() }
        }
        assertNotNull(draft())

        relaunch()
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertEquals(1, signer.signed.size, "the saved observation counts and is not signed again")
        assertNull(draft())
    }

    @Test
    fun theDraftStaysUntilTheFolderAboveTheObservationFolderIsWritten() {
        assertTrue(observationFolder.mkdirs(), "as after a process that ended right after creating it")
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        withFolderSync({ if (it == directory) throw IOException("folder not written") }) {
            assertTrue(accumulator.close(), "the session must be able to end")
        }
        assertEquals(emptyList(), savedWindows())
        assertNotNull(draft())

        relaunch()
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertNull(draft())
    }

    /** The ledger file then has a revision that the accumulator does not know, and the next window uses its number. */
    @Test
    fun aLedgerWhoseFolderCannotBeWrittenGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()

        withFolderSync({ if (it == directory) throw IOException("folder not written") }) {
            accumulator.detect(FIRST_ENIN, PEER_ONE)
        }
        assertEquals(1L, ledgerRevision(), "the renamed file stays")
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())

        assertOnlyTheNextWindowIsSaved()
        assertEquals(2L, ledgerRevision(), "only the next window was opened and closed")
    }

    @Test
    fun aTemporaryObservationOfAnEarlierProcessIsDeletedBeforeTheFirstOne() {
        assertTrue(observationFolder.mkdirs())
        observationFolder.resolve("observation-1.tmp").writeText("left behind")
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        assertTrue(accumulator.close())

        assertEquals(listOf("cose"), observations().map { it.extension })
    }

    /** There is one draft file, so a given-up window's draft lasts until the next window writes its own. */
    @Test
    fun theNextWindowReplacesTheDraftOfAWindowThatCouldNotBeSavedAndNothingIsBlockedAfterARelaunch() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        observationWrites.failNext = 1
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertEquals(NEXT_WINDOW, draft()?.windowId)
        assertTrue(accumulator.close())

        assertTheFirstWindowIsGoneAndBlocksNothingAfterARelaunch()
    }

    @Test
    fun aFailedLedgerWriteAtTheSessionEndLetsTheSessionEnd() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        ledgerWrites.failNext = 1
        assertTrue(accumulator.close())

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertEquals(1L, ledgerRevision())
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows())
    }

    @Test
    fun aFailedSignatureKeepsTheFirstWindowSeparateFromTheNextDraft() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        now = 1_800_000_300.75
        signer.failNext = 1
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertEquals(0, observationWrites.attempts)
        assertEquals(NEXT_WINDOW, draft()?.windowId)
        assertEquals(listOf(FIRST_WINDOW), accumulator.closedUnsignedWindowIds())

        now += 60
        assertEquals(ClosedWindowStep.Signed, accumulator.signClosedWindow(FIRST_WINDOW))
        val stored = assertNotNull(restoreStoredObservation(observations().single().readBytes().toHex()))
        assertEquals(1_800_000_300L, assertNotNull(storedObservationDefinition(stored)).observedAtEpochSeconds)
        assertTrue(PEER_ONE in signer.signed.single())
        assertFalse(PEER_TWO in signer.signed.single())
        assertEquals(NEXT_WINDOW, draft()?.windowId)
        assertTrue(accumulator.close())
        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows())
        assertTrue(PEER_TWO in signer.signed.last())
        assertFalse(PEER_ONE in signer.signed.last())
    }

    @Test
    fun aSignatureThatDoesNotVerifyGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        signer.signOtherBytesNext = 1
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertEquals(0, observationWrites.attempts, "a window with a wrong signature has nothing to save")
        assertTrue(accumulator.close())

        assertOutcomes(listOf(NEXT_WINDOW), listOf(FIRST_WINDOW))
        assertOnlyTheNextWindowIsSaved()
    }

    @Test
    fun aFailedSignatureAtTheSessionEndLetsTheSessionEndAndIsTriedAgainAtTheNextLaunch() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        signer.failNext = 1
        assertTrue(accumulator.close())
        assertEquals(emptyList(), savedWindows())
        assertNull(draft())

        val restarted = relaunch()
        assertEquals(ClosedWindowStep.Signed, restarted.signClosedWindow(FIRST_WINDOW))
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertTrue(restarted.closedUnsignedWindowIds().isEmpty())
    }

    /** The write next to the ledger row and the draft at the opening. Without it a signed window can never be sent. */
    @Test
    fun aFailedSubmissionRecordWriteGivesUpTheWindowAndTheNextOneIsSaved() {
        val accumulator = accumulator()

        submissionRecordWrites.failNext = 1
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        accumulator.detect(FIRST_ENIN, PEER_THREE)
        assertEquals(1, draft()?.observedRpidCount, "a given-up window's draft stays as it was")
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())

        assertOnlyTheNextWindowIsSaved()
    }

    /** The closing of a window starts the drain inside the same Bluetooth callback, and the drain writes the ledger too. */
    @Test
    fun aFailedLedgerWriteOfTheDrainDoesNotLeaveTheAccumulator() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())

        ledgerWrites.failNext = 1
        assertNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "nothing may be sent before it is recorded")
        val submission = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))

        val beforeResult = ledgerRevision()
        ledgerWrites.failNext = 1
        accumulator.completeSubmissionRetryable(submission.submissionKey, NOW_EPOCH_MILLIS + 1)
        ledgerWrites.failNext = 1
        accumulator.completeSubmissionTerminal(submission.submissionKey)
        ledgerWrites.failNext = 1
        accumulator.completeSubmissionAcceptance(submission.submissionKey, FIRST_WINDOW)
        assertEquals(beforeResult, ledgerRevision())
    }

    @Test
    fun aRefusalThatCouldNotBeSavedIsSavedLaterAndTheNextWindowIsChosen() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        val refused = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))

        ledgerWrites.failNext = 1
        accumulator.completeSubmissionTerminal(refused.submissionKey)
        // The window opens and closes on a ledger that has moved on since.
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())

        val next = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(NEXT_WINDOW, next.windowIdAt(0))
        accumulator.completeSubmissionAcceptance(next.submissionKey, NEXT_WINDOW)
        assertNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "the refused report must not be sent again")
        assertNull(relaunch().resumeSubmissionAfterRestore(), "the next launch must find nothing in flight")
    }

    @Test
    fun nothingIsSentWhileAnAcceptanceCannotBeSaved() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        val accepted = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(FIRST_WINDOW, accepted.windowIdAt(0))

        ledgerWrites.failNext = 3
        accumulator.completeSubmissionAcceptance(accepted.submissionKey, FIRST_WINDOW)
        repeat(2) { assertNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS)) }
        assertEquals(0, ledgerWrites.failNext, "every attempt must first try to save the acceptance")

        val next = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(NEXT_WINDOW, next.windowIdAt(0), "the accepted report must not be sent again")
    }

    @Test
    fun aRetryDeadlineThatCouldNotBeSavedIsStillKept() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        val first = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))

        ledgerWrites.failNext = 1
        accumulator.completeSubmissionRetryable(first.submissionKey, NOW_EPOCH_MILLIS + 1)
        assertNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "the deadline has not come")

        val second = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS + 1))
        assertEquals(first.submissionKey, second.submissionKey)
        assertEquals(2, second.attempt, "a second attempt asks for the receipt before it posts")
    }

    @Test
    fun aResultLostWithTheProcessLeavesTheReportInFlightForTheNextLaunch() {
        val accumulator = accumulator()
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertTrue(accumulator.close())
        val sent = assertNotNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        ledgerWrites.failNext = 1
        accumulator.completeSubmissionAcceptance(sent.submissionKey, FIRST_WINDOW)

        val relaunched = relaunch()

        assertEquals(sent.submissionKey, relaunched.resumeSubmissionAfterRestore()?.submissionKey)
        assertNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "it must not be chosen as unsent")
    }

    /** The whole path from the Bluetooth callback, with a ledger that never accepts a write. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theRecordingAndItsEventRecordGoOnWhenNoWindowCanBeWritten() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val coordinator = EventJoinCoordinator(
            engine = engine,
            nearbyRegistry = registry,
            nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS },
            coroutineScope = backgroundScope,
            sensingCryptography = FakeSensingCryptography(),
            selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("self-proofs")),
            bindingRecordStore = BindingRecordStore(newTempRecordFile("binding-records")),
            injectedWindowAccumulator = accumulator(eventCode = NearbyEventPromotionFixture.EVENT_ID_HEX),
        )
        val records = ProofRecordStore(newTempRecordFile("proof-records"))
        wireProofRecording(coordinator, ProofRecordingBridge(records))
        joinPromotedVectorEvent(coordinator, engine, registry)

        ledgerWrites.failNext = Int.MAX_VALUE
        repeat(3) { engine.emitDetection(FIRST_ENIN, PEER_ONE, "device-$it", REPORTER) }
        assertEquals(1, ledgerWrites.attempts, "the window must have tried to open")
        val peersAtStart = records.records.single().peersVerified
        engine.emitDetection(NEXT_ENIN, PEER_TWO, "device-3", REPORTER)

        assertEquals(2, ledgerWrites.attempts, "the next window must try again")
        assertIs<ScanPhase.Recording>(assertIs<EventJoinUiState.Sensing>(coordinator.state.value).phase)
        assertEquals(peersAtStart + 1, records.records.single().peersVerified)

        coordinator.leaveEvent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    private fun assertOnlyTheNextWindowIsSaved() {
        assertEquals(listOf(NEXT_WINDOW), savedWindows())
        val signed = signer.signed.last()
        assertTrue(PEER_TWO in signed)
        assertFalse(PEER_ONE in signed, "the next window must start without the failed one's people")
        assertEquals(1, drainTriggers)
    }

    /** For a first window with neither an observation nor a draft left, after the next one was saved. */
    private fun assertTheFirstWindowIsGoneAndBlocksNothingAfterARelaunch() {
        val firstRow = FIRST_WINDOW.encodeToByteArray().toHex()
        assertTrue(firstRow in ledgerFile.readText(), "the failed window's row must still be open")

        val relaunched = relaunch()

        assertEquals(listOf(NEXT_WINDOW), savedWindows())
        assertNull(draft())
        assertFalse(firstRow in ledgerFile.readText(), "the next launch must drop the failed window's row")
        val submission = assertNotNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(NEXT_WINDOW, submission.windowIdAt(0))
        relaunched.completeSubmissionAcceptance(submission.submissionKey, NEXT_WINDOW)
        assertNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
    }

    private fun WindowObservationAccumulator.detect(enin: Long, peer: String) =
        observe(enin, peer, REPORTER, recording = true, proofId = proofId)

    private fun accumulator(
        eventCode: String = "event",
        observationDirectory: File = directory.resolve("observations"),
        withLinks: Boolean = false,
    ): WindowObservationAccumulator {
        val ids = ArrayDeque(listOf(FIRST_WINDOW, NEXT_WINDOW))
        return WindowObservationAccumulator(
            context = { WindowObservationContext(eventCode, "21".repeat(32), "22".repeat(32), 1_700_000_000L..1_900_000_000L, "ab".repeat(32)) },
            cryptography = signer,
            ledgerStore = UnsentWindowLedgerStore(ledgerFile).also { it.serialization = ledgerWrites },
            draftStore = WindowObservationDraftStore(draftFile).also { it.serialization = draftWrites },
            observationDirectory = observationDirectory,
            nowEpochSeconds = { now },
            artifactSerialization = observationWrites,
            submissionRecordStore = SubmissionRecordStore(submissionRecordFile).also {
                it.serialization = submissionRecordWrites
            },
            newWindowId = { UUID.fromString(ids.removeFirst()) },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
            onWindowClosed = { drainTriggers++ },
            reportProofLinkStore = if (withLinks) ReportProofLinkStore(ReportProofLinkStore.defaultFile(directory)) else null,
            asksBeforeSending = true,
        )
    }

    private fun relaunch() = accumulator().also { it.recoverAfterRelaunch() }

    /** Read through a store of its own, so that looking never uses up an injected failure. */
    private fun draft() = WindowObservationDraftStore(draftFile).load()

    private fun ledgerRevision() = UnsentWindowLedgerStore(ledgerFile).load()?.persistenceRevision

    private fun observations(folder: File = directory.resolve("observations")): List<File> =
        folder.listFiles().orEmpty().sortedBy { it.name }

    private fun savedWindows(folder: File = directory.resolve("observations")): List<String> =
        observations(folder).map { it.name.substringBefore("--") }

    private class FaultyWrites : StoreWriteSerialization {
        var failNext = 0
        var attempts = 0

        override fun <T> serialized(action: () -> T): T {
            attempts++
            if (failNext > 0) {
                failNext--
                throw IOException("no space left on device")
            }
            return action()
        }
    }

    private class Signer : FakeSensingCryptography(
        eventSigningPublicKeyResult = PUBLIC_KEY.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
    ) {
        val signed = mutableListOf<String>()
        var failNext = 0
        var signOtherBytesNext = 0

        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            if (failNext > 0) {
                failNext--
                throw IllegalStateException("event signing key is unavailable")
            }
            val message = if (signOtherBytesNext > 0) {
                signOtherBytesNext--
                bytes + byteArrayOf(1)
            } else {
                bytes
            }
            signed += bytes.toHex()
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(message), 1)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        const val FIRST_ENIN = 6_000_000L
        const val NEXT_ENIN = 6_000_001L
        const val NOW_EPOCH_MILLIS = 1_800_000_000_750L
        const val FIRST_WINDOW = "00112233-4455-6677-8899-aabbccddeeff"
        const val NEXT_WINDOW = "11112233-4455-6677-8899-aabbccddeeff"
        const val PUBLIC_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER_ONE = "0133333333333333333333333333333333"
        const val PEER_TWO = "0144444444444444444444444444444444"
        const val PEER_THREE = "0155555555555555555555555555555555"
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
