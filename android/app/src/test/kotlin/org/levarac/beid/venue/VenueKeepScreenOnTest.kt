package org.levarac.beid.venue

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueKeepScreenOnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private lateinit var controller: VenueController
    private lateinit var view: View
    private var isShown by mutableStateOf(true)

    @Before
    fun open() {
        controller = venueTestController(FakeVenueImporter(), radio, scope, File(folder.root, "venue-public-artifact.json"))
        compose.setContent {
            view = LocalView.current
            if (isShown) BeidAppTheme { VenueScreen(controller) }
        }
    }

    @After fun close() { scope.cancel() }

    @Test
    fun viewingAndCheckingAPackLeaveTheScreenAlone() {
        assertKeptOn(false)
        compose.runOnIdle { controller.useLink(VENUE_LINK) }
        assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        assertKeptOn(false)
    }

    @Test
    fun aBroadcastKeepsTheScreenOnUntilStop() {
        broadcast()
        compose.runOnIdle { controller.stop() }
        assertKeptOn(false)
    }

    @Test
    fun aRadioFailureReleasesTheScreen() {
        broadcast()
        compose.runOnIdle { radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED)) }
        assertKeptOn(false)
    }

    @Test
    fun leavingReleasesTheScreen() {
        broadcast()
        compose.runOnIdle { isShown = false }
        assertKeptOn(false)
    }

    @Test
    fun aPauseReleasesTheScreenUntilTheActivityIsResumed() {
        broadcast()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertEquals(false, view.keepScreenOn, "paused")
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertKeptOn(true)
    }

    @Test
    fun anEarlierRequestToStayOnIsNotUndone() {
        compose.runOnIdle { view.keepScreenOn = true }
        broadcast()
        compose.runOnIdle { controller.stop() }
        assertKeptOn(true)
    }

    private fun broadcast() {
        compose.runOnIdle { controller.useLink(VENUE_LINK) }
        compose.runOnIdle { controller.start() }
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        // Also waits until the screen has caught up. Without it, a check that the value is off proves nothing.
        assertKeptOn(true)
    }

    private fun assertKeptOn(expected: Boolean) = compose.runOnIdle { assertEquals(expected, view.keepScreenOn) }
}
