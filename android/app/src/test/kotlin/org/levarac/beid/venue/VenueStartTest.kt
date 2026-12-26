package org.levarac.beid.venue

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** From a checked permit to the radio and back. */
@OptIn(ExperimentalCoroutinesApi::class)
class VenueStartTest {
    @get:Rule val folder = TemporaryFolder()

    private val log = mutableListOf<String>()
    private val importer = FakeVenueImporter(log)
    private val radio = VenueTestRadio(log)
    private var nowMillis = 1_790_294_500_000

    /** The lease after the one of [venueTestPermit]. */
    private val nextPermit = venueTestPermit().copy(
        container = byteArrayOf(4), startAtUnixSeconds = 1_790_294_700, stopAtUnixSeconds = 1_790_295_000,
    )

    /** Has a checked pack, and an empty log. */
    private fun TestScope.readyController(): VenueController {
        val file = File(folder.root, "venue-public-artifact.json")
        val controller = venueTestController(importer, radio, backgroundScope, file) { nowMillis }
        controller.useLink(VENUE_LINK)
        runCurrent()
        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        radio.stops = 0
        log.clear()
        return controller
    }

    @Test fun startUsesTheCheckedPermitWithoutTheNetwork() = runTest {
        val controller = readyController()

        controller.start()
        runCurrent()

        assertEquals(listOf("radio start"), log)
        assertContentEquals(byteArrayOf(3), radio.containers.single())
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        assertFalse(controller.state.value.isStarting)
    }

    @Test fun startAfterThePermitEndedEvaluatesAgainWithoutADownload() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_700_000
        importer.decide = { VenueServingDecision.Permitted(nextPermit) }

        controller.start()
        runCurrent()

