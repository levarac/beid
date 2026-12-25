package org.levarac.beid.venue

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
        val controller = VenueController(VenuePackImporter { outcome }, radio, scope, expiry = VenueTestExpiry())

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
        val controller = VenueController(VenuePackImporter { VenueImportOutcome.Ready(pack()) }, radio, scope, expiry = VenueTestExpiry())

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
        val controller = VenueController(VenuePackImporter { VenueImportOutcome.Ready(packs.getValue(it)) }, radio, scope, expiry = VenueTestExpiry())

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
    fun startWithAStopTimeThatHasComeStopsAtOnce() {
        for (stopAt in listOf(1_000L, 999L)) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = stopAt))

            assertEquals(1, setup.radio.startCalls)
            assertEquals(1, setup.radio.stopCalls)
            assertFalse(setup.state.isBroadcasting)
            assertFalse(setup.state.isStarting)
            assertEquals(VenueNotice.EXPIRED, setup.state.message)
            // Checked link, start, and one new fetch: a pack that is over is not tried in a loop.
            assertEquals(listOf(LINK_A, LINK_A, LINK_A), setup.imported)
            assertNull(setup.expiry.armedFor)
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
    fun packThatEndsBeforePermissionIsGrantedIsNotResumed() {
        val setup = ExpirySetup()
        setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
        setup.outcomes[LINK_A] = VenueImportOutcome.Ready(pack("0c", stopAt = 1_600))
        setup.radio.deferPermission = true
        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        setup.expiry.advanceTo(1_600)
        setup.radio.permission!!(true)

        assertEquals(1, setup.radio.startCalls)
        assertFalse(setup.state.isBroadcasting)
        assertFalse(setup.state.isStarting)
        assertEquals(VenueNotice.EXPIRED, setup.state.message)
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

        // LINK_A still serves the pack that has just ended.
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

        setup.expiry.advanceTo(1_300)
        setup.scope.advanceUntilIdle()

        assertEquals(listOf(LINK_A, LINK_A, LINK_B, LINK_A), setup.imported)
    }

    @Test
    fun oneFailedCheckResumesOnceThirtySecondsLater() {
        val failures = listOf(
            VenueImportOutcome.FetchFailed,
            VenueImportOutcome.VerificationFailed,
            VenueImportOutcome.NotReady("registryUnavailable"),
        )
        for (failure in failures) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.failAtTheStopTime(failure)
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
            VenueImportOutcome.LinkPackMismatch,
            VenueImportOutcome.NotReady("expired"),
            VenueImportOutcome.NotReady("noCurrentEnvelope"),
            VenueImportOutcome.NotReady("staleDefinition"),
        )
        for (answer in answers) {
            val setup = ExpirySetup()
            setup.broadcast(LINK_A, pack("0a", stopAt = 1_300))
            setup.failAtTheStopTime(answer)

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
        setup.outcomes[LINK_B] = VenueImportOutcome.VerificationFailed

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

        setup.outcomes[LINK_B] = VenueImportOutcome.VerificationFailed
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
            VenuePackImporter { outcome }, radio, scope, nowSeconds = { scope.testScheduler.currentTime / 1_000 },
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

    /** Starts at 1,000 seconds and answers each link with its entry in [outcomes]. */
    private inner class ExpirySetup {
        val scope = TestScope(StandardTestDispatcher())
        val radio = FakeRadio()
        val expiry = VenueTestExpiry(now = 1_000)
        val outcomes = mutableMapOf<String, VenueImportOutcome>()
        val imported = mutableListOf<String>()
        /** An import of a link in this map ends when the test completes its entry. */
        val waits = mutableMapOf<String, CompletableDeferred<Unit>>()
        private val importer = object : VenuePackImporter {
            override suspend fun import(link: String) = import(link) {}
            override suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome {
                imported += link
                val eventIdHex = if (link == LINK_A) "0a".repeat(32) else "0b".repeat(32)
                onProgress(VenueImportProgress(eventIdHex, VenueImportStage.CHECKING))
                waits[link]?.await()
                return outcomes.getValue(link)
            }
        }
        val controller = VenueController(
            importer,
            radio,
            scope,
            nowSeconds = { expiry.now },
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
            expiry.now = to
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

    private fun pack(id: String = "03", stopAt: Long = 2, validUntil: Long = 100_000) =
        VenuePack(id.repeat(32), "Example Event", 1, validUntil, byteArrayOf(id.toInt(16).toByte()), stopAt)

    private companion object {
        const val LINK_A = "https://example.test/#a"
        const val LINK_B = "https://example.test/#b"
    }

    private class FakeRadio : VenueRadio {
        var startCalls = 0
        var stopCalls = 0
        var startResult = true
        var deferPermission = false
        var permission: ((Boolean) -> Unit)? = null
        val containers = mutableListOf<ByteArray>()
        override fun requestPermission(completion: (Boolean) -> Unit) {
            if (deferPermission) permission = completion else completion(true)
        }
        override fun start(container: ByteArray): Boolean { startCalls++; containers += container; return startResult }
        override fun stop() { stopCalls++ }
        override fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = false
        override fun dispose() = Unit
    }
}
