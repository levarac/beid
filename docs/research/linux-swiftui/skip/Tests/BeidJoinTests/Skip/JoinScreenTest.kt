package beid.join

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import beid.shared.kit.event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import skip.foundation.Date
import skip.ui.NavigationStack
import skip.ui.ComposeBuilder
import skip.ui.ComposeResult
import skip.ui.Text

private const val RUNNING =
    """{"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}"""

/** The published list and the clock, both in the hands of the test. */
class PublishedList(json: String = "", clock: List<Double> = listOf(1500.0), private val held: Boolean = false) {
    private val events = event.suggestedEventsFromJson(json)
    private val times = clock.toMutableList()
    private var deliver: (() -> Unit)? = null
    private var ended: (() -> Unit)? = null
    var reads = 0

    fun deliver() { deliver?.invoke() }
    fun endWait() { ended?.invoke() }

    internal val suggestion = EventCodeSuggestion(
        fetch = { completion ->
            reads += 1
            if (held) deliver = { completion(events) } else completion(events)
            val cancel: () -> Unit = { deliver = null }
            cancel
        },
        wait = { over ->
            ended = over
            val cancel: () -> Unit = { ended = null }
            cancel
        },
        now = { Date(timeIntervalSince1970 = if (times.size > 1) times.removeAt(0) else times[0]) },
    )
}

/** The cases of ../../../cases.json. The number in each name is the case. */
@RunWith(AndroidJUnit4::class)
@Config(application = JoinTestApplication::class, qualifiers = "w402dp-h874dp")
class JoinScreenTest {
    @get:Rule val rule = createComposeRule()
    private val coordinator = AppCoordinator()

    private val field get() = rule.onNodeWithTag("Event code")
    private val paste get() = rule.onNodeWithTag("eventCode.paste")
    private val join get() = rule.onNodeWithTag("eventCode.join")
    private val pending get() = rule.onNodeWithTag("eventCode.pending")
    private val suggested get() = rule.onNodeWithTag("eventCode.suggestion.join")
    private fun text(value: String) = rule.onNodeWithText(value, ignoreCase = true, useUnmergedTree = true)

    /** Lets the tasks of the screen run to their end, also those that a test expects not to happen. */
    private fun settle() = repeat(4) {
        rule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(15)
    }

