package org.levarac.beid.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import java.util.TimeZone
import kotlin.test.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.shared.nowstate.NowCardRole
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.shared.sensing.ScanPhaseKind
import org.levarac.beid.ui.designsystem.NowStateCard
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Copy, order, actions and spoken form of every Now state view.
 *
 * Each expectation is the complete list of elements TalkBack reads, in order,
 * written out as literals from iOS `CollectionHomeView.swift`. A part that is
 * absent from the list is therefore asserted absent, a symbol or an arrow that
 * became audible would add to it, and `[heading]` marks every heading: the
 * headline of each state, and where iOS adds one, the event name in the live
 * panel and "Sensing continues".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowStateContentTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val actions = mutableListOf<String>()
    private lateinit var originalTimeZone: TimeZone

    @Before fun useUtc() {
        originalTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun restoreTimeZone() = TimeZone.setDefault(originalTimeZone)

    private fun show(content: @Composable () -> Unit) = composeTestRule.setContent {
        BeidAppTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
    }

    private fun assertSpoken(vararg expected: String) =
        assertEquals(expected.toList(), spokenElements(composeTestRule.onRoot().fetchSemanticsNode()))

    private fun assertSample(name: String, vararg expected: String) {
        show { nowStateSample(name).draw { actions += it } }
        assertSpoken(*expected)
    }

    private fun tap(label: String) {
        composeTestRule.onNode(hasContentDescription(label) or hasText(label)).performScrollTo().performClick()
    }

    // Headline and card mapping

    @Test
    fun everyStateHasItsHeadline() {
        val expected = mapOf(
            NowStateKind.LISTENING to "Listening.",
            NowStateKind.LISTENING_PAUSED to "Listening paused.",
            NowStateKind.EVENT_NEARBY to "Event found.",
            NowStateKind.NOT_FOUND_YET to "Not found yet.",
            NowStateKind.JOINING to "Joining.",
            NowStateKind.EVENT_FOUND to "Joining.",
            NowStateKind.RECORDING to "Sensing.",
            NowStateKind.RECORDING_PAUSED to "Sensing paused.",
            NowStateKind.SIGNAL_LOST to "Signal lost.",
            NowStateKind.SENSING_CONTINUES to "Sensing.",
            NowStateKind.SENSING_CONTINUES_PAUSED to "Sensing paused.",
            NowStateKind.STOPPED to "Sensing stopped",
            NowStateKind.SAVED to "You're done.",
        )
        assertEquals(expected, NowStateKind.entries.associateWith { context.getString(nowHeadline(it)) })
    }

    @Test
    fun everyCardRoleHasItsCard() {
        val expected = mapOf(
            NowCardRole.LISTENING to NowStateCard.Listening,
            NowCardRole.FOUND_OR_JOINING to NowStateCard.FoundOrJoining,
            NowCardRole.SENSING to NowStateCard.Sensing,
            NowCardRole.SIGNAL_LOST to NowStateCard.SignalLost,
            NowCardRole.NOT_FOUND_YET to NowStateCard.NotFoundYet,
            NowCardRole.SAVED to NowStateCard.Sealed,
        )
        assertEquals(expected, NowCardRole.entries.associateWith { it.toNowStateCard() })
    }

    /** Text the views speak in another form, so no semantics carry what is drawn. */
    @Test
    fun copyDrawnButSpokenDifferently() {
        assertEquals("RECORD CREATED", context.getString(R.string.now_state_record_created))
        assertEquals("Anything more adds to it.", context.getString(R.string.now_state_record_created_body))
        assertEquals("VIEW RECORD", context.getString(R.string.now_state_view_record_link))
        assertEquals("WHAT WE SEND", context.getString(R.string.now_state_what_we_send_link))
        assertEquals("Join", context.getString(R.string.now_state_join))
    }

    // Standby

    @Test
    fun listening() = assertSample(
        "listening",
        "Listening. [heading]",
        "LISTENING FOR EVENTS NEARBY",
        "0:07",
        "Keep the app open and head to the venue.",
        "beid listens for nearby events over Bluetooth. Tap Join when your event appears.",
        "Enter event code [button]",
        "(HOW SENSING WORKS goes here)",
    )

    @Test
    fun listeningWithEventsThatCannotBeJoined() = assertSample(
        "listening-unjoinable-events",
        "Listening. [heading]",
        "LISTENING FOR EVENTS NEARBY",
        "0:07",
        "Keep the app open and head to the venue.",
        "beid listens for nearby events over Bluetooth. Tap Join when your event appears.",
        "Enter event code [button]",
        "Morning meetup",
        "Checking event availability…",
        "Join Morning meetup [button] [disabled]",
        "ALSO NEARBY",
        "Open studio",
        "Could not verify this event yet. Still trying.",
        "Join Open studio [button] [disabled]",
        "This event didn't send a name",
        "This event is not registered. Still checking.",
        "Join This event didn't send a name [button] [disabled]",
        "Last week",
        "This event is no longer available.",
        "Join Last week [button] [disabled]",
        "(HOW SENSING WORKS goes here)",
    )

    @Test
    fun listeningPausedShowsNoStripAndOnlyTheInstruction() = assertSample(
        "listening-paused",
        "Listening paused. [heading]",
        "(Bluetooth-off card goes here)",
        "Keep the app open and head to the venue.",
        "(HOW SENSING WORKS goes here)",
    )

    @Test
    fun eventNearbyShowsNoStripAndNoHowSensingWorks() {
        assertSample(
            "event-nearby",
            "Event found. [heading]",
            "Choose your event to join.",
            "Design review",
            "Dec 23, 2026, 1:00 AM – Dec 23, 2026, 9:30 AM",
            "Join Design review, Dec 23, 2026, 1:00 AM – Dec 23, 2026, 9:30 AM [button]",
            "ALSO NEARBY",
            "Morning meetup",
            "Checking event availability…",
            "Join Morning meetup [button] [disabled]",
            "Some nearby events are not shown.",
        )
        tap("Join Design review")
        assertEquals(listOf("join:aaaa"), actions)
    }

    @Test
    fun anAdditionalEventJoinsItself() {
        show {
            SampleStandby(
                nowState(NowStateKind.EVENT_NEARBY), { actions += it },
                candidates = listOf(joinable, candidate("bbbb", "Morning meetup", NowStateCandidate.Status.Joinable)),
            )
        }
        tap("Join Morning meetup")
        assertEquals(listOf("join:bbbb"), actions)
    }

    @Test
    fun conflictingNamesShowNeither() {
        show {
            SampleStandby(
                nowState(NowStateKind.EVENT_NEARBY), {},
                candidates = listOf(joinable.copy(hasNameConflict = true, validUntilEpochSeconds = null)),
            )
        }
        assertSpoken(
            "Event found. [heading]",
            "Choose your event to join.",
            "Multiple names reported nearby",
            "Join Multiple names reported nearby [button]",
        )
    }

    @Test
    fun notFoundYetOffersCodeEntryInsteadOfHowSensingWorks() {
        assertSample(
            "not-found-yet",
            "Not found yet. [heading]",
            "STILL LISTENING",
            "1:05",
            "At the venue with a code? Enter it here.",
            "Otherwise, head to the venue and keep the app open.",
            "Enter event code [button]",
        )
        tap("Enter event code")
        assertEquals(listOf("enterCode"), actions)
    }

    /** The paused and joinable samples above pass the small style too and show no control. */
    @Test
    fun listeningShowsTheSmallCodeControlOnlyWhenSharedSaysSo() {
        var style by mutableStateOf(HomeStandbyCodeEntryStyle.COMPACT)
        show { SampleStandby(nowState(NowStateKind.LISTENING), { actions += it }, codeEntryStyle = style) }
        tap("Enter event code")
        assertEquals(listOf("enterCode"), actions)
        composeTestRule.runOnIdle { style = HomeStandbyCodeEntryStyle.HIDDEN }
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).assertDoesNotExist()
    }

    @Test
    fun elapsedTimeShowsHoursFromOneHourOn() = assertEquals(
        listOf("0:00", "59:59", "1:00:00", "10:01:09"),
        listOf(-1L, 3_599L, 3_600L, 36_069L).map(::formatElapsed),
    )

    /** The code entry wins the headline, and the joinable event's card replaces the strip. */
    @Test
    fun notFoundYetWithAJoinableEvent() {
        show {
            SampleStandby(
                resolve(ScanPhaseKind.IDLE, code = true, joinable = true), {},
                candidates = listOf(candidate("aaaa", "Design review", NowStateCandidate.Status.Joinable)),
            )
        }
        assertSpoken(
            "Not found yet. [heading]",
            "At the venue with a code? Enter it here.",
            "Otherwise, head to the venue and keep the app open.",
            "Enter event code [button]",
            "Design review",
            "Join Design review [button]",
        )
    }

    // Joining

    @Test
    fun joining() {
        assertSample(
            "joining",
            "Joining. [heading]",
            "JOINING",
            "Design review",
            "Sensing details [button]",
            "Keep the app open.",
            "beid is starting sensing for the event you chose.",
        )
        tap("Sensing details")
        assertEquals(listOf("details"), actions)
    }

    @Test
    fun joiningWithoutAName() = assertSample(
        "joining-without-a-name",
        "Joining. [heading]",
        "Joining event…",
        "Sensing details [button]",
        "Keep the app open.",
        "beid is starting sensing for the event you chose.",
    )

    @Test
    fun eventFound() = assertSample(
        "event-found",
        "Joining. [heading]",
        "JOINING",
        "Design review",
        "Sensing details [button]",
        "Stay where you are.",
        "beid is starting sensing for the event you chose.",
    )

    // Live session

    @Test
    fun recordingBeforeARecordExists() {
        assertSample(
            "recording",
            "Sensing. [heading]",
            "SENSING",
            "Design review [heading]",
            "4", "LAST 5 MINUTES",
            "12", "TOTAL DEVICES HEARD",
            "12:34", "ELAPSED",
            "Sensing details [button]",
            "Stay nearby. Keep the app open.",
            "Keeping beid open helps nearby devices observe each other and keep signed records.",
        )
        tap("Sensing details")
        assertEquals(listOf("details"), actions)
    }

    /** iOS `SensingMetric.devicesHeard(_:total:)`: singular for exactly one. */
    @Test
    fun onlyASingleDeviceIsCountedInTheSingular() {
        var total by mutableStateOf(0)
        show { SampleLive(NowStateKind.RECORDING, {}, metrics = NowStateMetrics(recentDevices = 1, totalDevices = total, elapsedSeconds = 0)) }
        for ((count, label) in listOf(0 to "TOTAL DEVICES HEARD", 1 to "TOTAL DEVICE HEARD", 2 to "TOTAL DEVICES HEARD")) {
            total = count
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText(label).assertExists()
        }
    }

    @Test
    fun recordingOnceTheRecordExistsReadsItAsOneSentence() = assertSample(
        "recording-record-created",
        "Sensing. [heading]",
        "SENSING",
        "Design review [heading]",
        "Record created. Devices heard from now on are added to it.",
        "4", "LAST 5 MINUTES",
        "12", "TOTAL DEVICES HEARD",
        "12:34", "ELAPSED",
        "Sensing details [button]",
        "You can stop or keep sensing.",
        "Keeping beid open helps nearby devices observe each other and keep signed records.",
    )

    /** Paused: no five-minute count even when one is passed, and no instruction. */
    @Test
    fun recordingPaused() = assertSample(
        "recording-paused",
        "Sensing paused. [heading]",
        "(Bluetooth-off card goes here)",
        "SENSING PAUSED",
        "Design review [heading]",
        "Record created. Devices heard from now on are added to it.",
        "12", "TOTAL DEVICES HEARD",
        "12:34", "ELAPSED",
        "Sensing details [button]",
    )

    @Test
    fun signalLostMovesTheDetailsActionBelowThePanel() {
        assertSample(
            "signal-lost",
            "Signal lost. [heading]",
            "SIGNAL LOST",
            "Design review [heading]",
            "12", "TOTAL DEVICES HEARD",
            "12:34", "ELAPSED",
            "Move closer, then open sensing details to try again.",
            "Open details to try again [button]",
        )
        tap("Open details to try again")
        assertEquals(listOf("details"), actions)
    }

    @Test
    fun aMissingCountHidesItsMetricAndElapsedIsAlwaysShown() {
        show {
            SampleLive(NowStateKind.RECORDING, {}, metrics = NowStateMetrics(null, null, 0))
        }
        assertSpoken(
            "Sensing. [heading]",
            "SENSING",
            "Design review [heading]",
            "0:00", "ELAPSED",
            "Sensing details [button]",
            "Stay nearby. Keep the app open.",
            "Keeping beid open helps nearby devices observe each other and keep signed records.",
        )
    }

    /** A zero that was counted is a value, not a missing one. */
    @Test
    fun aCountedZeroIsShown() {
        show { SampleLive(NowStateKind.RECORDING, {}, metrics = NowStateMetrics(0, null, 0)) }
        assertSpoken(
            "Sensing. [heading]",
            "SENSING",
            "Design review [heading]",
            "0", "LAST 5 MINUTES",
            "0:00", "ELAPSED",
            "Sensing details [button]",
            "Stay nearby. Keep the app open.",
            "Keeping beid open helps nearby devices observe each other and keep signed records.",
        )
    }

    // Sensing continues

    @Test
    fun sensingContinues() {
        assertSample(
            "sensing-continues",
            "Sensing. [heading]",
            "Sensing continues [heading]",
            "Sensing details [button]",
            "Keep the app open.",
            "Nearby devices can keep observing each other.",
        )
        tap("Sensing details")
        assertEquals(listOf("details"), actions)
    }

    @Test
    fun sensingContinuesPaused() = assertSample(
        "sensing-continues-paused",
        "Sensing paused. [heading]",
        "(Bluetooth-off card goes here)",
        "SENSING PAUSED",
        "Sensing details [button]",
    )

    // Stopped and saved

    @Test
    fun stoppedWithARecord() {
        assertSample(
            "stopped-with-record",
            "Sensing stopped [heading]",
            "Your Record is saved in Records on this device. You can close the app.",
            "View record [button]",
            "What we send [button]",
            "Look for events [button]",
        )
        listOf("View record", "What we send", "Look for events").forEach(::tap)
        assertEquals(listOf("viewRecord", "whatWeSend", "look"), actions)
    }

    @Test
    fun stoppedWithoutARecordAndWithoutWhatWeSend() {
        assertSample(
            "stopped-without-record",
            "Sensing stopped [heading]",
            "No Record was created for this session.",
            "Look for events [button]",
        )
        tap("Look for events")
        assertEquals(listOf("look"), actions)
    }

    @Test
    fun saved() {
        assertSample(
            "saved",
            "You're done. [heading]",
            "RECORD SAVED",
            "Design review",
            "SENSING STOPPED",
            "You can close the app.",
            "View record [button]",
            "Look for events [button]",
            "What we send [button]",
        )
        listOf("View record", "Look for events", "What we send").forEach(::tap)
        assertEquals(listOf("viewRecord", "look", "whatWeSend"), actions)
    }

    @Test
    fun savedWithoutWhatWeSend() {
        show { NowStateSavedContent("Design review", {}, {}, onWhatWeSend = null) }
        assertSpoken(
            "You're done. [heading]",
            "RECORD SAVED",
            "Design review",
            "SENSING STOPPED",
            "You can close the app.",
            "View record [button]",
            "Look for events [button]",
        )
    }
}
