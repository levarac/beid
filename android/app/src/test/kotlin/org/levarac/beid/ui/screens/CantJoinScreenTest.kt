package org.levarac.beid.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.OwnerKeyStorageFailure
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The refused join on Sensing details (iOS `SensingCantJoinView`): what it says, and where its parts stand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CantJoinScreenTest {
    @get:Rule val compose = createComposeRule()

    private val network = EventJoinUiState.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED)
    private var state by mutableStateOf(EventJoinScreenState(sessionState = network))
    private var openedSettings = 0
    private var openedBluetoothSettings = 0

    private fun show(shown: EventJoinUiState, eventName: String? = null, fontScale: Float = 1f) {
        state = EventJoinScreenState(sessionState = shown, refusedEventName = eventName)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme {
                    SensingDetailsContent(
                        state = state,
                        onOpenSettings = { openedSettings++ },
                        onOpenBluetoothSettings = { openedBluetoothSettings++ },
                        onSimulateSignalLost = {},
                        onResumeSensing = {},
                    )
                }
            }
        }
    }

    private fun allTexts(): List<String> = compose
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        .flatMap { it.config[SemanticsProperties.Text] }.map { it.text }

    private fun codeEntry() = compose.onNodeWithContentDescription("Enter event code instead")

    @Test fun everyReasonHasItsTitleAndItsMessage() {
        val unverified = "Couldn't verify this event"
        val expected = mapOf(
            EventJoinFailureReason.NETWORK_REQUIRED to listOf(
                "No network connection",
                "beid needs a connection to verify this event, and couldn't reach the network. Check your connection and try again.",
            ),
            EventJoinFailureReason.EVENT_NOT_FOUND to listOf(
                "Code not registered",
                "No event is registered for that code. Check it with the event organizer.",
            ),
            EventJoinFailureReason.CODE_MISMATCH to listOf(
                "Code mismatch",
                "That code didn't match the event beid found. Check that you have the whole code.",
            ),
            EventJoinFailureReason.EVENT_NOT_ACTIVE to listOf("Event not open", "That event isn't open to join right now."),
            EventJoinFailureReason.VERIFICATION_FAILED to
                listOf(unverified, "beid couldn't verify that event. Check the code with the event organizer."),
            EventJoinFailureReason.UNKNOWN to
                listOf(unverified, "beid couldn't join that event. Check the code and try again."),
        )
        assertEquals(EventJoinFailureReason.entries.toSet(), expected.keys)
        show(network, eventName = "Community meetup")
        for ((reason, words) in expected) {
            state = state.copy(sessionState = EventJoinUiState.JoinFailed(reason))
            compose.waitForIdle()
            assertEquals(listOf("Community meetup", "WHY") + words, allTexts(), "$reason")
            codeEntry().performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun aKeyThatCannotBeOpenedKeepsItsOwnMessage() {
        show(EventJoinUiState.OwnerKeyUnavailable(OwnerKeyStorageFailure.TEMPORARILY_UNAVAILABLE))
        assertEquals(
            listOf(
                "Can't join", "WHY", "Recording unavailable",
                "Your identity key could not be opened. Your existing identity has been preserved. Try joining again " +
                    "after unlocking this device. If this continues, keep the app and its data and contact support.",
            ),
            allTexts(),
        )
        codeEntry().performScrollTo().assertIsDisplayed()
    }

    @Test fun aMissingPermissionOffersSettingsAndNoCode() {
        show(EventJoinUiState.PermissionDenied, eventName = "Community meetup")
        assertEquals(
            listOf(
                "Community meetup", "WHY", "beid needs Bluetooth",
                "beid needs Bluetooth permission to sense nearby peers. Open Settings to grant it.",
                "Open Settings",
            ),
            allTexts(),
        )
        codeEntry().assertDoesNotExist()
        compose.onNodeWithText("Open Settings").performClick()
        assertEquals(1, openedSettings)
        assertEquals(0, openedBluetoothSettings)
    }

    @Test fun bluetoothThatIsOffOffersTheBluetoothSettingsAndNoCode() {
        show(EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF), eventName = "Community meetup")
        assertEquals(
            listOf(
                "Community meetup", "WHY", "Bluetooth is off", "Turn on Bluetooth, then join again.", "Open Settings",
            ),
            allTexts(),
        )
        codeEntry().assertDoesNotExist()
        compose.onNodeWithText("Open Settings").performClick()
        assertEquals(1, openedBluetoothSettings)
        assertEquals(0, openedSettings)
    }

    @Test fun aPhoneThatCannotTakePartOffersNothingToPress() {
        show(EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.NOT_SUPPORTED))
        assertEquals(
            listOf(
                "Can't join", "WHY", "This phone can't join events",
                "beid needs a phone that can send Bluetooth signals to nearby devices, and this one can't.",
            ),
            allTexts(),
        )
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test fun talkBackAnnouncesTheTitleAndTheMessageTogether() {
        show(network)
        val polite = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals(
            listOf(
                "No network connection",
                "beid needs a connection to verify this event, and couldn't reach the network. Check your connection and try again.",
            ),
            polite.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
    }

    /** iOS stops the heading at 220 points, which breaks long words on Android. */
    @Test fun theHeadingTakesTheWidthOfThePage() {
        show(network, eventName = "International community")
        val heading = compose.onNode(isHeading()).getUnclippedBoundsInRoot()
        assertTrue(heading.right - heading.left > 270.dp, "$heading")
    }

    @Test fun theCodeEntryStandsAtTheBottomOfThePage() {
        show(network, eventName = "Meetup")
        val page = compose.onRoot().getUnclippedBoundsInRoot()
        val entry = codeEntry().getUnclippedBoundsInRoot()
        assertTrue(page.bottom - entry.bottom < 50.dp, "$entry in $page")
        assertTrue(entry.bottom < page.bottom, "$entry in $page")
    }

    @Test fun atLargeTextTheCodeEntryFollowsTheMessageAndIsReachedByScrolling() {
        show(network, eventName = "International community workshop and evening reception", fontScale = 2f)
        codeEntry().performScrollTo().assertIsDisplayed()
        val message = compose.onNodeWithText("beid needs a connection", substring = true).getUnclippedBoundsInRoot()
        assertTrue(codeEntry().getUnclippedBoundsInRoot().top - message.bottom >= 32.dp)
    }
}
