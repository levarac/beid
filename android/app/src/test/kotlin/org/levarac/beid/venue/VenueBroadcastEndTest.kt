package org.levarac.beid.venue

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** What the controller does when the radio says that an accepted broadcast has ended, or refuses a start. */
@OptIn(ExperimentalCoroutinesApi::class)
class VenueBroadcastEndTest {
    @get:Rule val folder = TemporaryFolder()
    private val radio = VenueTestRadio()
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private val first = venueTestPack()
    private val second = first.copy(eventIdHex = "04".repeat(32), displayName = "Next Event", container = byteArrayOf(4))
    private val imports = mutableListOf<String>()
    private val outcomes = mutableMapOf<String, VenueImportOutcome>(
        FIRST to VenueImportOutcome.Ready(first), SECOND to VenueImportOutcome.Ready(second),
    )
    /** Holds back the answers for a link until the test completes its entry. */
    private val waits = mutableMapOf<String, CompletableDeferred<Unit>>()

    private fun TestScope.controller() = VenueController(
        { link ->
            imports += link
            waits[link]?.await()
            outcomes.getValue(link)
        },
        radio, backgroundScope, clock = expiry.clock, expiry = expiry,
        openStore = {
            VenuePublicArtifactStore(File(folder.root, "saved.json")).apply {
                store(VenuePublicArtifactRecord(byteArrayOf(7), FIRST, "saved.example", 1_790_000_000_000))
            }
        },
        fileWork = Dispatchers.Unconfined,
    )

    private fun TestScope.broadcasting(): VenueController {
        val controller = controller()
        controller.useLink(FIRST)
        runCurrent()
        controller.start()
        runCurrent()
        assertTrue(controller.state.value.isBroadcasting, "precondition: it broadcasts")
        return controller
    }

    private fun TestScope.end(failure: VenueRadioFailure) {
        radio.onEnded?.invoke(failure)
        runCurrent()
    }

    @Test fun anEndedBroadcastKeepsItsPackAndWaitsForTheOperator() = runTest {
        for (failure in listOf(VenueRadioFailure.ADVERTISE_FAILED, VenueRadioFailure.BLUETOOTH_UNAVAILABLE)) {
            val controller = broadcasting()
            imports.clear()
            val starts = radio.starts

            end(failure)

            val state = controller.state.value
            assertFalse(state.isBroadcasting)
            assertFalse(state.isInterrupted, "the screen promises to resume")
            assertFalse(state.isStarting)
            assertFalse(state.isImporting)
            assertEquals(first, state.pack)
            assertEquals(VenueNotice.RADIO_FAILED, state.message)
            assertEquals(VenueRadioProblem(failure, wasBroadcasting = true), state.radioProblem)
            assertNull(expiry.armedFor, "the timer of the stop time")
            expiry.advanceTo(expiry.now + 600)
            runCurrent()
            assertEquals(emptyList(), imports, "nothing goes on by itself")
            assertEquals(starts, radio.starts)

            outcomes[FIRST] = VenueImportOutcome.Ready(first.copy(stopAtUnixSeconds = expiry.now + 300))
            controller.start()
            runCurrent()
            assertTrue(controller.state.value.isBroadcasting)
            assertNull(controller.state.value.radioProblem)
            controller.dispose()
            outcomes[FIRST] = VenueImportOutcome.Ready(first)
            expiry.setClock(1_790_294_400)
        }
    }

    /** As after a Refresh that the radio refused. */
    @Test fun aPendingPackIsReadyForTheNextStart() = runTest {
        val controller = broadcasting()
        controller.useLink(SECOND)
        runCurrent()
        assertEquals(second, controller.state.value.pendingPack, "precondition")

        end(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)

        assertEquals(second, controller.state.value.pack)
        assertNull(controller.state.value.pendingPack)
        assertEquals(second.eventIdHex, controller.state.value.linkEventIdHex)
        controller.start()
        runCurrent()
        assertEquals(SECOND, imports.last())
        assertEquals(second.container, radio.containers.last())
    }

    /** As after a check that ends at the radio: the link is imported, and the notice stays. */
    @Test fun aLinkThatIsBeingImportedIsStillImported() = runTest {
        val controller = broadcasting()
        waits[SECOND] = CompletableDeferred()
        controller.useLink(SECOND)
        runCurrent()

        end(VenueRadioFailure.ADVERTISE_FAILED)
        assertTrue(controller.state.value.isImporting)
        assertFalse(controller.state.value.isBroadcasting)
        assertProblem(controller)
        waits.getValue(SECOND).complete(Unit)
        runCurrent()

        assertFalse(controller.state.value.isImporting)
        assertEquals(second, controller.state.value.pack)
        assertNull(controller.state.value.pendingPack)
        assertProblem(controller)
        assertEquals(1, radio.starts)
        controller.start()
        runCurrent()
        assertEquals(second.container, radio.containers.last())
    }