    private fun open(mode: EventCodeEntryView.Mode = EventCodeEntryView.Mode.home, list: PublishedList = PublishedList()) {
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                EventCodeEntryView(mode = mode, suggestion = list.suggestion).environmentObject(coordinator).Compose()
            }
        }
        settle()
    }

    private fun complete(index: Int, error: EventCodeJoinError?) {
        rule.runOnIdle { coordinator.complete(index, error = error) }
        settle()
    }

    private fun shownCode() = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun assertField(value: String) = assertEquals(value, shownCode())

    /** Types at the end, where iOS puts the caret. Compose puts it at the start when the field gets the focus again. */
    private fun type(value: String) {
        field.performTextInputSelection(TextRange(shownCode().length))
        field.performTextInput(value)
        settle()
    }
    private fun submit() { field.performImeAction(); settle() }

    private fun assertFormEnabled() { field.assertIsEnabled(); paste.assertIsEnabled(); join.assertIsEnabled() }

    @Test fun c01_freshScreen() {
        open()
        assertFormEnabled()
        text("Paste event code").assertExists()
        text("Codes are case-insensitive").assertExists()
        pending.assertDoesNotExist()
        suggested.assertDoesNotExist()
    }

    @Test fun c02_emptyCode() {
        open()
        type("   ")
        submit()
        text("Event code required").assertExists()
        text("Enter an event code to continue. Ask the event organizer for it.").assertExists()
        pending.assertDoesNotExist()
        assertFormEnabled()
        assertEquals(0, coordinator.lookups.count)
    }

    @Test fun c03_pendingLookupLocksTheForm() {
        open()
        type("ETHTOKYO2026")
        join.performClick()
        join.performClick()
        settle()
        pending.assertTextEquals("Looking up event code…")
        field.assertIsNotEnabled()
        paste.assertIsNotEnabled()
        join.assertIsNotEnabled()
        assertField("ETHTOKYO2026")
        assertEquals(1, coordinator.lookups.count)
    }

    @Test fun c04_failureIsShownAndTheFormUnlocks() {
        failOnce()
        pending.assertDoesNotExist()
        text("COULD NOT JOIN EVENT").assertExists()
        text("beid couldn't join that event. Check the code and try again.").assertExists()
        assertFormEnabled()
    }

    @Test fun c05_typingClearsTheError() {
        failOnce()
        type("-RETRY")
        text("COULD NOT JOIN EVENT").assertDoesNotExist()
        text("Codes are case-insensitive").assertExists()
        assertField("FIRST-CODE-RETRY")
    }

    private fun failOnce() {
        open()
        type("FIRST-CODE")
        submit()
        complete(0, EventCodeJoinError.joinFailed)
    }

    @Test fun c06_anAbandonedLookupChangesNothing() {
        var opening by mutableStateOf<Int?>(1)
        val lists = listOf(PublishedList(), PublishedList())
        rule.setContent {
            opening?.let { number ->
                key(number) {
                    EventCodeEntryView(mode = EventCodeEntryView.Mode.home, suggestion = lists[number - 1].suggestion)
                        .environmentObject(coordinator).Compose()
                }
            }
        }
        settle()
        type("ABANDONED")
        submit()
        rule.runOnIdle { opening = null }
        settle()
        rule.runOnIdle { opening = 2 }
        settle()
        type("CURRENT")
        submit()
        complete(0, EventCodeJoinError.joinFailed)
        pending.assertExists()
        assertField("CURRENT")
        text("COULD NOT JOIN EVENT").assertDoesNotExist()
    }

    @Test fun c07_successJoinsOnce() {
        open()
        type("ETHTOKYO2026")
        submit()
        complete(0, null)
        assertEquals(listOf("ETHTOKYO2026"), coordinator.joined.toList())
        text("COULD NOT JOIN EVENT").assertDoesNotExist()
    }

    @Test fun c07_successClosesTheScanRoute() {
        rule.setContent {
            NavigationStack {
                ComposeBuilder { context ->
                    ScanFlowEventCodeEntryLink {
                        ComposeBuilder { label -> Text(verbatim = "Enter code").Compose(label); ComposeResult.ok }
                    }.Compose(context)
                    ComposeResult.ok
                }
            }.environmentObject(coordinator).Compose()
        }
        settle()
        rule.onNodeWithTag("scan.manual-entry").performClick()
        settle()
        type("ETHTOKYO2026")
        submit()
        field.assertExists()
        complete(0, null)
        rule.mainClock.advanceTimeBy(1_000)
        settle()
        assertEquals(listOf("ETHTOKYO2026"), coordinator.joined.toList())
        field.assertDoesNotExist()
    }

    @Test fun c08_theSendingQuestionComesBeforeTheLookup() {
        coordinator.sensingCoordinator.hasReportSendingPermission = false
        open()
        type("ETHTOKYO2026")
        submit()
        rule.onNodeWithTag("firstUpload.notice").assertExists()
        assertEquals(0, coordinator.lookups.count)
        rule.onNodeWithTag("firstUpload.close").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        settle()
        assertEquals(1, coordinator.lookups.count)
        assertEquals(listOf(false), coordinator.sensingCoordinator.sendingChoices.toList())
    }

    @Test fun c09_aSuggestedEventJoinsOnce() {
        open(list = PublishedList(RUNNING))
        suggested.performClick()
        suggested.performClick()
        settle()
        assertField("sample-one")
        suggested.assertIsNotEnabled()
        pending.assertExists()
        assertEquals(1, coordinator.lookups.count)
    }

    @Test fun c10_nothingAfterTheEventEnded() = nothingIsSuggested(PublishedList(RUNNING, listOf(2000.0)))
    @Test fun c10_nothingFromAnEmptyList() = nothingIsSuggested(PublishedList("""{"version": 1, "events": []}"""))
    @Test fun c10_nothingFromAnHtmlPage() = nothingIsSuggested(PublishedList("<!doctype html><title>Not found</title>"))

    private fun nothingIsSuggested(list: PublishedList) {
        open(list = list)
        assertEquals(1, list.reads)
        suggested.assertDoesNotExist()
    }

    @Test fun c11_aSuggestedEventThatEndsOnScreen() {
        open(list = PublishedList(RUNNING, listOf(1999.0, 2000.0)))
        type("TYPED-")
        suggested.performClick()
        settle()
        suggested.assertDoesNotExist()
        pending.assertDoesNotExist()
        assertField("TYPED-")
        assertEquals(0, coordinator.lookups.count)
    }

    @Test fun c12_onboardingDoesNotRead() = reads(0, EventCodeEntryView.Mode.onboarding)
    @Test fun c12_accountSheetDoesNotRead() = reads(0, EventCodeEntryView.Mode.accountSheet)
    @Test fun c12_homeReadsOnce() = reads(1, EventCodeEntryView.Mode.home)
    @Test fun c12_scanFlowReadsOnce() = reads(1, EventCodeEntryView.Mode.scanFlow)

    private fun reads(count: Int, mode: EventCodeEntryView.Mode) {
        val list = PublishedList(RUNNING)
        open(mode, list)
        assertEquals(count, list.reads)
    }

    @Test fun c13a_aRunningEventLeavesTheKeyboardClosed() {
        val list = PublishedList(RUNNING, held = true)
        open(list = list)
        field.assertIsNotFocused()
        rule.runOnIdle { list.deliver() }
        settle()
        suggested.assertExists()
        field.assertIsNotFocused()
    }

    @Test fun c13b_theKeyboardOpensAfterTheWait() {
        val list = PublishedList(RUNNING, held = true)
        open(list = list)
        field.assertIsNotFocused()
        rule.runOnIdle { list.endWait() }
        settle()
        field.assertIsFocused()
    }

    /** The question holds the lookup back, so the field stays enabled and could take the focus. */
    @Test fun c13c_aJoinEndsTheWait() {
        val list = PublishedList(RUNNING, held = true)
        coordinator.sensingCoordinator.hasReportSendingPermission = false
        open(list = list)
        field.performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("ETHTOKYO2026")) }
        settle()
        join.performClick()
        settle()
        rule.runOnIdle { list.endWait() }
        settle()
        field.assertIsNotFocused()
    }

    @Test @Config(qualifiers = "w375dp-h667dp")
    fun c14_largestTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        open(list = PublishedList(RUNNING))
        val window = rule.onRoot().getUnclippedBoundsInRoot()
        val explanation = rule.onNodeWithTag("eventCode.suggestion.explanation").getUnclippedBoundsInRoot()
        assertTrue("the explanation has several lines", explanation.bottom - explanation.top > 60.dp)
        assertTrue("the explanation is inside the width", explanation.left >= 0.dp && explanation.right <= window.right)
        assertTrue("the explanation ends above the button", explanation.bottom <= suggested.getUnclippedBoundsInRoot().top)
        assertTrue("Join is in the window", join.getUnclippedBoundsInRoot().bottom <= window.bottom)
        assertTrue("the field grows with the text", field.getUnclippedBoundsInRoot().let { it.bottom - it.top } > 52.dp)
    }
}
