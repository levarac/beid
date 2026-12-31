package org.levarac.beid.venue

import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.parallax.venue.VenuePackSaveRule

/** What the controller saves, and what it does with a saved pack. */
@OptIn(ExperimentalCoroutinesApi::class)
class VenueSavedPackTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "saved.json") }
    private val importer = Importer()
    private val radio = VenueTestRadio()
    private val expiry = VenueTestExpiry(now = 1_790_294_400)

    // backgroundScope, because runTest waits for its own children, also for work that a test holds back.
    private fun TestScope.controller(fileWork: CoroutineDispatcher = Dispatchers.Unconfined) =
        controllerIn(backgroundScope, fileWork)

    private fun controllerIn(scope: CoroutineScope, fileWork: CoroutineDispatcher) = VenueController(
        importer, radio, scope, clock = expiry.clock, expiry = expiry,
        openStore = { VenuePublicArtifactStore(file) }, fileWork = fileWork,
    )

    private fun inFile(): VenuePublicArtifactRecord? = VenuePublicArtifactStore(file).record

    private fun saveEarlier() = VenuePublicArtifactStore(file).store(
        VenuePublicArtifactRecord(byteArrayOf(7), SAVED, "saved.example", 1_790_000_000_000),
    )

    @Test fun aPackThatPassedReplacesTheSavedPackAlsoBeforeTheEventStarts() = runTest {
        val outcomes = mapOf(
            VenueImportOutcome.Ready(venueTestPack()) to VenueNotice.CHECKED,
            VenueImportOutcome.NotReady("notStarted", 1_790_294_500) to VenueNotice.NOT_STARTED,
        )
        for ((outcome, notice) in outcomes) {
            saveEarlier()
            importer.outcomes[FIRST] = outcome
            val controller = controller()

            controller.useLink(" $FIRST\n")
            runCurrent()

            assertEquals(notice, controller.state.value.message)
            assertFirstIsSaved(controller)
        }
        assertEquals(0, radio.starts)
    }

    @Test fun aRefusedPackIsNotSavedAndTheSavedPackStays() = runTest {
        importer.outcomes[FIRST] = VenueImportOutcome.LinkPackMismatch
        val empty = controller()
        empty.useLink(FIRST)
        runCurrent()
        assertNull(inFile(), "also not when there is no saved pack")
        assertEquals(SavedPackState.None, empty.state.value.savedPack)

        saveEarlier()
        val controller = controller()
        controller.useLink(FIRST)
        runCurrent()

        assertEquals(VenueNotice.LINK_PACK_MISMATCH, controller.state.value.message)
        assertEquals(SAVED, inFile()?.link)
        assertContentEquals(byteArrayOf(7), inFile()?.bundleBytes)
        assertEquals(SavedPackState.Saved("saved.example", 1_790_000_000_000), controller.state.value.savedPack)
    }

    @Test fun aPackWhoseCheckDidNotFinishIsSavedOnlyIfThereIsNoSavedPack() = runTest {
        importer.outcomes[FIRST] = VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE)
        for (prepare in listOf<() -> Unit>({ file.delete() }, { file.writeText("garbage") })) {
            prepare()
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            assertFirstIsSaved(controller)
        }

        saveEarlier()
        val controller = controller()
        controller.useLink(FIRST)
        runCurrent()

        assertEquals(SAVED, inFile()?.link)
        assertEquals(SavedPackState.Saved("saved.example", 1_790_000_000_000), controller.state.value.savedPack)
    }

    /** The answer is there before the file has been read, and the file does hold a pack. */
    @Test fun aPackWhoseCheckDidNotFinishDoesNotReplaceAPackThatIsNotKnownYet() = runTest {
        saveEarlier()
        importer.outcomes[FIRST] = VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE)
        val files = HeldFileWork()
        val controller = controller(files)
        controller.useLink(FIRST)
        runCurrent()
        assertNull(controller.state.value.savedPack, "precondition: the file has not been read")

        files.release()
        runCurrent()

        assertEquals(SAVED, inFile()?.link)
        assertEquals(SavedPackState.Saved("saved.example", 1_790_000_000_000), controller.state.value.savedPack)
    }

    @Test fun aPackWhoseCheckDidNotFinishDoesNotReplaceOneThatIsOnlyInMemory() = runTest {
        assertTrue(folder.root.setWritable(false))
        try {
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            assertEquals(SavedPackState.NotSaved("packs.example"), controller.state.value.savedPack)
            importer.outcomes[SECOND] = VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE)

            controller.useLink(SECOND)
            runCurrent()
            controller.checkSavedPack()
            runCurrent()

            assertEquals("check saved $FIRST [0, 1, -128]", importer.log.last())
        } finally {
            folder.root.setWritable(true)
        }
    }

    @Test fun afterAFailedDownloadOrARefusedPackTheSavedPackCanBeChecked() = runTest {
        saveEarlier()
        val failures = mapOf<() -> Unit, VenueNotice>(
            { importer.served.remove(FIRST); Unit } to VenueNotice.FETCH_FAILED,
            { importer.served[FIRST] = byteArrayOf(5) } to VenueNotice.VERIFICATION_FAILED,
        )
        importer.outcomes[FIRST] = VenueImportOutcome.VerificationFailed(VenueImportFailure.DEFINITION_REJECTED)
        for ((prepare, notice) in failures) {
            prepare()
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            assertEquals(notice, controller.state.value.message)

            controller.checkSavedPack()
            runCurrent()

            assertEquals("check saved $SAVED [7]", importer.log.last(), "$notice")
            assertEquals(VenueNotice.CHECKED, controller.state.value.message)
            assertNotNull(controller.state.value.pack)
        }
    }

    /** The answers of shared, through the adapter. Every reason is written out, so a new one has to be put here too. */
    @Test fun everyAnswerOfTheCheckHasItsSaveRule() {
        val refused = VenuePackSaveRule.NEVER
        val unfinished = VenuePackSaveRule.IF_NONE_IS_SAVED
        val failures = mapOf(
            VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS to refused,
            VenueImportFailure.HANDOFF_MISMATCH to refused,
            VenueImportFailure.UNSUPPORTED_DEPLOYMENT to refused,
            VenueImportFailure.REGISTRY_UNAVAILABLE to unfinished,
            VenueImportFailure.REGISTRY_SOURCE_MISMATCH to refused,
            VenueImportFailure.ANCHORED_RECORD_MISSING to refused,
            VenueImportFailure.DEFINITION_REJECTED to refused,
            VenueImportFailure.GATED_EVENT_UNSUPPORTED to refused,
        )
        assertEquals(VenueImportFailure.entries.toSet(), failures.keys)
        for ((failure, rule) in failures) {
            assertEquals(rule, VenueImportOutcome.VerificationFailed(failure).saveRule(broadcastWasStarted = false), "$failure")
        }
        assertEquals(unfinished, VenueImportOutcome.VerificationFailed(null).saveRule(broadcastWasStarted = false), "an unknown code")

        val reasons = mapOf(
            "notStarted" to VenuePackSaveRule.ALWAYS,
            "expired" to refused,
            "noCurrentEnvelope" to refused,
            "envelopeRejected" to refused,
            "staleDefinition" to refused,
            "clockUnavailable" to unfinished,
            "registryUnavailable" to unfinished,
            "somethingNew" to unfinished,
        )
        for ((reason, rule) in reasons) assertEquals(rule, VenueImportOutcome.NotReady(reason).saveRule(broadcastWasStarted = false), reason)

        assertEquals(VenuePackSaveRule.ALWAYS, VenueImportOutcome.Ready(venueTestPack()).saveRule(broadcastWasStarted = false))
        assertEquals(refused, VenueImportOutcome.LinkPackMismatch.saveRule(broadcastWasStarted = false))
        for (outcome in NOTHING_DOWNLOADED) assertNull(outcome.saveRule(broadcastWasStarted = false), "$outcome")
    }

    @Test fun duringABroadcastTheAdapterAllowsOnlyAPackThatCanBeBroadcast() {
        assertEquals(VenuePackSaveRule.ALWAYS, VenueImportOutcome.Ready(venueTestPack()).saveRule(broadcastWasStarted = true))
        val others = VenueImportFailure.entries.map { VenueImportOutcome.VerificationFailed(it) } +
            listOf("notStarted", "expired", "registryUnavailable", "somethingNew").map { VenueImportOutcome.NotReady(it) } +
            VenueImportOutcome.VerificationFailed(null) + VenueImportOutcome.LinkPackMismatch
        for (outcome in others) assertEquals(VenuePackSaveRule.NEVER, outcome.saveRule(broadcastWasStarted = true), "$outcome")
        for (outcome in NOTHING_DOWNLOADED) assertNull(outcome.saveRule(broadcastWasStarted = true), "$outcome")
    }

    private fun assertFirstIsSaved(controller: VenueController) {
        val record = assertNotNull(inFile())
        assertContentEquals(byteArrayOf(0, 1, -128), record.bundleBytes)
        assertEquals("https://venue.example/#first", record.link)
        assertEquals("packs.example", record.sourceDescription)
        assertEquals(1_790_294_400_000, record.storedAtEpochMillis)
        assertEquals(SavedPackState.Saved("packs.example", 1_790_294_400_000), controller.state.value.savedPack)
    }

    @Test fun aFailedDownloadKeepsTheEarlierSavedPack() = runTest {
        saveEarlier()
        importer.served.remove(FIRST)
        val controller = controller()

        controller.useLink(FIRST)
        runCurrent()

        assertEquals(VenueNotice.FETCH_FAILED, controller.state.value.message)
        assertEquals(SAVED, inFile()?.link)
        assertEquals(SavedPackState.Saved("saved.example", 1_790_000_000_000), controller.state.value.savedPack)
    }

    /** The check here ignores cancellation, as a network callback can, so its answer does arrive late. */
    @Test fun aReplacedRequestSavesNothing() = runTest {
        importer.served.remove(SECOND)
        val takeOvers = mapOf<String, (VenueController) -> Unit>(
            "newer link" to { it.useLink(SECOND) },
            "stop" to { it.stop() },
            "dispose" to { it.dispose() },
        )
        for ((name, takeOver) in takeOvers) {
            saveEarlier()
            var finish: (() -> Unit)? = null
            importer.beforeAnswer = { link ->
                if (link == FIRST) suspendCoroutine { next -> finish = { next.resume(Unit) } }
            }
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()

            takeOver(controller)
            runCurrent()
            assertNotNull(finish, "precondition: the check is under way").invoke()
            runCurrent()

            assertEquals(SAVED, inFile()?.link, name)
        }
    }

    @Test fun duringABroadcastOnlyAPackThatBecomesPendingIsSavedAndNotOneThatIsTooEarly() = runTest {
        val controller = broadcasting()

        for (outcome in listOf(VenueImportOutcome.LinkPackMismatch, VenueImportOutcome.NotReady("notStarted", 1_790_294_500))) {
            importer.outcomes[SECOND] = outcome
            controller.useLink(SECOND)
            runCurrent()
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(FIRST, inFile()?.link, "$outcome")
        }

        importer.outcomes[SECOND] = VenueImportOutcome.Ready(venueTestPack())
        controller.useLink(SECOND)
        runCurrent()

        assertTrue(controller.state.value.isBroadcasting)
        assertNotNull(controller.state.value.pendingPack)
        assertEquals(SECOND, inFile()?.link)
        assertContentEquals(byteArrayOf(2), inFile()?.bundleBytes)
    }

    @Test fun duringAnInterruptionOnlyAPackThatBecomesPendingIsSaved() = runTest {
        val controller = broadcasting()
        importer.recheckOutcome = VenueImportOutcome.FetchFailed
        expiry.advanceTo(1_790_294_700)
        runCurrent()
        assertTrue(controller.state.value.isInterrupted, "precondition: the next check is planned")

        importer.outcomes[SECOND] = VenueImportOutcome.NotReady("notStarted", 1_790_294_900)
        controller.useLink(SECOND)
        runCurrent()
        assertTrue(controller.state.value.isInterrupted)
        assertEquals(FIRST, inFile()?.link)

        importer.outcomes[SECOND] = VenueImportOutcome.Ready(venueTestPack())
        controller.useLink(SECOND)
        runCurrent()
        assertNotNull(controller.state.value.pendingPack)
        assertEquals(SECOND, inFile()?.link)
    }

    @Test fun whileTheScreenHidesABroadcastAPackThatIsTooEarlyIsNotSaved() = runTest {
        val controller = broadcasting()
        val answer = CompletableDeferred<Unit>()
        importer.beforeAnswer = { answer.await() }
        importer.outcomes[SECOND] = VenueImportOutcome.NotReady("notStarted", 1_790_294_500)
        controller.useLink(SECOND)
        runCurrent()

        controller.hidden()
        answer.complete(Unit)
        runCurrent()

        assertEquals(VenueNotice.NOT_STARTED, controller.state.value.message)
        assertEquals(FIRST, inFile()?.link)
    }

    @Test fun theSavedPackIsUnknownUntilTheFileHasBeenRead() = runTest {
        val states = mapOf<() -> Unit, SavedPackState>(
            { file.delete(); Unit } to SavedPackState.None,
            { file.writeText("garbage") } to SavedPackState.Unreadable,
            { saveEarlier() } to SavedPackState.Saved("saved.example", 1_790_000_000_000),
        )
        for ((prepare, expected) in states) {
            prepare()
            val files = HeldFileWork()
            val controller = controller(files)
            runCurrent()
            assertNull(controller.state.value.savedPack, "$expected")

            files.release()
            runCurrent()

            val link = SAVED.takeIf { expected.hasPack }
            assertEquals(VenueUiState(savedPack = expected, savedPackLink = link), controller.state.value)
        }
        assertEquals(emptyList(), importer.log)
    }

    @Test fun aPackThatCouldNotBeSavedIsSaidToBeUnsavedAndCanStillBeChecked() = runTest {
        assertTrue(folder.root.setWritable(false))
        try {
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            assertEquals(SavedPackState.NotSaved("packs.example"), controller.state.value.savedPack)

            controller.checkSavedPack()
            runCurrent()

            assertEquals("check saved $FIRST [0, 1, -128]", importer.log.last())
            assertEquals(VenueNotice.CHECKED, controller.state.value.message)
        } finally {
            folder.root.setWritable(true)
        }
    }

    @Test fun checkingTheSavedPackLoadsItWithoutADownloadAndWithoutTheRadio() = runTest {
        saveEarlier()
        val controller = controller()

        controller.checkSavedPack()
        assertTrue(controller.state.value.isImporting)
        runCurrent()

        assertEquals(listOf("check saved $SAVED [7]"), importer.log)
        assertEquals(
            VenueUiState(
                pack = importer.pack, linkEventIdHex = "03".repeat(32), message = VenueNotice.CHECKED, isChecked = true,
                savedPack = SavedPackState.Saved("saved.example", 1_790_000_000_000), savedPackLink = SAVED,
            ),
            controller.state.value,
        )
        assertEquals(0, radio.starts)
        assertEquals(SAVED, inFile()?.link)
    }

    /** Also not the pack of a link that was loaded before: the operator asked for the saved one. */
    @Test fun aSavedPackThatDoesNotPassIsExplainedAndNothingCanBeStarted() = runTest {
        val outcomes = mapOf(
            VenueImportOutcome.VerificationFailed(null) to VenueNotice.VERIFICATION_FAILED,
            VenueImportOutcome.LinkPackMismatch to VenueNotice.LINK_PACK_MISMATCH,
            VenueImportOutcome.NotReady("notStarted", 1_790_294_500) to VenueNotice.NOT_STARTED,
            VenueImportOutcome.NotReady("staleDefinition") to VenueNotice.EVENT_UPDATED,
        )
        for ((outcome, notice) in outcomes) {
            importer.outcomes[FIRST] = VenueImportOutcome.Ready(venueTestPack())
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            assertNotNull(controller.state.value.pack, "precondition: a pack is loaded")
            importer.outcomes[FIRST] = outcome

            controller.checkSavedPack()
            runCurrent()

            assertEquals(notice, controller.state.value.message)
            assertNull(controller.state.value.pack, "$notice")
            assertFalse(controller.state.value.isImporting)
            assertEquals(FIRST, inFile()?.link, "the file stays")
            val calls = importer.log.toList()
            controller.start()
            runCurrent()
            assertEquals(calls, importer.log, "$notice")
        }
        assertEquals(0, radio.starts)
    }

    @Test fun checkingWithoutASavedPackEndsWithoutAnAnswer() = runTest {
        val controller = controller()

        controller.checkSavedPack()
        runCurrent()

        assertEquals(VenueUiState(savedPack = SavedPackState.None), controller.state.value)
        assertEquals(emptyList(), importer.log)
    }

    @Test fun checkingTheSavedPackDoesNothingWhileSomethingElseIsUnderWay() = runTest {
        val situations = mapOf<String, (VenueController) -> Unit>(
            "import" to { importer.beforeAnswer = { CompletableDeferred<Unit>().await() }; it.useLink(SECOND) },
            "check at start" to { importer.beforeAnswer = { CompletableDeferred<Unit>().await() }; it.start() },
            "permission request" to { radio.deferPermission = true; it.start() },
            "start held by the hidden screen" to { radio.deferPermission = true; it.start(); runCurrent(); it.hidden() },
            "broadcast" to { it.start() },
            "interruption" to { it.start(); runCurrent(); it.hidden() },
            "check during an interruption" to {
                it.start()
                runCurrent()
                it.hidden()
                importer.beforeAnswer = { CompletableDeferred<Unit>().await() }
                it.shown()
            },
        )
        for ((name, enter) in situations) {
            importer.beforeAnswer = {}
            radio.deferPermission = false
            radio.permission = null
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()
            enter(controller)
            runCurrent()
            val (state, calls, starts) = Triple(controller.state.value, importer.log.toList(), radio.starts)

            controller.checkSavedPack()
            runCurrent()

            assertEquals(state, controller.state.value, name)
            assertEquals(calls, importer.log, name)
            assertEquals(starts, radio.starts, name)
            if (name == "start held by the hidden screen") {
                controller.shown()
                runCurrent()
                assertTrue(controller.state.value.isStarting, "the held Start goes on")
            }
        }
    }

    @Test fun startDownloadsForALinkButNotForASavedPackAlsoAfterStop() = runTest {
        saveEarlier()
        val controller = controller()
        controller.checkSavedPack()
        runCurrent()
        repeat(2) {
            importer.log.clear()
            controller.start()
            runCurrent()
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(listOf("check saved $SAVED [7]"), importer.log)
            controller.stop()
        }

        controller.useLink(FIRST)
        runCurrent()
        repeat(2) {
            importer.log.clear()
            controller.start()
            runCurrent()
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(listOf("download $FIRST"), importer.log)
            controller.stop()
        }
    }

    /** A link that is only too early does not replace the loaded pack, but its pack is in the file now. */
    @Test fun aSavedPackKeepsItsBytesWhenTheFileGetsAnotherPack() = runTest {
        saveEarlier()
        val controller = controller()
        controller.checkSavedPack()
        runCurrent()
        importer.outcomes[SECOND] = VenueImportOutcome.NotReady("notStarted", 1_790_294_500)
        controller.useLink(SECOND)
        runCurrent()
        assertEquals(SECOND, inFile()?.link, "precondition")
        importer.log.clear()

        controller.start()
        runCurrent()

        assertEquals(listOf("check saved $SAVED [7]"), importer.log)
    }

    @Test fun aStartHeldByTheHiddenScreenStillDoesNotDownloadForASavedPack() = runTest {
        saveEarlier()
        val controller = controller()
        controller.checkSavedPack()
        runCurrent()
        val answer = CompletableDeferred<Unit>()
        importer.beforeAnswer = { answer.await() }
        controller.start()
        runCurrent()
        controller.hidden()
        importer.beforeAnswer = {}
        importer.log.clear()

        controller.shown()
        runCurrent()

        assertTrue(controller.state.value.isBroadcasting)
        assertEquals(listOf("check saved $SAVED [7]"), importer.log)
    }

    @Test fun aRejectedPendingPackSelectsTheEarlierPackWithItsOrigin() = runTest {
        for (isSaved in listOf(true, false)) {
            importer.outcomes[SECOND] = VenueImportOutcome.Ready(venueTestPack())
            saveEarlier()
            val controller = controller()
            if (isSaved) controller.checkSavedPack() else controller.useLink(FIRST)
            runCurrent()
            controller.start()
            runCurrent()
            controller.useLink(SECOND)
            runCurrent()
            assertNotNull(controller.state.value.pendingPack, "precondition")
            importer.outcomes[SECOND] = VenueImportOutcome.VerificationFailed(null)
            importer.log.clear()
            controller.start()
            runCurrent()
            assertNull(controller.state.value.pendingPack)
            assertEquals(listOf("download $SECOND"), importer.log)
            controller.stop()
            importer.log.clear()

            controller.start()
            runCurrent()

            assertEquals(listOf(if (isSaved) "check saved $SAVED [7]" else "download $FIRST"), importer.log)
            assertTrue(controller.state.value.isBroadcasting)
            controller.stop()
        }
    }

    @Test fun anInterruptedBroadcastOfASavedPackIsCheckedAgainAndGoesOn() = runTest {
        saveEarlier()
        val controller = controller()
        controller.checkSavedPack()
        runCurrent()
        controller.start()
        runCurrent()
        importer.log.clear()

        controller.hidden()
        controller.shown()
        runCurrent()

        assertEquals(listOf("recheck $SAVED"), importer.log)
        assertTrue(controller.state.value.isBroadcasting)
    }

    @Test fun aSaveThatHasBegunSurvivesTheEndOfTheScreen() = runTest {
        val files = HeldFileWork()
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val controller = controllerIn(screen, files)
        controller.useLink(FIRST)
        runCurrent()
        assertNull(inFile(), "precondition: the save waits for its turn")

        controller.dispose()
        screen.cancel()
        files.release()
        runCurrent()

        assertEquals(FIRST, inFile()?.link)
    }

    @Test fun aCheckRightAfterAnImportGetsThePackThatIsStillBeingSaved() = runTest {
        saveEarlier()
        val files = HeldFileWork()
        val controller = controller(files)
        controller.useLink(FIRST)
        runCurrent()

        controller.checkSavedPack()
        files.release()
        runCurrent()
        files.release()
        runCurrent()

        assertEquals("check saved $FIRST [0, 1, -128]", importer.log.last())
        assertEquals(SavedPackState.Saved("packs.example", 1_790_294_400_000), controller.state.value.savedPack)
    }

    @Test fun theStoreIsOpenedOnceAndOnlyByTheFileWork() = runTest {
        val files = HeldFileWork()
        var opened = 0
        val controller = VenueController(
            importer, radio, backgroundScope, clock = expiry.clock, expiry = expiry,
            openStore = { opened++; assertTrue(files.isRunning); VenuePublicArtifactStore(file) }, fileWork = files,
        )
        controller.useLink(FIRST)
        runCurrent()
        assertEquals(0, opened)

        repeat(3) { files.release(); runCurrent(); controller.checkSavedPack(); runCurrent() }

        assertEquals(1, opened)
    }

    private fun TestScope.broadcasting(): VenueController {
        val controller = controller()
        controller.useLink(FIRST)
        runCurrent()
        controller.start()
        runCurrent()
        assertTrue(controller.state.value.isBroadcasting, "precondition: it broadcasts")
        assertEquals(FIRST, inFile()?.link, "precondition: its pack is saved")
        return controller
    }

    /** Writes every question down in [log]. A link without an entry in [served] cannot be downloaded. */
    private class Importer : VenuePackImporter {
        val pack = venueTestPack()
        val log = mutableListOf<String>()
        val served = mutableMapOf(FIRST to byteArrayOf(0, 1, -128), SECOND to byteArrayOf(2))
        val outcomes = mutableMapOf<String, VenueImportOutcome>()
        var recheckOutcome: VenueImportOutcome = VenueImportOutcome.Ready(pack)
        var beforeAnswer: suspend (link: String) -> Unit = {}

        override suspend fun import(link: String) = import(link) {}

        override suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome {
            log += "download $link"
            val bytes = served[link] ?: return VenueImportOutcome.FetchFailed
            onProgress(VenueImportProgress(pack.eventIdHex, VenueImportStage.CHECKING, VenueFetchedBundle(bytes, "packs.example")))
            return answer(link)
        }

        override suspend fun importSaved(
            link: String, bundle: ByteArray, onProgress: (VenueImportProgress) -> Unit,
        ): VenueImportOutcome {
            log += "check saved $link ${bundle.toList()}"
            onProgress(VenueImportProgress(pack.eventIdHex, VenueImportStage.CHECKING))
            return answer(link)
        }

        override suspend fun recheck(link: String, pack: VenuePack): VenueImportOutcome {
            log += "recheck $link"
            beforeAnswer(link)
            return recheckOutcome
        }

        private suspend fun answer(link: String): VenueImportOutcome {
            beforeAnswer(link)
            return outcomes[link] ?: VenueImportOutcome.Ready(pack)
        }
    }

    /** File work that waits until the test lets it happen. It ignores cancellation, like a file that is being written. */
    internal class HeldFileWork : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()
        var isRunning = false
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }

        fun release() {
            isRunning = true
            while (waiting.isNotEmpty()) waiting.removeFirst().run()
            isRunning = false
        }
    }

    private companion object {
        const val FIRST = "https://venue.example/#first"
        const val SECOND = "https://venue.example/#second"
        const val SAVED = "https://venue.example/#saved"
        val NOTHING_DOWNLOADED = listOf(
            VenueImportOutcome.LinkUnreadable, VenueImportOutcome.BundleAddressMissing,
            VenueImportOutcome.BundleAddressUnsupported, VenueImportOutcome.FetchFailed,
        )
    }
}
