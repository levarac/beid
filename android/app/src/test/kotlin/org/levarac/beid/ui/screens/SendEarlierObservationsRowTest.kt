package org.levarac.beid.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendEarlierObservationsRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var agreed = 0
    private var kept = 0
    private var sendingAllowed by mutableStateOf(true)
    private var holdsEarlier by mutableStateOf(true)

    /** Nothing here reacts to [agreed], so the row stays as it does while the caller still holds observations. */
    private fun show(sendingAllowed: Boolean = true, holdsEarlier: Boolean = true) {
        this.sendingAllowed = sendingAllowed
        this.holdsEarlier = holdsEarlier
        compose.setContent {
            BeidAppTheme {
                Column {
                    SendObservationsRow(this@SendEarlierObservationsRowTest.sendingAllowed, {}, {}, {})
                    SendEarlierObservationsRow(
                        sendingAllowed = this@SendEarlierObservationsRowTest.sendingAllowed,
                        holdsEarlierObservations = this@SendEarlierObservationsRowTest.holdsEarlier,
                        onAgree = { agreed++ },
                    )
                }
            }
        }
    }

    private fun showQuestion(fontScale: Float) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            BeidAppTheme { SendEarlierObservationsQuestion(onAgree = { agreed++ }, onKeep = { kept++ }) }
        }
    }

    private fun row() = compose.onNodeWithTag(SendObservationsTestTags.EARLIER_ROW)
    private fun title() = compose.onNodeWithText("Send earlier observations?")

    @Test fun theRowIsBelowTheSwitchAndAtLeast48dp() {
        show()
        row().assertTextEquals("Send earlier observations")
        val row = row().getUnclippedBoundsInRoot()
        assertTrue(row.top >= compose.onNodeWithTag(SendObservationsTestTags.SWITCH).getUnclippedBoundsInRoot().bottom)
        assertTrue(row.bottom - row.top >= 47.5.dp, "$row")
        title().assertDoesNotExist()
    }

    @Test fun withoutEarlierObservationsThereIsNoRow() {
        show(holdsEarlier = false)
        row().assertDoesNotExist()
    }

    @Test fun theRowDisappearsWhenSendingIsTurnedOff() {
        show()
        row().assertExists()
        compose.runOnIdle { sendingAllowed = false }
        row().assertDoesNotExist()
    }

    @Test fun anOpenQuestionClosesWhenSendingIsTurnedOffAndDoesNotReturnByItself() {
        show()
        row().performClick()
        title().assertExists()
        compose.runOnIdle { sendingAllowed = false }
        title().assertDoesNotExist()
        compose.runOnIdle { sendingAllowed = true }
        row().assertExists()
        title().assertDoesNotExist()
    }

    @Test fun theRowOpensTheQuestionWithTheApprovedCopy() {
        show()
        row().performClick()
        val texts = listOf(
            "Send earlier observations?",
            "This device holds observations saved by an earlier version of beid. They were to stay on this device, so “Allow sending” does not include them.",
            "If you send them, they go to the operator of each event and become public, like other observations you send. beid cannot take them back.",
            "The events may be over, so an operator may not accept them.",
        )
        val tops = texts.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithTag(SendObservationsTestTags.ACCEPT).assertTextEquals("Send earlier observations")
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).assertTextEquals("Keep on this device")
        assertEquals(0, agreed)
    }

    @Test fun agreeingIsReportedOnceOnADoubleTap() {
        show()
        row().performClick()
        val agree = compose.onNodeWithTag(SendObservationsTestTags.ACCEPT).fetchSemanticsNode()
        compose.runOnUiThread { repeat(2) { agree.config[SemanticsActions.OnClick].action?.invoke() } }
        compose.waitForIdle()
        assertEquals(1, agreed)
        title().assertDoesNotExist()
    }

    @Test fun keepOnThisDeviceReportsNothingAndTheRowStays() {
        show()
        row().performClick()
        compose.onNodeWithText("Keep on this device").performClick()
        title().assertDoesNotExist()
        row().assertExists()
        assertEquals(0, agreed)
        row().performClick()
        title().assertExists()
    }

    @Test fun backReportsNothingAndTheRowStays() {
        show()
        row().performClick()
        compose.waitForIdle()
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
        title().assertDoesNotExist()
        row().assertExists()
        assertEquals(0, agreed)
    }

    @Test fun talkBackHearsTheTitleAsAHeadingAndNoSymbol() {
        showQuestion(fontScale = 1f)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertTextEquals("Send earlier observations?")
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).assertCountEquals(0)
    }

    @Test fun atStandardTextSizeTheButtonsArePinned() {
        showQuestion(fontScale = 1f)
        scrollingButtons().assertCountEquals(0)
        compose.assertNothingIsCutOff(minimumTexts = 6)
        assertButtonsFullyVisible()
    }

    @Test fun atTheLargestTextSizeTheButtonsScrollWithTheText() {
        showQuestion(fontScale = 2f)
        scrollingButtons().assertCountEquals(2)
        compose.assertNothingIsCutOff(minimumTexts = 6)
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).performScrollTo()
        assertButtonsFullyVisible()
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).performClick()
        assertEquals(1, kept)
        assertEquals(0, agreed)
    }

    private fun scrollingButtons() = compose.onAllNodes(
        (hasTestTag(SendObservationsTestTags.ACCEPT) or hasTestTag(SendObservationsTestTags.DECLINE)) and
            hasAnyAncestor(hasScrollAction()),
    )

    private fun assertButtonsFullyVisible() {
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        listOf(SendObservationsTestTags.ACCEPT, SendObservationsTestTags.DECLINE).forEach {
            val button = compose.onNodeWithTag(it).getUnclippedBoundsInRoot()
            assertTrue(button.top >= screen.top && button.bottom <= screen.bottom, "$it: $button in $screen")
            assertTrue(button.bottom - button.top >= 47.5.dp, "$it: $button")
        }
    }
}
