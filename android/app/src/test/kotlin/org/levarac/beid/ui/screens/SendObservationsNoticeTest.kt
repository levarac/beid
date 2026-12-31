package org.levarac.beid.ui.screens

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The paragraphs of iOS `FirstUploadNoticeView`, in order. */
private val NoticeParagraphs = listOf(
    "With your permission, beid sends saved and future Bluetooth observations to each event’s operator so others can check which devices detected each other. This applies to all events on this device.",
    "Observations you send are public. Once published, anyone can download them and see device counts and connections, even at small events. They record what devices observed, not that a person attended.",
    "Sent observations stay available: deleting a Record or the app doesn’t remove them, and Levarac doesn’t delete them on a schedule.",
    "“Not now” keeps observations on this device. beid will ask again later. Observations sent after an event ends may not be accepted.",
)

/** The paragraphs of iOS `FirstUploadDetails`, in order. */
private val DetailsParagraphs = listOf(
    "Publication can be delayed. The operator keeps sent observations. The raw, signed observations become downloadable once published through the operator's public verification API. Without a timely entry on the public ledger, you may still be able to download the observations, but the service cannot verify them or show verified totals. Anyone can use the pseudonymous device IDs to reconstruct which devices detected each other within an event.",
    "Device counts and observed relationships are public even at small events. These records show what nearby devices observed about one another. They do not establish that a person attended.",
    "Records stay on your device until you delete the local data or delete the app. Backups may retain a copy, depending on your settings.",
    "Deleting a Record on your device or deleting the app does not delete observations you already sent. For events that use the Levarac observation operator, there is currently no automatic deletion period. Other operators set their own retention and may also keep observations indefinitely. We cannot guarantee removal of sent records, third-party copies, or records on public chains.",
    "For access or deletion requests, contact hi@levarac.org.",
    "This permission applies across events. beid can send each event's observations to its operator without asking again on this device. To stop new uploads, turn off Send observations in Account. An upload already in progress may still arrive.",
)

