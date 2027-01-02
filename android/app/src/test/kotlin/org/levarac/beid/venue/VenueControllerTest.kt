package org.levarac.beid.venue

import android.app.Activity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VenueControllerTest {
    @Test
    fun invalidLinkWhileBroadcastingDoesNotTouchRadioLease() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val radio = FakeRadio()
        var outcome: VenueImportOutcome = VenueImportOutcome.Ready(pack())
        val controller = VenueController(VenuePackImporter { outcome }, radio, scope, clock = venueTestClock(), expiry = VenueTestExpiry())

        controller.useLink("https://example.test/#valid")
        scope.advanceUntilIdle()
        controller.start()
        scope.advanceUntilIdle()
        assertTrue(controller.state.value.isBroadcasting)

        outcome = VenueImportOutcome.LinkUnreadable
        controller.useLink("broken")
        scope.advanceUntilIdle()

        assertTrue(controller.state.value.isBroadcasting)
        assertEquals(0, radio.stopCalls)
        kotlin.test.assertNotNull(controller.state.value.message)
    }

    @Test
    fun radioStartsOnlyAfterExplicitStartAndPermission() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val radio = FakeRadio()
        val controller = VenueController(VenuePackImporter { VenueImportOutcome.Ready(pack()) }, radio, scope, clock = venueTestClock(), expiry = VenueTestExpiry())

        controller.useLink("https://example.test/#valid")
        scope.advanceUntilIdle()
        assertEquals(0, radio.startCalls)

        controller.start()
        scope.advanceUntilIdle()
        assertEquals(1, radio.startCalls)
        assertTrue(controller.state.value.isBroadcasting)
        controller.stop()
        assertFalse(controller.state.value.isBroadcasting)
    }

    @Test
    fun failedRefreshStopsTheRadioSoItMatchesTheStoppedScreen() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val radio = FakeRadio()
        val packs = mapOf(LINK_A to pack("0a"), LINK_B to pack("0b"))
        val controller = VenueController(VenuePackImporter { VenueImportOutcome.Ready(packs.getValue(it)) }, radio, scope, clock = venueTestClock(), expiry = VenueTestExpiry())

        controller.useLink(LINK_A)
        scope.advanceUntilIdle()
        controller.start()
        scope.advanceUntilIdle()
        assertTrue(controller.state.value.isBroadcasting)

        controller.useLink(LINK_B)
        scope.advanceUntilIdle()
        radio.startResult = false
        controller.start()
        scope.advanceUntilIdle()

        assertEquals(2, radio.startCalls)
        assertEquals(1, radio.stopCalls)
        val state = controller.state.value
        assertFalse(state.isBroadcasting)
        assertFalse(state.isStarting)
        assertEquals(VenueNotice.RADIO_FAILED, state.message)
    }

    @Test
    fun rejectedRefreshOfPendingLinkIsNotPromotedOnStop() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val radio = FakeRadio()
        val imported = mutableListOf<String>()
        var pendingOutcome: VenueImportOutcome = VenueImportOutcome.Ready(pack("0b"))
        val controller = VenueController(
            VenuePackImporter { link ->
                imported += link
                if (link == LINK_A) VenueImportOutcome.Ready(pack("0a")) else pendingOutcome
            },
            radio,
            scope,
            clock = venueTestClock(),
            expiry = VenueTestExpiry(),
        )

        controller.useLink(LINK_A)
        scope.advanceUntilIdle()
        controller.start()
        scope.advanceUntilIdle()
        controller.useLink(LINK_B)
        scope.advanceUntilIdle()
        assertEquals("0b".repeat(32), controller.state.value.pendingPack?.eventIdHex)

        pendingOutcome = VenueImportOutcome.NotReady("expired")
        controller.start()
        scope.advanceUntilIdle()

        var state = controller.state.value
        assertTrue(state.isBroadcasting)
        assertEquals("0a".repeat(32), state.pack?.eventIdHex)
        assertNull(state.pendingPack)
        assertEquals(VenueNotice.EXPIRED, state.message)
        assertEquals(0, radio.stopCalls)

        controller.stop()
        state = controller.state.value
        assertEquals("0a".repeat(32), state.pack?.eventIdHex)
        assertEquals("0a".repeat(32), state.linkEventIdHex)

        controller.start()
        scope.advanceUntilIdle()
        assertEquals(LINK_A, imported.last())
        assertEquals(2, radio.startCalls)
        assertTrue(controller.state.value.isBroadcasting)
        assertEquals("0a".repeat(32), controller.state.value.pack?.eventIdHex)
    }

    @Test
    fun reachedStopTimeStopsTheRadioAndKeepsThePendingPackPending() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.FetchFailed

        setup.expiry.advanceTo(1_299)
        assertTrue(setup.state.isBroadcasting)
        assertEquals(0, setup.radio.stopCalls)

        setup.expiry.advanceTo(1_300)
        // Stopped before the new fetch has an answer.
        assertEquals(1, setup.radio.stopCalls)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)

        setup.scope.advanceUntilIdle()
        val state = setup.state
        assertEquals(1, setup.radio.stopCalls)
        assertEquals(1, setup.radio.startCalls)
        assertFalse(state.isBroadcasting)
        assertFalse(state.isImporting)
        assertFalse(state.isStarting)
        assertEquals(VenueNotice.EXPIRED, state.message)
        assertEquals("0a".repeat(32), state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), state.pendingPack?.eventIdHex)
        assertEquals(LINK_A, setup.imported.last())
    }

    @Test
    fun startWithAPackThatDoesNotCoverNowStaysOffTheRadioAndChecksAgain() {
        val packs = listOf(
            pack("0a", stopAt = 1_000),
            pack("0a", stopAt = 999),
            pack("0a", startAt = 1_001, stopAt = 1_301),
        )
        for (notNow in packs) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, notNow)

            assertEquals(0, setup.radio.startCalls)
            assertEquals(1, setup.radio.stopCalls)
            assertFalse(setup.state.isBroadcasting)
            assertFalse(setup.state.isStarting)
            assertEquals(VenueNotice.EXPIRED, setup.state.message)
            // Checked link, start, one check and its one repetition: such a pack is not tried in a loop.
            assertEquals(List(4) { LINK_A }, setup.imported)
            assertEquals(1_030L, setup.expiry.armedFor)

            setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0a", stopAt = 1_300))
            setup.expiry.advanceTo(1_030)
            setup.scope.advanceUntilIdle()
            assertTrue(setup.state.isBroadcasting)
        }
    }

    @Test
    fun reachedStopTimeResumesWithTheNextValidPackAndArmsItsStopTime() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertNull(setup.state.message)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
        assertEquals(listOf<Byte>(0x0a, 0x0c), setup.radio.containers.map { it.single() })
        assertEquals(1_600L, setup.expiry.armedFor)

        setup.outcomes[LINK_A] = VenueImportOutcome.NotReady("noCurrentEnvelope")
        setup.expiry.advanceTo(1_600)
        setup.scope.advanceUntilIdle()
        assertEquals(2, setup.radio.stopCalls)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
    }

    @Test
    fun packThatEndsBeforePermissionIsGrantedIsCheckedAgainInsteadOfResumed() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.radio.deferPermission = true
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        setup.expiry.advanceTo(1_600)
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0d", stopAt = 1_900))
        setup.radio.permission!!(true)
        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)

        setup.radio.deferPermission = false
        setup.scope.advanceUntilIdle()
        assertEquals(listOf<Byte>(0x0a, 0x0d), setup.radio.containers.map { it.single() })
        assertEquals(1_900L, setup.expiry.armedFor)
    }

    @Test
    fun radioThatRefusesTheNextPackStaysStoppedAndSaysSo() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.radio.startResult = false

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertFalse(setup.state.isBroadcasting)
        assertFalse(setup.state.isStarting)
        assertEquals(VenueNotice.RADIO_FAILED, setup.state.message)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
        assertEquals(2, setup.radio.stopCalls)
        assertNull(setup.expiry.armedFor)
    }

    @Test
    fun missingPermissionAtTheResumeStaysStoppedAndSaysSo() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.radio.deferPermission = true
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        setup.radio.permission!!(false)

        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertFalse(setup.state.isStarting)
        assertEquals(VenueNotice.BLUETOOTH_PERMISSION, setup.state.message)
        assertNull(setup.expiry.armedFor)
    }

    @Test
    fun fetchAfterTheStopTimeKeepsTheEventOfTheLinkChosenLast() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        assertEquals("0b".repeat(32), setup.state.linkEventIdHex)

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals(LINK_A, setup.imported.last())
        assertEquals("0b".repeat(32), setup.state.linkEventIdHex)
    }

    @Test
    fun operatorStartAfterTheStopTimePutsThePendingPackOnTheRadio() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.FetchFailed
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        setup.controller.start()
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertEquals("0b".repeat(32), setup.state.pack?.eventIdHex)
        assertNull(setup.state.pendingPack)
        assertNull(setup.state.message)
        assertEquals(listOf<Byte>(0x0a, 0x0b), setup.radio.containers.map { it.single() })
        assertEquals(9_000L, setup.expiry.armedFor)
    }

    @Test
    fun linkBeingImportedAtTheStopTimeIsImportedAgainAfterTheResume() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf(LINK_A, LINK_A, LINK_A, LINK_B), setup.imported)
        assertTrue(setup.state.isBroadcasting)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
        assertEquals(VenueNotice.CHECKED, setup.state.message)
        assertEquals(listOf<Byte>(0x0a, 0x0c), setup.radio.containers.map { it.single() })
        assertEquals(1_600L, setup.expiry.armedFor)
    }

    @Test
    fun linkBeingImportedAtTheStopTimeIsReadyToStartWhenBroadcastingDoesNotResume() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.NotReady("noCurrentEnvelope")
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertFalse(setup.state.isBroadcasting)
        assertEquals("0b".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals(VenueNotice.CHECKED, setup.state.message)
        assertEquals(1, setup.radio.startCalls)
    }

    @Test
    fun linkBeingImportedAtTheStopTimeGetsItsOwnNoticeWhenTheOldPackIsOver() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)

        setup.outcomes[LINK_A] = VenueImportOutcome.NotReady("expired")
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals("0b".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals(VenueNotice.CHECKED, setup.state.message)
    }

    @Test
    fun linkWhoseImportEndedBeforeTheStopTimeIsNotImportedAgain() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.LinkUnreadable
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf(LINK_A, LINK_A, LINK_B, LINK_A), setup.imported)
    }

    @Test
    fun oneFailedCheckResumesOnceThirtySecondsLater() {
        val failures = listOf(
            VenueImportOutcome.FetchFailed,
            VenueImportOutcome.VerificationFailed(null),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_SOURCE_MISMATCH),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS),
            VenueImportOutcome.NotReady("registryUnavailable"),
        )
        for (failure in failures) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.failAtTheStopTime(failure)
            assertTrue(setup.state.isInterrupted, "$failure")
            assertEquals(1_330L, setup.expiry.armedFor, "$failure")
            setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))

            setup.expiry.advanceTo(1_329)
            setup.scope.advanceUntilIdle()
            assertFalse(setup.state.isBroadcasting)
            assertEquals(VenueNotice.EXPIRED, setup.state.message)
            setup.expiry.advanceTo(1_330)
            setup.scope.advanceUntilIdle()

            assertTrue(setup.state.isBroadcasting, "$failure")
            assertFalse(setup.state.isInterrupted)
            assertNull(setup.state.message)
            assertEquals(1_600L, setup.expiry.armedFor)
            setup.expiry.advanceTo(1_599)
            setup.scope.advanceUntilIdle()
            assertEquals(listOf<Byte>(0x0a, 0x0c), setup.radio.containers.map { it.single() })
            assertEquals(1, setup.radio.stopCalls)
        }
    }

    @Test
    fun failuresThatGoOnKeepTheRadioStoppedWithOneCheckEveryThirtySeconds() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.imported.clear()

        for (time in 1_301L..1_420L) {
            setup.expiry.advanceTo(time)
            setup.scope.advanceUntilIdle()
            assertFalse(setup.state.isBroadcasting)
            assertTrue(setup.state.isInterrupted)
            assertEquals(VenueNotice.EXPIRED, setup.state.message)
        }

        assertEquals(List(4) { LINK_A }, setup.imported)
        assertEquals(1, setup.radio.startCalls)
        assertEquals(1, setup.radio.stopCalls)
    }

    @Test
    fun stopAndDisposeEndTheChecksAfterAFailure() {
        for (end in listOf(VenueController::stop, VenueController::dispose)) {
            for (checkUnderWay in listOf(false, true)) {
                val setup = ExpirySetup()
                setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
                setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
                setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
                if (checkUnderWay) setup.expiry.advanceTo(1_330)

                end(setup.controller)
                setup.scope.advanceUntilIdle()
                setup.expiry.advanceTo(1_400)
                setup.scope.advanceUntilIdle()

                assertEquals(listOf(LINK_A, LINK_A, LINK_A), setup.imported)
                assertEquals(1, setup.radio.startCalls)
                assertFalse(setup.state.isInterrupted)
                assertEquals(VenueNotice.STOPPED, setup.state.message)
                assertNull(setup.expiry.armedFor)
            }
        }
    }

    @Test
    fun answersThatAnotherCheckCannotChangeEndTheChecks() {
        val answers = listOf(
            VenueImportOutcome.VerificationFailed(VenueImportFailure.DEFINITION_REJECTED),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.HANDOFF_MISMATCH),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.GATED_EVENT_UNSUPPORTED),
            VenueImportOutcome.VerificationFailed(VenueImportFailure.UNSUPPORTED_DEPLOYMENT),
            VenueImportOutcome.LinkPackMismatch,
            VenueImportOutcome.NotReady("expired"),
            VenueImportOutcome.NotReady("noCurrentEnvelope"),
            VenueImportOutcome.NotReady("envelopeRejected"),
            VenueImportOutcome.NotReady("staleDefinition"),
        )
        for (answer in answers) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.failAtTheStopTime(answer)

            assertEquals(VenueRefusal(answer, LINK_A, endedBroadcast = true), setup.state.refusal)
            assertNull(setup.expiry.armedFor, "$answer")
            assertFalse(setup.state.isInterrupted)
            assertEquals(VenueNotice.EXPIRED, setup.state.message)
        }
    }

    @Test
    fun clockSetBackBeforeTheStartOfTheEventChecksAgainWhenItStarts() {
        val setup = ExpirySetup()
        setup.setTheClockBackDuringTheCheck(to = 500, startOfTheEvent = 900)
        assertFalse(setup.state.isBroadcasting)
        assertTrue(setup.state.isInterrupted)
        assertEquals(900L, setup.expiry.armedFor)

        setup.imported.clear()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_200))
        setup.expiry.advanceTo(899)
        setup.scope.advanceUntilIdle()
        assertEquals(emptyList(), setup.imported)
        setup.expiry.advanceTo(900)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf(LINK_A), setup.imported)
        assertTrue(setup.state.isBroadcasting)
        assertFalse(setup.state.isInterrupted)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals(1_200L, setup.expiry.armedFor)
        assertEquals(listOf<Byte>(0x0a, 0x0c), setup.radio.containers.map { it.single() })
        assertEquals(1, setup.radio.stopCalls)
    }

    @Test
    fun startOfTheEventThatPassesDuringTheCheckIsCheckedAgainASecondLater() {
        val setup = ExpirySetup()
        setup.setTheClockBackDuringTheCheck(to = 905, startOfTheEvent = 900)

        assertTrue(setup.state.isInterrupted)
        assertEquals(906L, setup.expiry.armedFor)
    }

    @Test
    fun linkEnteredBeforeTheStartOfTheEventDoesNotMoveTheCheck() {
        val setup = ExpirySetup()
        setup.setTheClockBackDuringTheCheck(to = 500, startOfTheEvent = 900)
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))

        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        assertTrue(setup.state.isInterrupted)
        assertEquals(900L, setup.expiry.armedFor)

        // The outcome of the other link says nothing about the link that was broadcasting.
        setup.outcomes[LINK_B] = VenueImportOutcome.NotReady("notStarted", 700)
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertTrue(setup.state.isInterrupted)
        assertEquals(900L, setup.expiry.armedFor)
    }

    @Test
    fun checkThatIsCutOffCountsAsNoAnswerEvenAfterNotStarted() {
        val setup = ExpirySetup()
        setup.setTheClockBackDuringTheCheck(to = 500, startOfTheEvent = 900)
        setup.outcomes[LINK_B] = VenueImportOutcome.LinkUnreadable
        setup.expiry.advanceTo(600)

        setup.controller.start()
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isInterrupted)
        assertEquals(630L, setup.expiry.armedFor)
    }

    @Test
    fun stopAndDisposeEndTheWaitForTheStartOfTheEvent() {
        for (end in listOf(VenueController::stop, VenueController::dispose)) {
            val setup = ExpirySetup()
            setup.setTheClockBackDuringTheCheck(to = 500, startOfTheEvent = 900)
            assertEquals(900L, setup.expiry.armedFor)

            end(setup.controller)

            assertFalse(setup.state.isInterrupted)
            assertNull(setup.expiry.armedFor)
        }
    }

    @Test
    fun checksEndWithTheEventOfThePack() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300, validUntil = 1_360))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.expiry.advanceTo(1_330)
        setup.scope.advanceUntilIdle()
        // The last second of the event still gets its check.
        assertEquals(1_360L, setup.expiry.armedFor)
        setup.expiry.advanceTo(1_360)
        setup.scope.advanceUntilIdle()
        // The last wait is cut short to the end of the event.
        assertEquals(1_361L, setup.expiry.armedFor)

        setup.expiry.advanceTo(1_361)
        setup.scope.advanceUntilIdle()

        assertNull(setup.expiry.armedFor)
        assertFalse(setup.state.isInterrupted)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
    }

    @Test
    fun linkEnteredBetweenTheChecksWaitsAndDoesNotEndThem() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        assertEquals("0a".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)

        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.expiry.advanceTo(1_330)
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
    }

    @Test
    fun checksWaitForASlowImportOfAnotherLinkAndGoOnAfterIt() {
        for (answer in listOf(VenueImportOutcome.Ready(pack("0b", stopAt = 9_000)), VenueImportOutcome.FetchFailed)) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
            setup.outcomes[LINK_B] = answer
            val slowImport = CompletableDeferred<Unit>().also { setup.waits[LINK_B] = it }
            setup.imported.clear()
            setup.controller.useLink(LINK_B)
            setup.scope.advanceUntilIdle()

            setup.expiry.advanceTo(1_335)
            setup.scope.advanceUntilIdle()
            assertEquals(listOf(LINK_B), setup.imported)
            slowImport.complete(Unit)
            setup.scope.advanceUntilIdle()

            assertFalse(setup.state.isImporting)
            assertEquals(if (answer is VenueImportOutcome.Ready) answer.pack else null, setup.state.pendingPack)
            assertTrue(setup.state.isInterrupted)
            assertEquals(1_365L, setup.expiry.armedFor)
            setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
            setup.expiry.advanceTo(1_365)
            setup.scope.advanceUntilIdle()
            assertEquals(listOf(LINK_B, LINK_A), setup.imported)
            assertTrue(setup.state.isBroadcasting)
        }
    }

    @Test
    fun causeOfAFailedResumeStaysWhileTheOtherLinkIsImportedAgain() {
        for (answer in listOf(VenueImportOutcome.Ready(pack("0b", stopAt = 9_000)), VenueImportOutcome.FetchFailed)) {
            for (cause in listOf(VenueNotice.BLUETOOTH_PERMISSION, VenueNotice.RADIO_FAILED)) {
                val setup = ExpirySetup()
                setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
                setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
                setup.outcomes[LINK_B] = answer
                setup.radio.deferPermission = true
                setup.radio.startResult = false
                setup.controller.useLink(LINK_B)
                setup.expiry.advanceTo(1_300)
                setup.scope.advanceUntilIdle()

                setup.radio.permission!!(cause == VenueNotice.RADIO_FAILED)
                assertTrue(setup.state.isImporting)
                assertEquals(cause, setup.state.message)
                setup.scope.advanceUntilIdle()

                assertEquals(LINK_B, setup.imported.last())
                assertFalse(setup.state.isImporting)
                assertEquals(cause, setup.state.message)

                // A link the operator enters after that gets its own notice again.
                setup.controller.useLink(LINK_B)
                assertNull(setup.state.message)
                setup.scope.advanceUntilIdle()
                val own = if (answer is VenueImportOutcome.Ready) VenueNotice.CHECKED else VenueNotice.FETCH_FAILED
                assertEquals(own, setup.state.message)
            }
        }
    }

    @Test
    fun linkEnteredDuringACheckDoesNotEndTheChecks() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.outcomes[LINK_B] = VenueImportOutcome.LinkUnreadable
        setup.expiry.advanceTo(1_300)

        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.LINK_UNREADABLE, setup.state.message)

        setup.expiry.advanceTo(1_330)
        setup.scope.advanceUntilIdle()
        assertTrue(setup.state.isBroadcasting)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
    }

    @Test
    fun startWithAnotherLinkBetweenTheChecksEndsThem() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.radio.deferPermission = true
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        setup.imported.clear()

        // No check runs beside the start that waits for its permission.
        setup.expiry.advanceTo(1_400)
        setup.scope.advanceUntilIdle()
        setup.radio.permission!!(true)
        setup.expiry.advanceTo(1_500)
        setup.scope.advanceUntilIdle()

        assertEquals(emptyList(), setup.imported)
        assertEquals("0b".repeat(32), setup.state.pack?.eventIdHex)
        assertTrue(setup.state.isBroadcasting)
        assertFalse(setup.state.isInterrupted)
        assertEquals(9_000L, setup.expiry.armedFor)
    }

    @Test
    fun rejectedStartWithAnotherLinkGoesOnWithTheChecks() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_B] = VenueImportOutcome.VerificationFailed(null)

        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertEquals(VenueNotice.VERIFICATION_FAILED, setup.state.message)

        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.expiry.advanceTo(1_330)
        setup.scope.advanceUntilIdle()
        assertTrue(setup.state.isBroadcasting)
        assertEquals("0c".repeat(32), setup.state.pack?.eventIdHex)
    }

    @Test
    fun missingPermissionForAnotherLinkEndsTheChecks() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.radio.deferPermission = true
        setup.controller.start()
        setup.scope.advanceUntilIdle()

        setup.radio.permission!!(false)

        assertEquals(VenueNotice.BLUETOOTH_PERMISSION, setup.state.message)
        assertFalse(setup.state.isInterrupted)
        assertNull(setup.expiry.armedFor)
    }

    @Test
    fun startBetweenTheChecksChecksAtOnceAndGoesOnAfterAFailure() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.FetchFailed)
        setup.expiry.advanceTo(1_310)

        setup.controller.start()
        setup.scope.advanceUntilIdle()

        assertEquals(List(4) { LINK_A }, setup.imported)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
        assertEquals(1_340L, setup.expiry.armedFor)
    }

    @Test
    fun stopAndDisposeCancelTheTimer() {
        for (end in listOf(VenueController::stop, VenueController::dispose)) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            assertEquals(1_300L, setup.expiry.armedFor)

            end(setup.controller)

            assertNull(setup.expiry.armedFor)
            setup.expiry.advanceTo(1_300)
            setup.scope.advanceUntilIdle()
            assertEquals(1, setup.radio.stopCalls)
            assertEquals(1, setup.radio.startCalls)
            assertEquals(VenueNotice.STOPPED, setup.state.message)
        }
    }

    @Test
    fun stopDuringTheFetchAfterTheStopTimePreventsTheResume() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.expiry.advanceTo(1_300)
        assertTrue(setup.state.isStarting, "Stop is only enabled while a start is under way")

        setup.controller.stop()
        setup.scope.advanceUntilIdle()

        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.STOPPED, setup.state.message)
    }

    @Test
    fun refreshUnderWayAtTheStopTimeDoesNotPutThePendingPackOnTheRadio() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.FetchFailed
        setup.radio.deferPermission = true
        setup.controller.start()
        setup.scope.advanceUntilIdle()

        setup.expiry.advanceTo(1_300)
        setup.radio.permission!!(true)
        setup.scope.advanceUntilIdle()

        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
    }

    @Test
    fun refreshArmsTheNewPackAndARejectedRefreshKeepsTheEarlierStopTime() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))

        setup.outcomes[LINK_A] = VenueImportOutcome.FetchFailed
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertTrue(setup.state.isBroadcasting)
        assertEquals(1_300L, setup.expiry.armedFor)

        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertEquals(1_600L, setup.expiry.armedFor)

        setup.radio.startResult = false
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertNull(setup.expiry.armedFor)
    }

    @Test
    fun rejectedPendingPackAfterTheStopTimeSelectsTheLinkOfTheShownPackAgain() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()
        setup.outcomes[LINK_A] = VenueImportOutcome.FetchFailed
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        setup.outcomes[LINK_B] = VenueImportOutcome.VerificationFailed(null)
        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertEquals(LINK_B, setup.imported.last())
        assertNull(setup.state.pendingPack)
        assertEquals("0a".repeat(32), setup.state.pack?.eventIdHex)

        setup.controller.start()
        setup.scope.advanceUntilIdle()
        assertEquals(LINK_A, setup.imported.last())
    }

    @Test
    fun controllerStopsByItsOwnTimerWhenNoneIsInjected() {
        val scope = TestScope(StandardTestDispatcher())
        val radio = FakeRadio()
        var outcome: VenueImportOutcome = VenueImportOutcome.Ready(pack("0a", stopAt = 60))
        val controller = VenueController(
            VenuePackImporter { outcome }, radio, scope,
            VenueClock({ scope.testScheduler.currentTime }, { scope.testScheduler.currentTime }),
        )
        controller.useLink(LINK_A)
        scope.runCurrent()
        controller.start()
        scope.runCurrent()
        outcome = VenueImportOutcome.FetchFailed

        scope.advanceTimeBy(59_999)
        scope.runCurrent()
        assertTrue(controller.state.value.isBroadcasting)
        scope.advanceTimeBy(1)
        scope.runCurrent()

        assertFalse(controller.state.value.isBroadcasting)
        assertEquals(1, radio.stopCalls)
        assertEquals(VenueNotice.EXPIRED, controller.state.value.message)
    }

    /** The production timer runs here. Ten minutes are what the clock goes back in both tests. */
    @Test
    fun clockSetBackDuringABroadcastStopsTheRadioAndChecksThePackWithinASecond() {
        val setup = RealTimerSetup()
        setup.pass(100)
        setup.clockSetBy = -600

        setup.outcome = VenueImportOutcome.Ready(pack("0b", startAt = 300, stopAt = 600))
        setup.pass(1)

        assertEquals(1, setup.radio.stopCalls)
        assertEquals(listOf<Byte>(0x0a, 0x0b), setup.radio.containers.map { it.single() })
        assertTrue(setup.state.isBroadcasting)
        assertEquals("0b".repeat(32), setup.state.pack?.eventIdHex)

        // The new stop time counts from the new clock, which shows 401 seconds here.
        setup.outcome = VenueImportOutcome.NotReady("noCurrentEnvelope")
        setup.pass(198)
        assertEquals(1, setup.radio.stopCalls)
        setup.pass(1)
        assertEquals(2, setup.radio.stopCalls)
        assertFalse(setup.state.isBroadcasting)
    }

    @Test
    fun clockSetBackWhileACheckIsPlannedRunsTheCheckWithinASecond() {
        for (answer in listOf(VenueImportOutcome.FetchFailed, VenueImportOutcome.NotReady("notStarted", 1_500))) {
            val setup = RealTimerSetup()
            setup.outcome = answer
            setup.pass(300)
            assertTrue(setup.state.isInterrupted, "$answer")
            setup.pass(10)
            val checks = setup.checks

            setup.clockSetBy = -600
            setup.outcome = VenueImportOutcome.Ready(pack("0b", startAt = 600, stopAt = 900))
            setup.pass(1)

            assertEquals(checks + 1, setup.checks, "$answer")
            assertTrue(setup.state.isBroadcasting, "$answer")
        }
    }

    @Test
    fun clockSetBackDuringACheckDropsItsAnswerAndChecksOnceMore() {
        for (waitsForPermission in listOf(false, true)) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.checkAnswers += {
                if (!waitsForPermission) setup.expiry.setClock(700)
                VenueImportOutcome.Ready(pack("0c", startAt = 1_300, stopAt = 1_600))
            }
            setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0d", startAt = 600, stopAt = 900))
            setup.radio.deferPermission = waitsForPermission
            setup.imported.clear()
            setup.expiry.advanceTo(1_300)
            setup.scope.advanceUntilIdle()
            if (waitsForPermission) {
                setup.expiry.setClock(700)
                setup.radio.deferPermission = false
                setup.radio.permission!!(true)
                setup.scope.advanceUntilIdle()
            }

            assertEquals(listOf(LINK_A, LINK_A), setup.imported)
            assertEquals(listOf<Byte>(0x0a, 0x0d), setup.radio.containers.map { it.single() })
            assertEquals(900L, setup.expiry.armedFor)
        }
    }

    /** With the wrong clock the event looked over, which would have ended the checks. */
    @Test
    fun refusalForAClockThatIsPutRightDuringTheCheckDoesNotEndTheBroadcast() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.checkAnswers += { setup.expiry.setClock(1_010); VenueImportOutcome.NotReady("expired") }

        setup.expiry.setClock(200_000)
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertEquals(1_300L, setup.expiry.armedFor)
    }

    @Test
    fun clockThatChangesDuringBothAnswersLeavesOneCheckPlannedAndTheOtherLinkImported() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 9_000))
        setup.controller.useLink(LINK_B)
        setup.checkAnswers += { setup.expiry.setClock(700); setup.outcomes.getValue(LINK_A) }
        setup.checkAnswers += { setup.expiry.setClock(500); setup.outcomes.getValue(LINK_A) }
        setup.imported.clear()

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf(LINK_A, LINK_A, LINK_B), setup.imported)
        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertFalse(setup.state.isStarting)
        assertFalse(setup.state.isImporting)
        assertTrue(setup.state.isInterrupted)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
        assertEquals(530L, setup.expiry.armedFor)
    }

    @Test
    fun clockSetBackWhileTheStartWaitsForPermissionKeepsAPackOfALaterPeriodOffTheRadio() {
        val setup = ExpirySetup()
        setup.radio.deferPermission = true
        setup.broadcast(LINK_A, pack("0a", startAt = 900, stopAt = 1_200))

        setup.expiry.setClock(400)
        setup.radio.deferPermission = false
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", startAt = 300, stopAt = 600))
        setup.radio.permission!!(true)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf<Byte>(0x0c), setup.radio.containers.map { it.single() })
        assertTrue(setup.state.isBroadcasting)
        assertEquals(600L, setup.expiry.armedFor)
    }

    @Test
    fun clockChangedAfterStopOrDisposeDoesNothing() {
        for (end in listOf(VenueController::stop, VenueController::dispose)) {
            for (interrupted in listOf(false, true)) {
                val setup = RealTimerSetup()
                if (interrupted) {
                    setup.outcome = VenueImportOutcome.FetchFailed
                    setup.pass(300)
                }
                end(setup.controller)
                val (checks, stops) = setup.checks to setup.radio.stopCalls

                setup.clockSetBy = -600
                setup.pass(3_600)

                assertEquals(checks, setup.checks)
                assertEquals(1, setup.radio.startCalls)
                assertEquals(stops, setup.radio.stopCalls)
                assertEquals(VenueNotice.STOPPED, setup.state.message)
            }
        }
    }

    @Test
    fun clockChangedWhileACheckWaitsForPermissionRepeatsTheCheckAlsoWithinThePeriod() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.radio.deferPermission = true
        setup.failAtTheStopTime(VenueImportOutcome.Ready(pack("0a", startAt = 1_300, stopAt = 1_600)))
        setup.imported.clear()

        setup.expiry.setClock(1_400)
        setup.radio.permission!!(true)
        assertEquals(1, setup.radio.startCalls)
        setup.scope.advanceUntilIdle()
        assertEquals(listOf(LINK_A), setup.imported)

        setup.radio.permission!!(true)
        assertEquals(2, setup.radio.startCalls)
        assertTrue(setup.state.isBroadcasting)
    }

    @Test
    fun stopTimeThatPassesWhileTheScreenIsHiddenStartsNothingUntilTheReturn() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.imported.clear()

        setup.controller.hidden()
        assertEquals(1, setup.radio.stopCalls)
        assertFalse(setup.state.isBroadcasting)
        setup.expiry.advanceTo(1_400)
        setup.scope.advanceUntilIdle()
        assertEquals(emptyList(), setup.imported)
        assertEquals(1, setup.radio.startCalls)

        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", startAt = 1_300, stopAt = 1_600))
        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(listOf(LINK_A), setup.imported)
        assertTrue(setup.state.isBroadcasting)
        assertEquals(12, setup.radio.containers.last().single())
        assertEquals(1_600, setup.expiry.armedFor)
    }

    @Test
    fun returnWithinThePeriodResumesWithoutSayingThatThePeriodEnded() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.controller.hidden()
        setup.expiry.advanceTo(1_100)

        setup.controller.shown()
        assertNull(setup.state.message)
        assertTrue(setup.state.isImporting)
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertEquals(1_300, setup.expiry.armedFor)
    }

    @Test
    fun failedCheckWithinThePeriodSaysWhyInsteadOfThatThePeriodEnded() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.controller.hidden()
        setup.outcomes[LINK_A] = VenueImportOutcome.VerificationFailed(null)

        setup.controller.shown()
        setup.scope.advanceUntilIdle()

        assertFalse(setup.state.isBroadcasting)
        assertTrue(setup.state.isInterrupted)
        assertEquals(VenueNotice.VERIFICATION_FAILED, setup.state.message)
        assertEquals(1_030, setup.expiry.armedFor)
    }

    @Test
    fun plannedCheckWaitsForTheReturnToTheScreen() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.failAtTheStopTime(VenueImportOutcome.VerificationFailed(null))
        assertEquals(1_330, setup.expiry.armedFor)
        setup.imported.clear()

        setup.controller.hidden()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0a", startAt = 1_300, stopAt = 1_600))
        setup.expiry.advanceTo(1_350)
        setup.scope.advanceUntilIdle()
        assertEquals(emptyList(), setup.imported)
        assertEquals(1, setup.radio.startCalls)

        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(listOf(LINK_A), setup.imported)
        assertTrue(setup.state.isBroadcasting)
        assertEquals(1_600, setup.expiry.armedFor)
    }

    @Test
    fun answerThatComesWhileTheScreenIsHiddenDoesNotStartTheRadio() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0a", startAt = 1_300, stopAt = 1_600))
        val check = CompletableDeferred<Unit>().also { setup.waits[LINK_A] = it }
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()
        setup.imported.clear()

        setup.controller.hidden()
        check.complete(Unit)
        setup.scope.advanceUntilIdle()
        assertEquals(1, setup.radio.startCalls)
        assertNull(setup.expiry.armedFor)

        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(listOf(LINK_A), setup.imported)
        assertTrue(setup.state.isBroadcasting)
        assertEquals(1_600, setup.expiry.armedFor)
    }

    @Test
    fun checkCutOffByTheHiddenScreenIsNotRepeatedWhenTheClockChanges() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        val check = CompletableDeferred<Unit>().also { setup.waits[LINK_A] = it }
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()
        setup.imported.clear()

        setup.controller.hidden()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", startAt = 600, stopAt = 900))
        setup.expiry.setClock(700)
        check.complete(Unit)
        setup.scope.advanceUntilIdle()

        assertEquals(emptyList(), setup.imported)
        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
    }

    @Test
    fun returnWithAPackThatIsNotValidLeavesTheRadioStopped() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300, validUntil = 2_000))
        setup.controller.hidden()
        setup.expiry.advanceTo(2_100)
        setup.outcomes[LINK_A] = VenueImportOutcome.NotReady("expired")

        setup.controller.shown()
        setup.scope.advanceUntilIdle()

        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertFalse(setup.state.isInterrupted)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
        assertNull(setup.expiry.armedFor)
    }

    @Test
    fun returnToTheScreenAfterStopOrBeforeStartDoesNothing() {
        val setup = ExpirySetup()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0a", stopAt = 1_300))
        setup.controller.useLink(LINK_A)
        setup.scope.advanceUntilIdle()
        setup.imported.clear()
        fun hideAndReturn() {
            setup.controller.hidden()
            setup.controller.shown()
            setup.scope.advanceUntilIdle()
        }

        hideAndReturn()
        assertEquals(0, setup.radio.startCalls)
        assertEquals(VenueNotice.CHECKED, setup.state.message)
        assertEquals(emptyList(), setup.imported)

        setup.controller.start()
        setup.scope.advanceUntilIdle()
        setup.controller.stop()
        setup.imported.clear()
        hideAndReturn()
        assertEquals(1, setup.radio.startCalls)
        assertEquals(VenueNotice.STOPPED, setup.state.message)
        assertEquals(emptyList(), setup.imported)
    }

    @Test
    fun checksThatHaveEndedDoNotBeginAgainOnTheReturn() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.radio.startResult = false
        setup.failAtTheStopTime(VenueImportOutcome.Ready(pack("0a", startAt = 1_300, stopAt = 1_600)))
        assertEquals(VenueNotice.RADIO_FAILED, setup.state.message)
        setup.imported.clear()

        setup.controller.hidden()
        setup.controller.shown()
        setup.scope.advanceUntilIdle()

        assertEquals(emptyList(), setup.imported)
        assertEquals(VenueNotice.RADIO_FAILED, setup.state.message)
    }

    @Test
    fun startThatTheHiddenScreenCutsOffGoesOnAtTheReturn() {
        val setup = ExpirySetup()
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0a", stopAt = 1_300))
        setup.controller.useLink(LINK_A)
        setup.scope.advanceUntilIdle()
        val check = CompletableDeferred<Unit>().also { setup.waits[LINK_A] = it }
        setup.controller.start()
        setup.scope.advanceUntilIdle()

        setup.controller.hidden()
        check.complete(Unit)
        setup.scope.advanceUntilIdle()
        assertEquals(0, setup.radio.startCalls)
        assertFalse(setup.state.isInterrupted)

        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(1, setup.radio.startCalls)
        assertTrue(setup.state.isBroadcasting)
    }

    @Test
    fun permissionAnswerThatComesWhileTheScreenIsHiddenDoesNotStartTheRadio() {
        val setup = ExpirySetup()
        setup.radio.deferPermission = true
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))

        setup.controller.hidden()
        setup.radio.permission!!(true)
        setup.scope.advanceUntilIdle()

        assertEquals(0, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
    }

    @Test
    fun screenHiddenDuringThePermissionDialogAsksOnlyOnceAndStartsAfterTheAnswer() {
        val setup = ExpirySetup()
        setup.radio.deferPermission = true
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        assertEquals(1, setup.radio.permissionRequests)

        setup.controller.hidden()
        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(1, setup.radio.permissionRequests)
        assertEquals(0, setup.radio.startCalls)

        setup.radio.permission!!(true)
        assertEquals(1, setup.radio.startCalls)
        assertTrue(setup.state.isBroadcasting)
    }

    @Test
    fun linkBeingImportedWhenTheScreenIsHiddenIsNotLost() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 1_300))
        setup.waits[LINK_B] = CompletableDeferred()
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()

        setup.controller.hidden()
        setup.controller.shown()
        // The check cuts the import off, and hiding the screen again cuts off the check.
        setup.controller.hidden()
        setup.waits.getValue(LINK_B).complete(Unit)
        setup.controller.shown()
        setup.scope.advanceUntilIdle()

        assertTrue(setup.state.isBroadcasting)
        assertEquals("0a".repeat(32), setup.state.pack?.eventIdHex)
        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
    }

    @Test
    fun importThatEndsWhileTheScreenIsHiddenPlansNoCheck() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_B] = VenueImportOutcome.Ready(pack("0b", stopAt = 1_300))
        setup.waits[LINK_B] = CompletableDeferred()
        setup.controller.useLink(LINK_B)
        setup.scope.advanceUntilIdle()

        setup.controller.hidden()
        setup.waits.getValue(LINK_B).complete(Unit)
        setup.scope.advanceUntilIdle()

        assertEquals("0b".repeat(32), setup.state.pendingPack?.eventIdHex)
        assertNull(setup.expiry.armedFor)
        assertEquals(1, setup.radio.startCalls)
        assertTrue(setup.state.isInterrupted)
    }

    @Test
    fun clockChangedWhileTheScreenIsHiddenCountsAtTheReturn() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", startAt = 900, stopAt = 1_300))
        setup.controller.hidden()
        setup.imported.clear()
        setup.outcomes[LINK_A] = VenueImportOutcome.NotReady("notStarted", recheckAtUnixSeconds = 900)

        setup.expiry.setClock(500)
        setup.scope.advanceUntilIdle()
        assertEquals(emptyList(), setup.imported)
        assertEquals(1, setup.radio.stopCalls)

        setup.controller.shown()
        setup.scope.advanceUntilIdle()
        assertEquals(listOf(LINK_A), setup.imported)
        assertFalse(setup.state.isBroadcasting)
        assertEquals(900, setup.expiry.armedFor)
    }

    /** Broadcasts a pack for the seconds from 900 to 1,200, starting at 900, with the timer of the app. */
    private inner class RealTimerSetup {
        private val scope = TestScope(StandardTestDispatcher())
        val radio = FakeRadio()
        var outcome: VenueImportOutcome = VenueImportOutcome.Ready(pack("0a", startAt = 900, stopAt = 1_200))
        var checks = 0
        var clockSetBy = 0L
        val controller = VenueController(
            VenuePackImporter { checks++; outcome }, radio, scope,
            VenueClock(
                wallMillis = { (900 + clockSetBy) * 1_000 + scope.testScheduler.currentTime },
                sinceBootMillis = { scope.testScheduler.currentTime },
            ),
        )
        val state get() = controller.state.value

        init {
            controller.useLink(LINK_A)
            scope.runCurrent()
            controller.start()
            scope.runCurrent()
        }

        fun pass(seconds: Long) {
            scope.advanceTimeBy(seconds * 1_000)
            scope.runCurrent()
        }
    }

    /** Starts at 1,000 seconds and answers each link with its entry in [outcomes]. */
    private inner class ExpirySetup {
        val scope = TestScope(StandardTestDispatcher())
        val radio = FakeRadio()
        val expiry = VenueTestExpiry(now = 1_000)
        val outcomes = mutableMapOf<String, VenueImportOutcome>()
        val imported = mutableListOf<String>()
        /** An import of a link in this map ends when the test completes its entry. */
        val waits = mutableMapOf<String, CompletableDeferred<Unit>>()
        /** Answers for the next checks after the start. Without one a check gets the entry in [outcomes]. */
        val checkAnswers = ArrayDeque<() -> VenueImportOutcome>()
        private val importer = object : VenuePackImporter {
            override suspend fun import(link: String) = import(link) {}
            override suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome {
                imported += link
                val eventIdHex = if (link == LINK_A) "0a".repeat(32) else "0b".repeat(32)
                onProgress(VenueImportProgress(eventIdHex, VenueImportStage.CHECKING))
                waits[link]?.await()
                return outcomes.getValue(link)
            }
            override suspend fun recheck(link: String, pack: VenuePack): VenueImportOutcome {
                val answer = checkAnswers.removeFirstOrNull() ?: return import(link)
                imported += link
                return answer()
            }
        }
        val controller = VenueController(
            importer,
            radio,
            scope,
            clock = expiry.clock,
            expiry = expiry,
        )
        val state get() = controller.state.value

        /** The broadcast of [LINK_A] stops at 1,300 seconds and the check that follows gets [answer]. */
        fun failAtTheStopTime(answer: VenueImportOutcome) {
            outcomes[LINK_A] = answer
            expiry.advanceTo(1_300)
            scope.advanceUntilIdle()
        }

        /**
         * The broadcast of [LINK_A] stops at 1,300 seconds. While its check is under way the clock is set
         * back [to] an earlier time, and the check answers that the event starts at [startOfTheEvent].
         */
        fun setTheClockBackDuringTheCheck(to: Long, startOfTheEvent: Long) {
            broadcast(LINK_A, pack("0a", stopAt = 1_300))
            outcomes[LINK_A] = VenueImportOutcome.NotReady("notStarted", startOfTheEvent)
            val check = CompletableDeferred<Unit>().also { waits[LINK_A] = it }
            expiry.advanceTo(1_300)
            scope.advanceUntilIdle()
            expiry.setClock(to)
            check.complete(Unit)
            scope.advanceUntilIdle()
        }

        fun broadcast(link: String, pack: VenuePack) {
            outcomes[link] = VenueImportOutcome.Ready(pack)
            controller.useLink(link)
            scope.advanceUntilIdle()
            controller.start()
            scope.advanceUntilIdle()
        }
    }

    private fun pack(id: String = "03", stopAt: Long = 1_790_294_700, validUntil: Long = 100_000, startAt: Long = 0) =
        VenuePack(
            id.repeat(32), "Example Event", 1, validUntil, byteArrayOf(id.toInt(16).toByte()),
            startAtUnixSeconds = startAt, stopAtUnixSeconds = stopAt, bundle = byteArrayOf(),
            details = venueTestPack().details,
        )

    private companion object {
        const val LINK_A = "https://example.test/#a"
        const val LINK_B = "https://example.test/#b"
    }

    private class FakeRadio : VenueRadio {
        override var onEnded: ((VenueRadioFailure) -> Unit)? = null
        override val startFailure = VenueRadioFailure.ADVERTISE_FAILED
        var startCalls = 0
        var stopCalls = 0
        var startResult = true
        var deferPermission = false
        var permission: ((Boolean) -> Unit)? = null
        var permissionRequests = 0
        val containers = mutableListOf<ByteArray>()
        override fun setActivity(activity: Activity?) = Unit
        override fun requestPermission(completion: (Boolean) -> Unit) {
            permissionRequests++
            if (deferPermission) permission = completion else completion(true)
        }
        override fun start(container: ByteArray): Boolean { startCalls++; containers += container; return startResult }
        override fun stop() { stopCalls++ }
        override fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = false
        override fun dispose() = Unit
    }
}
