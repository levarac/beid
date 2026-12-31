package org.levarac.beid.venue

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moves the real [VenueActivity] through its lifecycle, as the power button and a permission dialog do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
class VenueVisibilityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private var outcome: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
    private var wait: CompletableDeferred<Unit>? = null
    private var checks = 0
    private val controller = VenueController(
        VenuePackImporter { checks++; wait?.await(); outcome }, radio, scope, clock = expiry.clock, expiry = expiry,
    )

    private lateinit var scenario: ActivityScenario<VenueActivity>

    @After fun close() { scenario.close() }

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

        outcome = VenueImportOutcome.VerificationFailed(null)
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

    private fun show() {
        useVenueSession { VenueSession(scope, radio, controller, registryClient = null) }
        scenario = ActivityScenario.launch(VenueActivity::class.java)
    }

    private fun broadcast() {
        show()
        compose.runOnIdle { controller.useLink(LINK) }
        compose.runOnIdle { controller.start() }
        compose.runOnIdle { assertTrue(controller.state.value.isBroadcasting, "precondition: it broadcasts") }
    }

    private fun moveTo(state: Lifecycle.State) {
        scenario.moveToState(state)
    }

    private fun keepsScreenOn(): Boolean {
        compose.waitForIdle()
        var isKept = false
        scenario.onActivity { isKept = it.keepsScreenOn() }
        return isKept
    }

    private companion object {
        const val LINK = "https://venue.example/#test"
    }
}

internal fun Activity.keepsScreenOn(): Boolean =
    findViewById<ViewGroup>(android.R.id.content).descendants.any { it.keepScreenOn }

/** Every [VenueActivity] that starts from now on gets this session in place of its own. */
internal fun useVenueSession(create: () -> VenueSession) {
    val factory = viewModelFactory { initializer { create() } }
    ApplicationProvider.getApplicationContext<Application>()
        .registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            // The activity asks for its session in onCreate and then finds this one.
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is VenueActivity) ViewModelProvider(activity, factory)[VenueSession::class.java]
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
}