/** A small phone, in native graphics, because legacy graphics measure every character as 1 px wide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendObservationsNoticeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    /** The notice stays on screen after an answer, so a second one would reach [calls]. */
    private fun show(
        joining: Boolean = true,
        fontScale: Float = 1f,
        holdsEarlierObservations: Boolean? = null,
        onOpenPrivacyPolicy: () -> Unit = { calls += "privacy policy" },
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme {
                    val onAllow: () -> Unit = { calls += "allow" }
                    val onNotNow: () -> Unit = { calls += "not now" }
                    if (holdsEarlierObservations == null) {
                        SendObservationsNotice(joining, onAllow, onNotNow, onOpenPrivacyPolicy)
                    } else {
                        SendObservationsNotice(
                            joining, onAllow, onNotNow, onOpenPrivacyPolicy,
                            holdsEarlierObservations = holdsEarlierObservations,
                        )
                    }
                }
            }
        }
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun assertInOrder(texts: List<String>) {
        val tops = texts.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
    }

    @Test fun joiningShowsTheIosCopyInOrder() {
        show(joining = true)
        assertInOrder(listOf("Send observations?", "You can join either way.") + NoticeParagraphs)
        compose.onNodeWithText("Allow sending").assertHasClickAction()
        compose.onNodeWithText("Not now").assertHasClickAction()
        compose.onNodeWithContentDescription("Learn more").assertHasClickAction()
        compose.onNodeWithContentDescription("Privacy Policy").assertHasClickAction()
    }

    @Test fun withoutAJoinTheJoinLineIsAbsent() {
        show(joining = false)
        assertInOrder(listOf("Send observations?") + NoticeParagraphs)
        compose.onNodeWithText("You can join either way.").assertDoesNotExist()
    }

    @Test fun allowAnswersOnceOnADoubleTap() {
        show()
        repeat(2) { compose.onNodeWithText("Allow sending").performClick() }
        assertEquals(listOf("allow"), calls)
    }

    @Test fun notNowAnswersOnceOnADoubleTap() {
        show()
        repeat(2) { compose.onNodeWithText("Not now").performClick() }
        assertEquals(listOf("not now"), calls)
    }

    @Test fun aSecondTapBeforeTheNextFrameIsNoSecondAnswer() {
        show()
        val allow = compose.onNodeWithTag(SendObservationsTestTags.ACCEPT).fetchSemanticsNode()
        val notNow = compose.onNodeWithTag(SendObservationsTestTags.DECLINE).fetchSemanticsNode()
        compose.runOnUiThread {
            listOf(allow, allow, notNow).forEach { it.config[SemanticsActions.OnClick].action?.invoke() }
        }
        assertEquals(listOf("allow"), calls)
    }

    @Test fun backIsNotNowAndAnswersOnce() {
        show()
        repeat(2) { pressBack() }
        assertEquals(listOf("not now"), calls)
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun backAfterAllowChangesNothing() {
        show()
        compose.onNodeWithText("Allow sending").performClick()
        pressBack()
        assertEquals(listOf("allow"), calls)
    }

    @Test fun learnMoreShowsTheIosDetails() {
        show()
        compose.onNodeWithContentDescription("Learn more").performClick()
        compose.onNodeWithText("Send observations?").assertDoesNotExist()
        assertInOrder(listOf("Sending observations") + DetailsParagraphs)
        assertTrue(calls.isEmpty())
    }

    @Test fun systemBackOnTheDetailsReturnsWithoutAnAnswer() {
        show()
        compose.onNodeWithContentDescription("Learn more").performClick()
        pressBack()
        compose.onNodeWithText("Send observations?").assertIsDisplayed()
        compose.onNodeWithText("Sending observations").assertDoesNotExist()
        assertTrue(calls.isEmpty())
        compose.onNodeWithText("Allow sending").performClick()
        assertEquals(listOf("allow"), calls)
    }

    @Test fun theBackButtonOnTheDetailsReturnsWithoutAnAnswer() {
        show()
        compose.onNodeWithContentDescription("Learn more").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Send observations?").assertIsDisplayed()
        assertTrue(calls.isEmpty())
    }

    @Test fun thePrivacyPolicyIsReportedAndIsNoAnswer() {
        show()
        compose.onNodeWithContentDescription("Privacy Policy").performClick()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(listOf("privacy policy", "not now"), calls)
    }

    @Test fun thePrivacyPolicyOpensInTheBrowser() {
        openPrivacyPolicy(compose.activity)
        val intent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://levarac.org/privacy", intent.dataString)
    }

    @Test fun withoutABrowserTheNoticeStaysOpen() {
        shadowOf(compose.activity.application).checkActivities(true)
        show(onOpenPrivacyPolicy = { openPrivacyPolicy(compose.activity) })
        compose.onNodeWithContentDescription("Privacy Policy").performClick()
        compose.onNodeWithText("Send observations?").assertIsDisplayed()
        compose.onNodeWithText("Allow sending").performClick()
        assertEquals(listOf("allow"), calls)
    }

    @Test fun byDefaultNothingIsSaidAboutEarlierObservations() {
        show()
        compose.onAllNodesWithText("earlier version", substring = true).assertCountEquals(0)
    }

    @Test fun earlierObservationsAreNamedAtTheEndOfTheFirstParagraph() {
        show(holdsEarlierObservations = true)
        val first = NoticeParagraphs.first() + " Observations saved by an earlier version of beid stay on this device " +
            "unless you choose to send them in Account."
        assertInOrder(listOf("You can join either way.", first) + NoticeParagraphs.drop(1))
        compose.onNodeWithText(NoticeParagraphs.first()).assertDoesNotExist()
    }

    @Test fun theTitlesAreHeadings() {
        show()
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        compose.onNode(heading).assertTextIs("Send observations?")
        compose.onNodeWithContentDescription("Learn more").performClick()
        compose.onNode(heading).assertTextIs("Sending observations")
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextIs(text: String) =
        assertEquals(listOf(text), fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })

    @Test fun talkBackHearsTheLinksButNotTheSymbolOrTheArrow() {
        show()
        val described = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.ContentDescription] }
        assertEquals(listOf("Learn more", "Privacy Policy"), described)
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes().flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
        assertFalse(texts.any { "→" in it }, "$texts")
    }

    @Test fun everyControlIsAtLeast48dp() {
        show()
        val tags = listOf(
            SendObservationsTestTags.LEARN_MORE,
            SendObservationsTestTags.PRIVACY_POLICY,
            SendObservationsTestTags.ACCEPT,
            SendObservationsTestTags.DECLINE,
        )
        tags.forEach { assertTouchSize(it) }
        compose.onNodeWithContentDescription("Learn more").performClick()
        assertTouchSize(SendObservationsTestTags.DETAILS_BACK)
    }

    private fun assertTouchSize(tag: String) {
        val size = bounds(tag)
        // Half a pixel of rounding at xhdpi.
        assertTrue(size.bottom - size.top >= 47.5.dp && size.right - size.left >= 47.5.dp, "$tag: $size")
    }

    @Test fun atStandardTextSizeTheButtonsArePinnedBelowBothLinks() {
        show(joining = true, fontScale = 1f)
        assertButtonsScroll(false)
        assertButtonsFullyVisible()
        val buttonsTop = bounds(SendObservationsTestTags.ACCEPT).top
        listOf(SendObservationsTestTags.LEARN_MORE, SendObservationsTestTags.PRIVACY_POLICY).forEach {
            assertTrue(bounds(it).bottom <= buttonsTop, "$it is under the buttons before any scrolling")
        }
        compose.assertNothingIsCutOff()
        compose.onNodeWithText(NoticeParagraphs.last()).performScrollTo()
        assertButtonsFullyVisible()
        assertTrue(compose.onNodeWithText(NoticeParagraphs.last()).getUnclippedBoundsInRoot().bottom <= buttonsTop)
    }

    @Test fun belowTheAccessibilitySizesTheButtonsStayPinned() {
        show(joining = true, fontScale = 1.5f)
        assertButtonsScroll(false)
        assertButtonsFullyVisible()
        compose.assertNothingIsCutOff()
    }

    @Test fun atTheLargestTextSizeTheButtonsScrollWithTheText() {
        show(joining = true, fontScale = 2f)
        assertButtonsScroll(true)
        compose.assertNothingIsCutOff()
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).performScrollTo()
        assertButtonsFullyVisible()
        compose.onNodeWithTag(SendObservationsTestTags.ACCEPT).performClick()
        assertEquals(listOf("allow"), calls)
    }

    @Test fun atTheLargestTextSizeTheDetailsAreNotCutOff() {
        show(fontScale = 2f)
        compose.onNodeWithContentDescription("Learn more").performScrollTo().performClick()
        compose.assertNothingIsCutOff()
        compose.onNodeWithText(DetailsParagraphs.last()).performScrollTo()
        val end = compose.onNodeWithText(DetailsParagraphs.last()).getUnclippedBoundsInRoot().bottom
        assertTrue(end <= compose.onRoot().getUnclippedBoundsInRoot().bottom)
    }

    private fun assertButtonsScroll(expected: Boolean) {
        listOf(SendObservationsTestTags.ACCEPT, SendObservationsTestTags.DECLINE).forEach { tag ->
            val scrolling = compose.onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasScrollAction()))
                .fetchSemanticsNodes().size
            assertEquals(if (expected) 1 else 0, scrolling, tag)
            compose.onNodeWithTag(tag).assertExists()
        }
    }

    private fun assertButtonsFullyVisible() {
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        listOf(SendObservationsTestTags.ACCEPT, SendObservationsTestTags.DECLINE).forEach {
            val button = bounds(it)
            assertTrue(button.top >= screen.top && button.bottom <= screen.bottom, "$it: $button in $screen")
        }
    }
}

