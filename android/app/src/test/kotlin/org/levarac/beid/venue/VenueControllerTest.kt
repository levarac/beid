package org.levarac.beid.venue

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** From a link or a saved file to a permit. What Start does with the permit is in [VenueStartTest]. */
@OptIn(ExperimentalCoroutinesApi::class)
class VenueControllerTest {
    @get:Rule val folder = TemporaryFolder()

    private val log = mutableListOf<String>()
    private val importer = FakeVenueImporter(log)
    private val radio = VenueTestRadio(log)
    private val file by lazy { File(folder.root, "venue-public-artifact.json") }

    private fun TestScope.controller() = venueTestController(importer, radio, backgroundScope, file)

    private fun saved(): VenuePublicArtifactRecord? = VenuePublicArtifactStore(file).record

    @Test fun aLinkGoesThroughEveryStepAndDoesNotStartTheRadio() = runTest {
        val controller = controller()
        val shown = mutableListOf<VenueServingStatus>()
        val watching = launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { shown += it.status } }

        controller.useLink(VENUE_LINK)
        runCurrent()
        watching.cancel()

        assertEquals(listOf("radio stop", "fetch https://packs.example/event.cbor", "import", "evaluate"), log)
        assertEquals(
            listOf("Idle", "Acquiring", "Importing", "Evaluating", "Ready"),
            shown.map { it::class.simpleName }.fold(emptyList<String?>()) { all, next -> if (all.lastOrNull() == next) all else all + next },
        )
        assertEquals(0, radio.starts)
    }

    @Test fun everyLinkRefusalLeavesARunningBroadcastAlone() = runTest {
        val controller = controller()
        controller.useLink(VENUE_LINK)
        runCurrent()
        controller.start()
        runCurrent()
        val serving = assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        val before = log.toList()

        for (failure in VenueLinkFailure.entries) {
            importer.reading = VenueLinkReading.Refused(failure)
            controller.useLink("refused")
            runCurrent()

            assertEquals(failure, controller.state.value.linkFailure)
            assertEquals(serving, controller.state.value.status, "$failure")
            assertEquals(before, log, "$failure reached the importer or the radio")
        }
    }

    @Test fun aReadableLinkStopsTheBroadcastBeforeAnythingIsFetched() = runTest {
        val controller = controller()
        controller.useLink(VENUE_LINK)
        runCurrent()
        controller.start()
        runCurrent()
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        log.clear()
        importer.fetch = { null }

        controller.useLink(VENUE_LINK)
        assertEquals(VenueServingStatus.Acquiring, controller.state.value.status)
        assertEquals(listOf("radio stop"), log)
        runCurrent()

        assertEquals(VenueServingStatus.AcquisitionFailed, controller.state.value.status)
        assertEquals(1, radio.starts)
    }

    @Test fun aFailedDownloadKeepsTheEarlierSavedPack() = runTest {
        VenuePublicArtifactStore(file).store(savedVenueRecord("previous.example"))
        val controller = controller()
        importer.fetch = { null }

        controller.useLink(VENUE_LINK)
        runCurrent()

        assertEquals(VenueServingStatus.AcquisitionFailed, controller.state.value.status)
        assertNull(controller.state.value.linkFailure)
        assertEquals("previous.example", saved()?.sourceDescription)
        controller.checkSavedPack()
        runCurrent()
        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
    }

    @Test fun aFetchedPackIsSavedWhateverTheCheckSays() = runTest {
        val rejected = VenueImportResult.Rejected(VenueImportFailure.REGISTRY_UNAVAILABLE)
        val blocked = VenueServingDecision.Blocked(VenueServingBlock.NOT_STARTED, 1_790_294_400)
        val permitted = VenueServingDecision.Permitted(venueTestPermit())
        val cases = listOf(
            Triple(null, permitted, VenueServingStatus.Ready(venueTestPermit())),
            Triple(null, blocked, VenueServingStatus.Blocked(blocked)),
            Triple(rejected, permitted, VenueServingStatus.ImportRejected(VenueImportFailure.REGISTRY_UNAVAILABLE)),
        )
        for ((import, decision, expected) in cases) {
            VenuePublicArtifactStore(file).store(savedVenueRecord("previous.example"))
            importer.importing = { import ?: VenueImportResult.Imported(it) }
            importer.decide = { decision }
            val controller = controller()

            controller.useLink(VENUE_LINK)
            runCurrent()

            assertEquals(expected::class, controller.state.value.status::class)
            if (expected !is VenueServingStatus.Ready) assertEquals(expected, controller.state.value.status)
            val record = assertNotNull(saved(), "$expected")
            assertContentEquals(byteArrayOf(0, 1, -128), record.bundleBytes, "$expected")
            assertContentEquals(byteArrayOf(4, 5, 6), record.handoffBytes)
            assertEquals("https://packs.example/event.cbor", record.refreshSource?.bundleUrl)
            assertContentEquals(byteArrayOf(4, 5, 6), record.refreshSource?.handoffBytes)
            assertEquals(1_790_294_500_000, record.storedAtEpochMillis)
            assertEquals(SavedPackState.Saved("packs.example", 1_790_294_500_000), controller.state.value.savedPack)
        }
    }

    @Test fun theSourceNamesOnlyTheHostOfTheBundle() = runTest {
        importer.reading = VenueLinkReading.Readable(
            "https://user:secret@my_packs.example:8443/path?token=1#part", venueHandoff,
        )
        val controller = controller()

        controller.useLink(VENUE_LINK)
        runCurrent()

        assertEquals("my_packs.example", saved()?.sourceDescription)
    }

    @Test fun theSavedPackIsUnknownUntilTheFileHasBeenReadAndThenUnchecked() = runTest {
        VenuePublicArtifactStore(file).store(savedVenueRecord())
        val files = HeldFileWork()
        val controller = venueTestController(importer, radio, backgroundScope, file, files)
        runCurrent()
        assertNull(controller.state.value.savedPack)

        files.release()
        runCurrent()

        assertEquals(SavedPackState.Saved("saved.example", 1_790_000_000_000), controller.state.value.savedPack)
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertEquals(emptyList(), log)
    }

    @Test fun checkingTheSavedPackVerifiesTheStoredBytesWithoutADownload() = runTest {
        VenuePublicArtifactStore(file).store(savedVenueRecord())
        val controller = controller()
        importer.reading = VenueLinkReading.Refused(VenueLinkFailure.MISSING_BUNDLE_URL)
        controller.useLink("refused")
        runCurrent()

        controller.checkSavedPack()
        runCurrent()

        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        assertEquals(listOf("radio stop", "import", "evaluate"), log)
        assertContentEquals(byteArrayOf(7), importer.importedPacks.single().bundleBytes)
        assertContentEquals(byteArrayOf(8), importer.importedPacks.single().handoffBytes)
        assertNull(controller.state.value.linkFailure)
        assertNull(controller.state.value.linkFailure)
        assertEquals("saved.example", saved()?.sourceDescription)
    }

    @Test fun aSavedPackThatNoLongerVerifiesIsRejected() = runTest {
        VenuePublicArtifactStore(file).store(savedVenueRecord())
        importer.importing = { VenueImportResult.Rejected(VenueImportFailure.ANCHORED_RECORD_MISSING) }
        val controller = controller()

        controller.checkSavedPack()
        runCurrent()

        assertEquals(
            VenueServingStatus.ImportRejected(VenueImportFailure.ANCHORED_RECORD_MISSING),
            controller.state.value.status,
        )
    }

    @Test fun checkingDuringABroadcastChangesNothing() = runTest {
        val controller = controller()
        controller.useLink(VENUE_LINK)
        runCurrent()
        controller.start()
        runCurrent()
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        val before = log.toList()

        controller.checkSavedPack()
        runCurrent()

        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        assertEquals(before, log)
    }

    @Test fun checkingWithoutASavedPackEndsIdle() = runTest {
        val controller = controller()

        controller.checkSavedPack()
        assertEquals(VenueServingStatus.Importing, controller.state.value.status)
        runCurrent()

        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertEquals(SavedPackState.None, controller.state.value.savedPack)
    }

    @Test fun aPackThatCouldNotBeSavedIsSaidToBeUnsavedAndCanStillBeChecked() = runTest {
        assertTrue(folder.root.setWritable(false))
        try {
            val controller = controller()
            controller.useLink(VENUE_LINK)
            runCurrent()
            assertIs<VenueServingStatus.Ready>(controller.state.value.status)
            assertEquals(SavedPackState.NotSaved("packs.example"), controller.state.value.savedPack)

            controller.stop()
            controller.checkSavedPack()
            runCurrent()

            assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        } finally {
            folder.root.setWritable(true)
        }
    }

    /** The steps here ignore cancellation, as a network callback can, so their results do arrive late. */
    @Test fun aLateResultChangesNothing() = runTest {
        val takeOvers = mapOf<String, (VenueController) -> Unit>(
            "newer check" to { it.checkSavedPack() },
            "stop" to { it.stop() },
            "dispose" to { it.dispose() },
        )
        for (step in listOf("fetch", "import", "evaluate")) for ((name, takeOver) in takeOvers) {
            VenuePublicArtifactStore(file).store(savedVenueRecord())
            var finish: (() -> Unit)? = null
            suspend fun <T> late(at: String, value: T): T =
                if (step == at && finish == null) suspendCoroutine { next -> finish = { next.resume(value) } } else value
            importer.fetch = { late("fetch", venueBundle) }
            importer.importing = { late("import", VenueImportResult.Imported(it)) }
            importer.decide = { late("evaluate", VenueServingDecision.Permitted(venueTestPermit())) }
            val controller = controller()
            controller.useLink(VENUE_LINK)
            runCurrent()
            assertNotNull(finish, "precondition: $step is running")

            takeOver(controller)
            runCurrent()
            val before = controller.state.value
            val calls = log.toList()
            finish!!()
            runCurrent()

            assertEquals(before, controller.state.value, "$name during $step")
            assertEquals(calls, log, "$name during $step")
            assertEquals("saved.example", saved()?.sourceDescription, "$name during $step")
        }
    }

    @Test fun aSaveThatHasBegunSurvivesTheEndOfTheScreen() = runTest {
        val files = HeldFileWork()
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val controller = venueTestController(importer, radio, screen, file, files)
        controller.useLink(VENUE_LINK)
        runCurrent()
        assertNull(saved(), "precondition: the save waits for its turn")

        controller.dispose()
        screen.cancel()
        files.release()
        runCurrent()

        assertEquals("packs.example", saved()?.sourceDescription)
    }

    @Test fun stopDuringASaveKeepsTheSaveButShowsNoResult() = runTest {
        val files = HeldFileWork()
        val controller = venueTestController(importer, radio, backgroundScope, file, files)
        controller.useLink(VENUE_LINK)
        runCurrent()

        controller.stop()
        files.release()
        runCurrent()

        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertEquals(SavedPackState.Saved("packs.example", 1_790_294_500_000), controller.state.value.savedPack)
    }

    @Test fun theStoreIsOpenedOnceAndNeverOnTheCallersThread() = runTest {
        val opened = CopyOnWriteArrayList<Thread>()
        val executor = Executors.newSingleThreadExecutor()
        val main = CoroutineScope(executor.asCoroutineDispatcher() + Job())
        try {
            val controller = VenueController(
                importer, radio, main,
                openStore = { opened += Thread.currentThread(); VenuePublicArtifactStore(file) },
            )
            val caller = executor.submit<Thread> { controller.useLink(VENUE_LINK); Thread.currentThread() }.get(10, TimeUnit.SECONDS)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                withTimeout(10_000) { controller.state.first { !it.isChecking && it.savedPack is SavedPackState.Saved } }
            }
            assertNotEquals(caller, opened.single())
        } finally {
            main.cancel()
            executor.shutdown()
        }
    }
}
