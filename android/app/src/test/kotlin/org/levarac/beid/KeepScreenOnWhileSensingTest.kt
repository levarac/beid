package org.levarac.beid

import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ScanPhase
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepScreenOnWhileSensingTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun theScreenStaysOnOnlyWhileASessionIsOpen() {
        val state = MutableStateFlow<EventJoinUiState>(EventJoinUiState.Idle)
        lateinit var view: View
        composeTestRule.setContent {
            view = LocalView.current
            KeepScreenOnWhileSensing(state)
        }
        composeTestRule.runOnIdle { assertEquals("before a session", false, view.keepScreenOn) }

        state.value = EventJoinUiState.Sensing(ScanPhase.Sensing)
        composeTestRule.runOnIdle { assertEquals("during a session", true, view.keepScreenOn) }

        state.value = EventJoinUiState.Idle
        composeTestRule.runOnIdle { assertEquals("after a session", false, view.keepScreenOn) }
    }
}
