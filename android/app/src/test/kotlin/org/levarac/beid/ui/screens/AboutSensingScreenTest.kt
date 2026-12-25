package org.levarac.beid.ui.screens

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performScrollTo
import java.io.File
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Screen 15 against iOS `AboutSensingView` at release/1.1.0 d1ef71a9, and its
 * sending line against main ca243bd6. Copy is
 * literal, so a strings.xml change turns this red. Robolectric's default
 * 320x470dp screen puts the later rows below the fold, so they are scrolled to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AboutSensingScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private fun show(state: AboutSensingSendingState = AboutSensingSendingState.Unavailable) =
        composeTestRule.setContent { BeidAppTheme { AboutSensingScreen(sendingState = state) } }

    @Test
    fun titleAndSectionLabelsAreHeadersAndLabelsRenderUppercase() {
        show()

        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE)
            .assertTextEquals("About sensing")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        // Label/Mono 10 uppercases the source-case strings, as iOS's style does.
        composeTestRule.onNodeWithText("HOW IT WORKS")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeTestRule.onNodeWithText("SENDING STATUS")
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun stepsCarryTheD1ef71a9CopyAsOneElementEach() {
        show()

        val steps = listOf(
            Triple("01", "Choose your event", "beid looks for nearby events. Tap Join for your event."),
            Triple(
                "02",
                "IDs made for each event",
                "Devices exchange IDs made for this event, not names or wallet addresses. " +
                    "One changes every five minutes; one stays the same for the whole event.",
            ),
            Triple(
                "03",
                "Keep beid open",
                "Keep the app open while sensing. Tap STOP SENSING when you want to finish.",
            ),
        )
        steps.forEach { (number, title, detail) ->
            // Merged like iOS's `.accessibilityElement(children: .combine)`.
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.step(number))
                .performScrollTo()
                .assertTextEquals(number, title, detail)
        }
        // b9544d58: the rotating IDs are no longer called anonymous.
        composeTestRule.onAllNodesWithText("anonymous", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Private by design", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun sectionsAndStepsFollowTheIosOrder() {
        show()

        val tops = listOf(
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE),
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.HOW_IT_WORKS),
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.step("01")),
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.step("02")),
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.step("03")),
            composeTestRule.onNodeWithText("SENDING STATUS"),
            composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.SENDING_STATUS),
        ).map { it.getUnclippedBoundsInRoot().top.value }
        for (i in 1 until tops.size) {
            assertTrue(tops[i - 1] < tops[i], "element $i (top ${tops[i]}) must sit below element ${i - 1} (top ${tops[i - 1]})")
        }
    }

    // iOS AboutSensingView.sendingStatus (main ca243bd6). Each state's line
    // sits between the SENDING label and the details note, all one merged
    // node, as iOS's `.accessibilityElement(children: .combine)`.
    private fun assertSendingBlock(vararg texts: String) {
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.SENDING_STATUS)
            .performScrollTo()
            .assertTextEquals(*texts)
    }

    @Test
    fun allowedReadsSendingIsOn() {
        show(AboutSensingSendingState.Allowed)

        assertSendingBlock("SENDING", "Sending is on.", "Sending details are not available here.")
    }

    @Test
    fun notAllowedPointsToAccount() {
        show(AboutSensingSendingState.NotAllowed)

        assertSendingBlock(
            "SENDING",
            "Sending is off. You can turn it on in Account.",
            "Sending details are not available here.",
        )
    }

    @Test
    fun unavailableReadsOffInThisVersion() {
        show(AboutSensingSendingState.Unavailable)

        assertSendingBlock("SENDING", "Sending is off in this version.", "Sending details are not available here.")
        composeTestRule.onAllNodesWithText("Sending is on.", useUnmergedTree = true).assertCountEquals(0)
    }

    // The route collects ReportSending.choice, so an open screen follows a
    // yes given elsewhere (Account, or the join question), as iOS observes it.
    @Test
    fun theRouteFollowsAChangeOfTheChoiceWhileOpen() {
        val sending = ReportSending(File(folder.root, "report-sending-allowed-v1"), enabled = true)
        composeTestRule.setContent { BeidAppTheme { AboutSensingRoute(sending) } }
        assertSendingBlock(
            "SENDING",
            "Sending is off. You can turn it on in Account.",
            "Sending details are not available here.",
        )

        composeTestRule.runOnIdle { sending.answer(allows = true) }

        assertSendingBlock("SENDING", "Sending is on.", "Sending details are not available here.")
    }

    @Test
    fun noWhatWeSendRowYet() {
        show()

        composeTestRule.onAllNodesWithText("What we send", substring = true, useUnmergedTree = true)
            .assertCountEquals(0)
    }

    @Test
    fun theContentScrolls() {
        show()

        composeTestRule.onNode(hasScrollAction()).assertExists()
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.SCROLL).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    }
}
