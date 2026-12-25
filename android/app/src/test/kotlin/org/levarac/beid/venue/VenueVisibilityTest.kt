package org.levarac.beid.venue

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moves a real activity through its lifecycle, as the power button and a permission dialog do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
class VenueVisibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private var outcome: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
    private var wait: CompletableDeferred<Unit>? = null
    private var checks = 0
    private val controller = VenueController(
        VenuePackImporter { checks++; wait?.await(); outcome }, radio, scope, clock = expiry.clock, expiry = expiry,
    )

    @After fun close() { scope.cancel() }

    @Test fun screenStaysOnOnlyDuringABroadcastAndItsInterruption() {
        show()
        assertFalse(keepsScreenOn(), "before a link")

        wait = CompletableDeferred()
        compose.runOnIdle { controller.useLink(LINK) }
        assertFalse(keepsScreenOn(), "while a pack is loaded")
        compose.runOnIdle { wait!!.complete(Unit) }
        assertFalse(keepsScreenOn(), "before Start")

        wait = CompletableDeferred()
        compose.runOnIdle { controller.start() }
        assertFalse(keepsScreenOn(), "while Start checks the pack")
        compose.runOnIdle { wait!!.complete(Unit) }
        assertTrue(keepsScreenOn(), "during a broadcast")

        outcome = VenueImportOutcome.VerificationFailed
        compose.runOnIdle { expiry.advanceTo(1_790_294_700) }
        assertTrue(keepsScreenOn(), "while the next check is planned")

        outcome = VenueImportOutcome.LinkPackMismatch
        compose.runOnIdle { expiry.advanceTo(1_790_294_730) }
        assertFalse(controller.state.value.isInterrupted, "precondition: this answer ends the checks")
        assertFalse(keepsScreenOn(), "after a failure that ends the checks")
    }

    @Test fun screenMayTurnOffAfterStop() {
        broadcast()
        assertTrue(keepsScreenOn())

        compose.runOnIdle { controller.stop() }

        assertFalse(keepsScreenOn())
    }

    @Test fun hiddenScreenStopsTheRadioAndTheReturnChecksOnce() {
        broadcast()
        checks = 0

        moveTo(Lifecycle.State.CREATED)
        assertEquals(1, radio.stops)
        assertFalse(controller.state.value.isBroadcasting)
        assertEquals(null, expiry.armedFor)
        assertEquals(0, checks)

        moveTo(Lifecycle.State.RESUMED)
        assertEquals(1, checks)
        assertEquals(2, radio.starts)
        assertTrue(controller.state.value.isBroadcasting)
        assertEquals(1_790_294_700, expiry.armedFor)
        assertTrue(keepsScreenOn())
    }

    @Test fun pausedScreenGoesOnWithTheBroadcast() {
        broadcast()
        checks = 0

        moveTo(Lifecycle.State.STARTED)
        moveTo(Lifecycle.State.RESUMED)

        assertEquals(0, radio.stops)
        assertEquals(1, radio.starts)
        assertEquals(0, checks)
        assertTrue(controller.state.value.isBroadcasting)
    }

    private fun show() = compose.setContent { BeidAppTheme { VenueScreen(controller) } }

    private fun broadcast() {
        show()
        compose.runOnIdle { controller.useLink(LINK) }
        compose.runOnIdle { controller.start() }
        compose.runOnIdle { assertTrue(controller.state.value.isBroadcasting, "precondition: it broadcasts") }
    }

    private fun moveTo(state: Lifecycle.State) {
        compose.activityRule.scenario.moveToState(state)
    }

    private fun keepsScreenOn(): Boolean = compose.runOnIdle {
        compose.activity.findViewById<ViewGroup>(android.R.id.content).descendants.any { it.keepScreenOn }
    }

    private companion object {
        const val LINK = "https://venue.example/#test"
    }
}