    private fun assertProblem(controller: VenueController) {
        assertEquals(VenueNotice.RADIO_FAILED, controller.state.value.message)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.ADVERTISE_FAILED, wasBroadcasting = true), controller.state.value.radioProblem,
        )
    }

    @Test fun aStartUnderWayEndsWithTheBroadcastThatItWouldHaveReplaced() = runTest {
        val controller = broadcasting()
        for (answer in listOf(VenueImportOutcome.Ready(first), VenueImportOutcome.FetchFailed)) {
            waits[FIRST] = CompletableDeferred()
            controller.start()
            runCurrent()
            end(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
            assertFalse(controller.state.value.isStarting)
            assertFalse(controller.state.value.isImporting)
            val starts = radio.starts
            outcomes[FIRST] = answer
            waits.getValue(FIRST).complete(Unit)
            runCurrent()
            assertEquals(starts, radio.starts)
            assertEquals(VenueNotice.RADIO_FAILED, controller.state.value.message, "a late answer says nothing")

            outcomes[FIRST] = VenueImportOutcome.Ready(first)
            controller.start()
            runCurrent()
            assertTrue(controller.state.value.isBroadcasting, "precondition: it broadcasts again")
        }
        val starts = radio.starts

        radio.deferPermission = true
        controller.start()
        runCurrent()
        assertNotNull(radio.permission, "precondition: the permission request is open")
        end(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        radio.permission!!(true)
        runCurrent()

        assertEquals(starts, radio.starts)
        assertFalse(controller.state.value.isBroadcasting)
        assertEquals(VenueNotice.RADIO_FAILED, controller.state.value.message)
    }

    @Test fun aRefusedStartNamesItsCauseAndIsNotAnEndedBroadcast() = runTest {
        for (failure in VenueRadioFailure.entries) {
            radio.startResult = false
            radio.startFailure = failure
            val controller = controller()
            controller.useLink(FIRST)
            runCurrent()

            controller.start()
            runCurrent()

            assertEquals(VenueNotice.RADIO_FAILED, controller.state.value.message)
            assertEquals(VenueRadioProblem(failure, wasBroadcasting = false), controller.state.value.radioProblem)
        }
    }

    @Test fun aRefusedPermissionNamesItsCause() = runTest {
        radio.deferPermission = true
        val controller = controller()
        controller.useLink(FIRST)
        runCurrent()
        controller.start()
        runCurrent()

        radio.permission!!(false)

        assertEquals(VenueNotice.BLUETOOTH_PERMISSION, controller.state.value.message)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.PERMISSION_DENIED, wasBroadcasting = false), controller.state.value.radioProblem,
        )
    }

    /** A Refresh that fails also ends the broadcast, unless only the permission is missing: then it goes on. */
    @Test fun aRefusedRefreshTellsWhetherTheBroadcastEnded() = runTest {
        val controller = broadcasting()
        radio.startResult = false
        radio.startFailure = VenueRadioFailure.CONTAINER_REJECTED
        controller.start()
        runCurrent()
        assertFalse(controller.state.value.isBroadcasting)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.CONTAINER_REJECTED, wasBroadcasting = true), controller.state.value.radioProblem,
        )
        controller.dispose()

        radio.startResult = true
        val other = broadcasting()
        radio.deferPermission = true
        other.start()
        runCurrent()
        radio.permission!!(false)
        assertTrue(other.state.value.isBroadcasting)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.PERMISSION_DENIED, wasBroadcasting = false), other.state.value.radioProblem,
        )
        expiry.advanceTo(1_790_294_700)
        assertNull(other.state.value.radioProblem, "the check after the stop time has begun")
    }

    /** The operator pressed nothing, so the broadcast has ended and no Start has failed. */
    @Test fun aBroadcastThatCannotGoOnAfterItsStopTimeHasEnded() = runTest {
        val controller = broadcasting()
        outcomes[FIRST] = VenueImportOutcome.Ready(first.copy(stopAtUnixSeconds = 1_790_295_000))
        radio.startResult = false
        radio.startFailure = VenueRadioFailure.BLUETOOTH_UNAVAILABLE
        expiry.advanceTo(1_790_294_700)
        runCurrent()
        assertEquals(VenueNotice.RADIO_FAILED, controller.state.value.message)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.BLUETOOTH_UNAVAILABLE, wasBroadcasting = true), controller.state.value.radioProblem,
        )
        controller.dispose()

        radio.startResult = true
        outcomes[FIRST] = VenueImportOutcome.Ready(first.copy(stopAtUnixSeconds = 1_790_295_300))
        val other = broadcasting()
        radio.deferPermission = true
        expiry.advanceTo(1_790_295_300)
        runCurrent()
        radio.permission!!(false)
        assertEquals(VenueNotice.BLUETOOTH_PERMISSION, other.state.value.message)
        assertEquals(
            VenueRadioProblem(VenueRadioFailure.PERMISSION_DENIED, wasBroadcasting = true), other.state.value.radioProblem,
        )
    }

    @Test fun theProblemIsGoneOnceTheOperatorDoesSomethingElse() = runTest {
        val actions = mapOf<String, (VenueController) -> Unit>(
            "start" to { it.start() }, "link" to { it.useLink(SECOND) },
            "saved pack" to { it.checkSavedPack() }, "stop" to { it.stop() },
        )
        for ((name, act) in actions) {
            val controller = broadcasting()
            end(VenueRadioFailure.ADVERTISE_FAILED)
            assertNotNull(controller.state.value.radioProblem, "precondition")

            act(controller)

            assertNull(controller.state.value.radioProblem, name)
            runCurrent()
            assertNull(controller.state.value.radioProblem, name)
            controller.dispose()
        }
    }

    private companion object {
        const val FIRST = "https://venue.example/#first"
        const val SECOND = "https://venue.example/#second"
    }
}
