package org.levarac.beid.navigation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.lifecycle.Lifecycle
import java.io.File
import java.time.Instant
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.NearbyEventSearchOutcome
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.HomeScreenTestTags
import org.levarac.beid.ui.screens.LocalSessionRadarClock
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.NowStateTestTags
import org.levarac.beid.ui.screens.ScanPanelTestTags
import org.levarac.beid.ui.screens.SensingDetailsTestTags
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pushed "Sensing details" page through the production graph: what opens it, what Back does, what closes it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SensingDetailsRouteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val event = ScanEventSession("ABC123", eventName = "Nearby gathering")
    private val recording = EventJoinUiState.Sensing(ScanPhase.Recording(event, peersVerified = 3))
    private val refused = EventJoinUiState.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED)

    private fun fixture(initial: EventJoinUiState = EventJoinUiState.Idle) = NowGraphFixture(folder.root, initial)

    @Composable
    private fun NowGraphFixture.App(session: EventJoinSession = this.session) = BeidAppTheme {
        AppNavHost(session, store, clockPreflight = { rememberUnansweredClockPreflight() })
    }

    private fun NowGraphFixture.launch() = apply { compose.setContent { App() } }

    private fun NowGraphFixture.joinFromCard() {
        compose.runOnIdle { fake.emitNearbyEventCards(listOf(card)) }
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(card.eventCodeHashHex))
            .performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun NowGraphFixture.openDetails() =
        compose.onNodeWithText(text(R.string.now_state_open_details)).performScrollTo().performClick()

    private fun NowGraphFixture.text(id: Int) = context.getString(id)
    private fun details() = compose.onNodeWithTag(SensingDetailsTestTags.ROOT)
    private fun now() = compose.onNodeWithTag(NowScreenTestTags.ROOT)
    private fun status() = compose.onNodeWithTag(EventJoinScreenTestTags.PHASE_STATUS)
    private fun backArrow() = compose.onNodeWithTag(SensingDetailsTestTags.BACK).performClick()
    private fun systemBack() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    // region Opening

    @Test fun joinOpensDetailsBeforeThePermissionAndRegistryChecksFinish() {
        val app = fixture().launch()
        app.joinFromCard()
        assertEquals(EventJoinUiState.RequestingPermission, app.fake.state.value)
        details().assertIsDisplayed()
        // No event is joined yet, so the page names the step and nothing says that it senses.
        compose.onHeading("Requesting Bluetooth permission…").assertIsDisplayed()
        status().assertDoesNotExist()

        compose.runOnIdle { app.fake.emit(EventJoinUiState.VerifyingRegistry) }
        compose.onHeading("Checking the event registration…").assertIsDisplayed()
        status().assertDoesNotExist()
        compose.runOnIdle { app.fake.emit(EventJoinUiState.Sensing(ScanPhase.Sensing)) }
        status().assertIsDisplayed()
        compose.runOnIdle { app.fake.emit(EventJoinUiState.Sensing(ScanPhase.EventFound(event))) }
        details().assertIsDisplayed()
        compose.onHeading("Nearby gathering").assertIsDisplayed()
    }

    /** The panel and Now's card read the same record status, so they agree. */
    @Test fun afterTheFirstDetectionThePanelShowsTheStartTheElapsedTimeAndTheRecord() {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            val now = Instant.parse("2026-12-23T09:34:15Z")
            val app = fixture(EventJoinUiState.Sensing(ScanPhase.Sensing))
            compose.setContent {
                CompositionLocalProvider(LocalSessionRadarClock provides { now.toEpochMilli() }) { app.App() }
            }
            app.openDetails()
            compose.onNodeWithTag(ScanPanelTestTags.ELAPSED).assertTextEquals("0:00", "ELAPSED")
            compose.onNodeWithText("Since", substring = true).assertDoesNotExist()
            compose.onNodeWithTag(ScanPanelTestTags.RECORD_CREATED).assertDoesNotExist()

            app.storeRecord()
            compose.runOnIdle {
                app.fake.emitLiveRecordStatus(LiveRecordStatus(Instant.parse("2026-12-23T09:32:10Z"), recordIsStored = true))
                app.fake.emit(recording)
            }
            compose.onNodeWithText("Since 9:32", substring = true).assertExists()
            compose.onNodeWithTag(ScanPanelTestTags.ELAPSED).assertTextEquals("2:05", "ELAPSED")
            compose.onNodeWithTag(ScanPanelTestTags.RECORD_CREATED)
                .assertTextEquals("RECORD CREATED · ANYTHING MORE ADDS TO IT")

            backArrow()
            compose.onNodeWithTag(NowStateTestTags.metric("elapsed")).assert(hasAnyDescendant(hasText("2:05")))
            compose.onNodeWithTag(NowStateTestTags.RECORD_CREATED).assertExists()
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    /** The start of a join opens the page once: not again as the join goes on, nor when Home is built again. */
    @Test fun aJoinLeftWithBackStaysClosed() {
        val app = fixture()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { app.App() }
        app.joinFromCard()
        details().assertIsDisplayed()
        backArrow()
        now().assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        now().assertIsDisplayed()
        listOf(EventJoinUiState.VerifyingRegistry, EventJoinUiState.Sensing(ScanPhase.Sensing), recording).forEach {
            compose.runOnIdle { app.fake.emit(it) }
            details().assertDoesNotExist()
        }
        now().assertIsDisplayed()
        assertEquals(0, app.fake.leaveEventCallCount)
    }

    /** iOS `ScanFlowView.statusTitle`. */
    @Test fun theTitleIsSensingUntilAJoinIsRefused() {
        val app = fixture().launch()
        app.joinFromCard()
        val duringTheJoin = listOf(EventJoinUiState.VerifyingRegistry, EventJoinUiState.Sensing(ScanPhase.EventFound(event)), recording)
        for (state in duringTheJoin) {
            compose.runOnIdle { app.fake.emit(state) }
            compose.onHeading("Sensing").assertIsDisplayed()
        }
        for (state in listOf(refused, EventJoinUiState.PermissionDenied)) {
            compose.runOnIdle { app.fake.emit(state) }
            compose.onHeading("Can't join").assertIsDisplayed()
            compose.onHeading("Sensing").assertDoesNotExist()
        }
    }

    /** That page asks "Stop sensing?" itself. */
    @Test fun theStopConfirmationHasNoPageTitle() {
        val app = fixture(recording).launch()
        app.openDetails()
        compose.onHeading("Sensing").assertIsDisplayed()
        compose.onNodeWithText(app.text(R.string.scan_close)).performClick()
        compose.onNodeWithText(app.text(R.string.scan_stop_heading)).assertExists()
        compose.onHeading("Sensing").assertDoesNotExist()
    }

    @Test fun aJoinTheSessionIgnoresReturnsToNow() {
        val app = fixture().apply { acceptsJoins = false }.launch()
        app.joinFromCard()
        details().assertDoesNotExist()
        now().assertIsDisplayed()
    }

    @Test fun theDetailsRowOnNowOpensDetails() {
        val app = fixture(recording).launch()
        now().assertIsDisplayed()
        app.openDetails()
        details().assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertExists()
    }

    @Test fun signalLossOpensDetailsToTryAgain() {
        val app = fixture(EventJoinUiState.Sensing(ScanPhase.SignalLost(event, peersVerified = 3))).launch()
        compose.onNodeWithText(app.text(R.string.now_state_signal_lost_action)).performScrollTo().performClick()
        details().assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.RESUME_BUTTON).performScrollTo().performClick()
        assertTrue(app.fake.sensingResumed)
    }

    private fun NowGraphFixture.submitCode() {
        compose.onNode(hasSetTextAction()).performTextInput("sample-event")
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).performScrollTo().performClick()
        assertEquals("sample-event", fake.joinedCode)
        compose.runOnIdle { fake.emit(EventJoinUiState.VerifyingRegistry) }
        details().assertDoesNotExist()
        compose.runOnIdle { fake.emit(EventJoinUiState.Sensing(ScanPhase.Sensing)) }
        details().assertIsDisplayed()
        backArrow()
        now().assertIsDisplayed()
        compose.onNodeWithTag(HomeScreenTestTags.NOW_TAB).assertIsSelected()
    }

    @Test fun aCodeJoinedFromNowOpensDetailsOverNow() {
        val app = fixture().launch()
        compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().performClick()
        app.submitCode()
    }

    @Test fun theCodeButtonAfterThirtySecondsOpensTheSameEntry() {
        val app = fixture().launch()
        compose.idleFor(31)
        compose.onHeading(app.text(R.string.now_state_headline_not_found_yet)).assertIsDisplayed()
        compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().performClick()
        app.submitCode()
    }

    /** Two instances would each hold their own stop confirmation. */
    @Test fun detailsSharesHomesViewModel() {
        val app = fixture(recording)
        val outcome = MutableStateFlow(NearbyEventSearchOutcome.SEARCHING)
        val session = object : EventJoinSession by app.session {
            override val nearbyEventSearchOutcome = outcome
        }
        compose.setContent { app.App(session) }
        compose.runOnIdle { assertEquals(1, outcome.subscriptionCount.value, "only EventJoinViewModel collects this") }
        app.openDetails()
        details().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, outcome.subscriptionCount.value) }
    }

    // endregion

    // region Back

    @Test fun backReturnsToNowAndKeepsSensing() {
        val app = fixture(recording).launch()
        listOf<() -> Unit>({ backArrow() }, { systemBack() }).forEach { back ->
            app.openDetails()
            details().assertIsDisplayed()
            back()
            details().assertDoesNotExist()
            now().assertIsDisplayed()
        }
        assertEquals(0, app.fake.leaveEventCallCount)
        assertEquals(recording, app.fake.state.value)
    }

    @Test fun backOnTheStopConfirmationMeansKeepSensing() {
        val app = fixture(recording).launch()
        app.openDetails()
        listOf<() -> Unit>({ backArrow() }, { systemBack() }).forEach { back ->
            compose.onNodeWithText(app.text(R.string.scan_close)).performClick()
            compose.onNodeWithText(app.text(R.string.scan_stop_heading)).assertExists()
            back()
            compose.onNodeWithText(app.text(R.string.scan_stop_heading)).assertDoesNotExist()
            details().assertIsDisplayed()
        }
        assertEquals(0, app.fake.leaveEventCallCount)
    }

    // endregion

    // region A refused join

    @Test fun aRefusedJoinKeepsDetailsOpenWithItsReasonAndBackKeepsItOnNow() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emit(refused) }
        val reason = app.text(R.string.event_join_error_network_required)
        details().assertIsDisplayed()
        status().assertDoesNotExist()
        compose.onNodeWithText(reason).assertIsDisplayed()

        backArrow()
        now().assertIsDisplayed()
        compose.onNodeWithText(reason).performScrollTo().assertIsDisplayed()
    }

    @Test fun aDeniedPermissionOffersSettingsOnDetailsAndOnNow() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emit(EventJoinUiState.PermissionDenied) }
        details().assertIsDisplayed()
        compose.onNodeWithText(app.text(R.string.event_join_status_permission_denied)).assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).performClick()
        assertTrue(app.fake.openedAppSettings)

        backArrow()
        compose.onNodeWithText(app.text(R.string.event_join_status_permission_denied)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).performScrollTo().assertIsDisplayed()
    }

    // endregion

    // region Closing

    private fun NowGraphFixture.stopFromDetails() {
        openDetails()
        compose.onNodeWithText(text(R.string.scan_close)).performClick()
        compose.onNodeWithText(text(R.string.scan_stop_confirm)).performScrollTo().performClick()
        assertEquals(1, fake.leaveEventCallCount)
        details().assertDoesNotExist()
    }

    @Test fun anOrdinaryStopClosesDetails() {
        val app = fixture(recording).launch()
        app.stopFromDetails()
        compose.onHeading("Sensing stopped").assertIsDisplayed()
    }

    /** The two results with a stop screen. Until there is one, it counts as done when the page closes. */
    @Test fun aStopThatSavedARecordClosesDetailsAndFinishesItsStopScreen() {
        val app = fixture(recording).launch()
        app.storeRecord()
        app.stopResult = ScanStopResult.Sealed(app.recordId, "Nearby gathering")
        app.stopFromDetails()
        compose.onHeading("You're done.").assertIsDisplayed()
        assertTrue(app.fake.finishStopScreenCalls > 0)
    }

    @Test fun aStopWhoseRecordWasNotSavedClosesDetailsAndFinishesItsStopScreen() {
        val app = fixture(recording).launch()
        app.stopResult = ScanStopResult.NoRecordSaved("Nearby gathering")
        app.stopFromDetails()
        compose.onHeading("Sensing stopped").assertIsDisplayed()
        assertTrue(app.fake.finishStopScreenCalls > 0)
    }

    @Test fun aStopWhileJoiningClosesDetails() {
        val app = fixture().launch()
        app.joinFromCard()
        details().assertIsDisplayed()
        compose.runOnIdle { app.fake.stopWith(ScanStopResult.Stopped(recordId = null, eventName = null)) }
        details().assertDoesNotExist()
        compose.onHeading("Sensing stopped").assertIsDisplayed()
    }

    /** beid#1300: the session ends with its period, without a Stop and so without a result. */
    @Test fun theEndOfThePeriodClosesDetails() {
        val app = fixture(recording).launch()
        app.openDetails()
        details().assertIsDisplayed()
        compose.runOnIdle { app.endPeriod() }
        details().assertDoesNotExist()
        compose.onHeading("Listening.").assertIsDisplayed()
    }

    @Test fun theEndOfThePeriodClosesDetailsAndItsStopConfirmation() {
        val app = fixture(recording).launch()
        app.openDetails()
        compose.onNodeWithText(app.text(R.string.scan_close)).performClick()
        compose.onNodeWithText(app.text(R.string.scan_stop_heading)).assertExists()
        compose.runOnIdle { app.endPeriod() }
        compose.onNodeWithText(app.text(R.string.scan_stop_heading)).assertDoesNotExist()
        details().assertDoesNotExist()
        compose.onHeading("Listening.").assertIsDisplayed()
        assertEquals(0, app.fake.leaveEventCallCount)
    }

    @Test fun anEarlierStopResultNeverClosesALiveOrRefusedJoin() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emitScanStopResult(app.stopResult) }
        details().assertIsDisplayed()
        compose.runOnIdle { app.fake.emit(refused) }
        details().assertIsDisplayed()
        compose.runOnIdle { app.fake.emit(recording) }
        details().assertIsDisplayed()
    }

    @Test fun aRestoredDetailsPageReturnsToNowWhenNothingIsLeftToShow() {
        val app = fixture(recording)
        var endedMeanwhile = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            if (endedMeanwhile) app.endPeriod()
            app.App()
        }
        app.openDetails()
        details().assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        details().assertIsDisplayed()

        endedMeanwhile = true
        restoration.emulateSavedInstanceStateRestore()
        details().assertDoesNotExist()
        compose.onHeading("Listening.").assertIsDisplayed()
    }

    // endregion

    // region "Send observations?" (beid#951)

    private val sending by lazy { ReportSending(File(folder.root, "report-sending-allowed-v2"), enabled = true) }

    private fun question() = compose.onNodeWithText("Send observations?")

    /** Details open with the join, not with the tap, and Now names the event that was chosen before the question. */
    private fun assertDetailsOpenAfterTheAnswer(answer: String, allows: Boolean) {
        val app = NowGraphFixture(folder.root, reportSending = sending).launch()
        val named = app.card.copy(beaconDisplayName = "Announced name", verifiedEventName = "Verified name")
        compose.runOnIdle { app.fake.emitNearbyEventCards(listOf(named)) }
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(named.eventCodeHashHex))
            .performScrollTo().performClick()
        question().assertIsDisplayed()
        details().assertDoesNotExist()
        assertEquals(emptyList(), app.fake.joins)

        compose.onNodeWithText(answer).performClick()
        question().assertDoesNotExist()
        details().assertIsDisplayed()
        assertEquals(listOf(named.eventCodeHashHex), app.fake.joins)
        assertEquals(allows, sending.choice.value.isAllowed)

        backArrow()
        compose.onNodeWithText("Verified name").assertExists()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun afterAllowDetailsOpenAndNowNamesTheEvent() = assertDetailsOpenAfterTheAnswer("Allow sending", allows = true)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun afterNotNowDetailsOpenAndNowNamesTheEvent() = assertDetailsOpenAfterTheAnswer("Not now", allows = false)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun detailsNeverAskAboutWaitingReportsAndNowDoes() {
        val app = NowGraphFixture(folder.root, recording, sending).launch()
        app.openDetails()
        compose.runOnIdle {
            sending.reportWaits()
            app.fake.emit(refused)
        }
        details().assertIsDisplayed()
        question().assertDoesNotExist()
        assertTrue(sending.choice.value.isAsking, "hiding the question must not answer it")

        backArrow()
        question().assertIsDisplayed()
    }

    // endregion

    // region Discovery after a Stop

    @Test fun discoveryStaysOffAfterAStopUntilLookForEvents() {
        val app = fixture(recording).launch()
        app.openDetails()
        compose.onNodeWithText(app.text(R.string.scan_close)).performClick()
        compose.onNodeWithText(app.text(R.string.scan_stop_confirm)).performScrollTo().performClick()
        now().assertIsDisplayed()
        assertEquals(0, app.fake.nearbyEventDiscoveryStartCalls, "returning to Now after a Stop starts nothing")

        compose.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        compose.onNodeWithTag(HomeScreenTestTags.NOW_TAB).performClick()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.idleFor(60)
        compose.onHeading(app.text(R.string.now_state_headline_stopped)).assertIsDisplayed()
        assertEquals(0, app.fake.nearbyEventDiscoveryStartCalls)

        compose.onNodeWithText(app.text(R.string.now_state_look_for_events)).performScrollTo().performClick()
        compose.onHeading(app.text(R.string.now_state_headline_listening)).assertIsDisplayed()
        assertEquals(1, app.fake.nearbyEventDiscoveryStartCalls)
    }

    // endregion
}
