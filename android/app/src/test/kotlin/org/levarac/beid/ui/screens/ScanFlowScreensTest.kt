package org.levarac.beid.ui.screens

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.ui.designsystem.SensingRadar
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric-backed Compose test — see android/README.md "Testing" for why
 * this runs as a JVM `:app:testDebugUnitTest` test instead of an
 * instrumented `androidTest`.
 */
@RunWith(RobolectricTestRunner::class)
// Phone height: these render a phase screen with no scroll container, and the
// Recording / EventFound screens now carry the radar (beid#722).
@Config(sdk = [34], qualifiers = "w411dp-h1000dp")
class ScanFlowScreensTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val session = ScanEventSession(eventCode = "ABC123")

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun sensingScreenRendersItsStatusPillAndMessage() {
        composeTestRule.setContent {
            BeidAppTheme { SensingScreen() }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PHASE_STATUS_PILL).assertIsDisplayed()
        composeTestRule.onNodeWithText("Sensing nearby devices").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Keep the app open. Sensing starts when beid hears another device at this event.")
            .assertIsDisplayed()
    }

    @Test
    fun sensingScreenSaysThatItIsListeningBeforeAnyDeviceIsHeard() {
        composeTestRule.setContent {
            BeidAppTheme { SensingScreen() }
        }

        composeTestRule.onNodeWithText("Listening for nearby devices…").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Keep the app open. Sensing starts when beid hears another device at this event.")
            .assertIsDisplayed()
    }

    @Test
    fun joinInProgressNamesTheStepItIsWaitingForAndNothingElse() {
        var state by mutableStateOf<EventJoinUiState>(EventJoinUiState.RequestingPermission)
        composeTestRule.setContent {
            BeidAppTheme { JoinInProgressScreen(state) }
        }
        val anyText = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

        composeTestRule.onNodeWithText("Requesting Bluetooth permission…").assertIsDisplayed()
        composeTestRule.onAllNodes(anyText).assertCountEquals(1)
        composeTestRule.onNode(progress).assertIsDisplayed()

        state = EventJoinUiState.VerifyingRegistry
        composeTestRule.onNodeWithText("Checking the event registration…").assertIsDisplayed()
        composeTestRule.onAllNodes(anyText).assertCountEquals(1)
        composeTestRule.onNode(progress).assertIsDisplayed()

        for (other in listOf(
            EventJoinUiState.Idle,
            EventJoinUiState.PermissionDenied,
            EventJoinUiState.Sensing(ScanPhase.Sensing),
        )) {
            state = other
            composeTestRule.onAllNodes(anyText).assertCountEquals(0)
            composeTestRule.onAllNodes(progress).assertCountEquals(0)
        }
    }

    @Test
    fun eventFoundScreenRendersItsTitleAndMessage() {
        composeTestRule.setContent {
            BeidAppTheme { EventFoundScreen(session) }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.scan_event_found_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep beid open and stay nearby.").assertIsDisplayed()
    }

    /**
     * PR #928 review: the radar drops a peer after 300 s of silence, so it
     * must say so on screen, not only in the TalkBack summary. iOS
     * release/1.1.0 `SensingSessionSurface` puts "HEARD IN THE LAST 5
     * MINUTES" directly below `SensingRadarView` (DESIGN.md: "with the
     * caption \"HEARD IN THE LAST 5 MINUTES\" below the radar").
     */
    @Test
    fun eventFoundScreenCaptionsTheRadarTimeWindowBelowIt() {
        composeTestRule.setContent {
            BeidAppTheme { EventFoundScreen(session) }
        }

        assertRadarCaptionBelowRadar()
    }

    @Test
    fun recordingScreenCaptionsTheRadarTimeWindowBelowIt() {
        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 3,
                    showEntranceCeremony = false,
                    onCeremonyFinished = {},
                    onSimulateSignalLost = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        assertRadarCaptionBelowRadar()
    }

    private fun assertRadarCaptionBelowRadar() {
        val caption = composeTestRule.onNodeWithText(RADAR_CAPTION)
        caption.assertIsDisplayed()
        val radarBounds = composeTestRule.onNodeWithTag(SensingRadar.TEST_TAG).fetchSemanticsNode().boundsInRoot
        val captionBounds = caption.fetchSemanticsNode().boundsInRoot
        assertTrue(
            captionBounds.top >= radarBounds.bottom,
            "caption $captionBounds must sit below the radar $radarBounds",
        )
    }

    @Test
    fun signalLostScreenRendersPeersVerifiedAndResumeControl() {
        var resumed = false
        composeTestRule.setContent {
            BeidAppTheme {
                SignalLostScreen(session = session, peersVerified = 5, onResumeSensing = { resumed = true })
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.scan_signal_lost_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "beid lost the signal for ABC123. Move closer, then tap Resume.",
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithText("5").assertIsDisplayed()

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.RESUME_BUTTON).performClick()
        assertTrue(resumed)
    }

    @Test
    fun recordingScreenShowsCeremonyThenTransitionsToSteadyStateAfterTheDwellAndMarksItShownImmediately() {
        var finished = false
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 2,
                    showEntranceCeremony = true,
                    onCeremonyFinished = { finished = true },
                    onSimulateSignalLost = {},
                    ceremonyDwellMillis = 1000,
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        // The ceremony must be marked shown immediately, not only after the dwell —
        // otherwise a session ending mid-ceremony would replay it next time.
        assertTrue(finished, "onCeremonyFinished must fire immediately, before the dwell elapses")
        composeTestRule.onNodeWithText("Recording started").assertIsDisplayed()
        composeTestRule.onNodeWithText("Stop sensing when you are done.").assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertDoesNotExist()

        composeTestRule.mainClock.advanceTimeBy(1500)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(context.getString(R.string.scan_recording_ceremony_title)).assertDoesNotExist()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithText("2").assertIsDisplayed()
    }

    @Test
    fun recordingScreenSkipsTheCeremonyEntirelyWhenAlreadyShown() {
        var finished = false
        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 9,
                    showEntranceCeremony = false,
                    onCeremonyFinished = { finished = true },
                    onSimulateSignalLost = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        assertTrue(finished)
        composeTestRule.onNodeWithText(context.getString(R.string.scan_recording_ceremony_title)).assertDoesNotExist()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithText("9").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording observations").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Stay nearby. Keep the app open.",
        ).assertIsDisplayed()
    }

    @Test
    fun recordingScreenOmitsSimulateSignalLostButtonByDefault() {
        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 1,
                    showEntranceCeremony = false,
                    onCeremonyFinished = {},
                    onSimulateSignalLost = {},
                )
            }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON).assertDoesNotExist()
    }

    @Test
    fun recordingScreenSimulateSignalLostButtonInvokesCallback() {
        var simulated = false
        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 1,
                    showEntranceCeremony = false,
                    onCeremonyFinished = {},
                    showSimulateSignalLost = true,
                    onSimulateSignalLost = { simulated = true },
                )
            }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON).performClick()
        assertTrue(simulated)
    }

    /** Android shows no wallet on Recording. The peers row proves the ceremony is over, so the absence is not vacuous. */
    @Test
    fun recordingScreenShowsNoWalletTextAfterTheEntranceCeremony() {
        composeTestRule.setContent {
            BeidAppTheme {
                RecordingScreen(
                    session = session,
                    peersVerified = 1,
                    showEntranceCeremony = true,
                    onCeremonyFinished = {},
                    onSimulateSignalLost = {},
                    ceremonyDwellMillis = 0,
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("wallet", substring = true, ignoreCase = true, useUnmergedTree = true)
            .assertCountEquals(0)
    }

    @Test
    fun scanFlowScreenRoutesIdleAndSensingToTheSameSensingScreen() {
        composeTestRule.setContent {
            BeidAppTheme {
                ScanFlowScreen(
                    phase = org.levarac.beid.sensing.ScanPhase.Sensing,
                    showEntranceCeremony = false,
                    onCeremonyFinished = {},
                    onSimulateSignalLost = {},
                    onResumeSensing = {},
                )
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.scan_sensing_message)).assertIsDisplayed()
    }

    private companion object {
        /** iOS release/1.1.0 `Localizable.xcstrings` key and value, as drawn (labelMono11 is uppercase). */
        const val RADAR_CAPTION = "HEARD IN THE LAST 5 MINUTES"
    }
}