        assertEquals(listOf("evaluate", "radio start"), log)
        assertContentEquals(byteArrayOf(4), radio.containers.single())
        assertEquals(VenueServingStatus.Serving(nextPermit), controller.state.value.status)
    }

    @Test fun startBeforeThePermitBeginsEvaluatesAgain() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_399_000
        importer.decide = { VenueServingDecision.Blocked(VenueServingBlock.NOT_STARTED, 1_790_294_400) }

        controller.start()
        runCurrent()

        assertEquals(listOf("evaluate"), log)
    }

    @Test fun theLastPartOfASecondBeforeTheEndIsAlreadyTooLate() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_699_001
        val asked = mutableListOf<Long>()
        importer.decide = { asked += it; VenueServingDecision.Permitted(nextPermit) }

        controller.start()
        runCurrent()

        assertEquals(1_790_294_700, asked.first())
        assertContentEquals(byteArrayOf(4), radio.containers.single())
    }

    @Test fun aPermitThatEndsWhileThePermissionDialogIsOpenIsNotUsed() = runTest {
        val controller = readyController()
        radio.deferPermission = true
        controller.start()
        runCurrent()
        assertTrue(controller.state.value.isStarting)
        nowMillis = 1_790_294_700_000
        importer.decide = { VenueServingDecision.Permitted(nextPermit) }

        radio.permission!!(true)
        runCurrent()

        assertContentEquals(byteArrayOf(4), radio.containers.single())
    }

    @Test fun aBlockFoundAtStartIsShownAndTheRadioStaysOff() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_700_000
        val blocked = VenueServingDecision.Blocked(VenueServingBlock.STALE_DEFINITION)
        importer.decide = { blocked }

        controller.start()
        runCurrent()

        assertEquals(VenueServingStatus.Blocked(blocked), controller.state.value.status)
        assertFalse(controller.state.value.isStarting)
        assertEquals(0, radio.starts)
    }

    @Test fun aPermitThatRanOutDuringTheCheckIsAskedForOnlyOnceMore() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_700_000
        importer.decide = { VenueServingDecision.Permitted(venueTestPermit()) }

        controller.start()
        runCurrent()

        assertEquals(listOf("evaluate", "evaluate"), log)
        assertEquals(
            VenueServingStatus.Blocked(VenueServingDecision.Blocked(VenueServingBlock.EXPIRED)),
            controller.state.value.status,
        )
        assertFalse(controller.state.value.isStarting)
    }

    @Test fun stopReturnsToTheSavedPackWhichMustBeCheckedBeforeTheNextStart() = runTest {
        val controller = readyController()
        controller.start()
        runCurrent()
        log.clear()

        controller.stop()

        assertEquals(
            VenueUiState(savedPack = SavedPackState.Saved("packs.example", 1_790_294_500_000)),
            controller.state.value,
        )
        controller.start()
        runCurrent()
        assertEquals(listOf("radio stop"), log)
        controller.checkSavedPack()
        runCurrent()
        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        controller.start()
        runCurrent()
        assertEquals(2, radio.starts)
    }

    @Test fun stopDuringThePermissionRequestCannotStartTheRadioLater() = runTest {
        val controller = readyController()
        radio.deferPermission = true
        controller.start()
        runCurrent()

        controller.stop()
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        radio.permission!!(true)
        runCurrent()

        assertEquals(1, radio.stops)
        assertEquals(0, radio.starts)
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
    }

    @Test fun stopDuringTheCheckAtStartCannotStartTheRadioLater() = runTest {
        val controller = readyController()
        nowMillis = 1_790_294_700_000
        val answer = CompletableDeferred<VenueServingDecision>()
        importer.decide = { answer.await() }
        controller.start()
        runCurrent()
        assertEquals(VenueServingStatus.Evaluating, controller.state.value.status)

        controller.stop()
        answer.complete(VenueServingDecision.Permitted(nextPermit))
        runCurrent()

        assertEquals(0, radio.starts)
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
    }

    @Test fun aDeniedPermissionIsSaidAndNothingStarts() = runTest {
        val controller = readyController()
        radio.deferPermission = true
        controller.start()
        runCurrent()

        radio.permission!!(false)
        runCurrent()

        assertEquals(VenueServingStatus.RadioRefused(VenueRadioFailure.PERMISSION_DENIED), controller.state.value.status)
        assertFalse(controller.state.value.isStarting)
        assertEquals(0, radio.starts)
    }

    @Test fun aRefusedStartWaitsForItsCauseAndNeverSaysThatItBroadcasts() = runTest {
        val controller = readyController()
        radio.startResult = false

        controller.start()
        runCurrent()
        assertTrue(controller.state.value.isStarting)
        assertFalse(controller.state.value.isServing)
        radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED))

        assertEquals(VenueServingStatus.RadioRefused(VenueRadioFailure.ADVERTISE_FAILED), controller.state.value.status)
        assertFalse(controller.state.value.isStarting)
        assertFalse(controller.state.value.wasInterrupted)
        assertEquals(1, radio.stops)
    }

    @Test fun aRadioFailureEndsTheBroadcastAndNeedsANewCheck() = runTest {
        val controller = readyController()
        controller.start()
        runCurrent()

        radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.BLUETOOTH_UNAVAILABLE))

        assertEquals(VenueServingStatus.RadioRefused(VenueRadioFailure.BLUETOOTH_UNAVAILABLE), controller.state.value.status)
        assertTrue(controller.state.value.wasInterrupted)
        assertEquals(1, radio.stops)
        controller.start()
        runCurrent()
        assertEquals(1, radio.starts)
        controller.checkSavedPack()
        assertFalse(controller.state.value.wasInterrupted)
        runCurrent()
        controller.start()
        runCurrent()
        assertEquals(2, radio.starts)
    }

    @Test fun aStopReportedByTheRadioEndsTheBroadcast() = runTest {
        val controller = readyController()
        controller.start()
        runCurrent()

        radio.onUpdate!!(VenueRadioUpdate.AdvertisingRequested)
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        radio.onUpdate!!(VenueRadioUpdate.Stopped)

        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertTrue(controller.state.value.wasInterrupted)
    }

    @Test fun aRadioReportWithoutABroadcastKeepsTheCheckedPack() = runTest {
        val controller = readyController()

        radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED))
        radio.onUpdate!!(VenueRadioUpdate.Stopped)

        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        assertEquals(0, radio.stops)
    }

    @Test fun nothingHappensAfterDispose() = runTest {
        val controller = readyController()
        controller.start()
        runCurrent()

        controller.dispose()
        assertEquals(1, radio.stops)
        controller.useLink(VENUE_LINK)
        controller.checkSavedPack()
        controller.start()
        controller.stop()
        controller.dispose()
        runCurrent()

        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertEquals(listOf("radio start", "radio stop"), log)
    }
}