/** `hasVisualOverflow` also reports rounding, so this measures the lines, with one pixel of tolerance. */
private fun assertEveryLineFits(layout: TextLayoutResult) {
    val text = layout.layoutInput.text
    assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1), "characters shown of: $text")
    (0 until layout.lineCount).forEach { line ->
        // The width, because the sides of a centred line count from a wider box than its own.
        val width = layout.getLineRight(line) - layout.getLineLeft(line)
        assertTrue(width <= layout.size.width + 1, "line $line is $width wide in ${layout.size}: $text")
    }
    val bottom = layout.getLineBottom(layout.lineCount - 1)
    assertTrue(bottom <= layout.size.height + 1, "last line ends at $bottom of ${layout.size}: $text")
}

/** No text loses a line or a glyph, and nothing reaches past the side of the screen. */
internal fun ComposeTestRule.assertNothingIsCutOff(minimumTexts: Int = 7) {
    val width = onRoot().fetchSemanticsNode().size.width
    val nodes = onAllNodes(
        SemanticsMatcher("has text or a description") {
            it.config.getOrNull(SemanticsProperties.Text) != null ||
                it.config.getOrNull(SemanticsProperties.ContentDescription) != null
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes()
    assertTrue(nodes.size >= minimumTexts, "found only ${nodes.size}")
    nodes.forEach { node ->
        val left = node.positionInRoot.x
        assertTrue(left >= 0 && left + node.size.width <= width, "${node.config} leaves the screen")
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        layouts.forEach(::assertEveryLineFits)
    }
}
