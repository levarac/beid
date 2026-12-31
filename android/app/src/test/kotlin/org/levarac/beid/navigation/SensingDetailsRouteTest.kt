package org.levarac.beid.navigation

import android.app.Application
import android.provider.Settings
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import org.levarac.beid.sensing.SensingOpening
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.BluetoothUnavailableReason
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
import org.levarac.beid.ui.screens.sealedStop
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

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

    @Config(qualifiers = "en-rUS-w640dp-h320dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun openingControlsStayOutsideTheScrollAtMaximumTextAndKeepSensingReturnsToNow() {
        RuntimeEnvironment.setFontScale(2f)
        compose.activityRule.scenario.recreate()
        val app = fixture(recording)
        app.storeRecord()
        app.fake.emitLiveRecordStatus(LiveRecordStatus(Instant.EPOCH, true))
        var elapsed = 0L
        val arrival = SensingOpening(TestScope().backgroundScope, { elapsed }, null, { true })
        arrival.join(0)
        arrival.hear("a", 0)
        arrival.record(app.recordId, true)
        val session = object : EventJoinSession by app.session { override val opening = arrival }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { app.App(session) }
        app.openDetails()
        compose.onNodeWithText("Record created", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(ScanPanelTestTags.ELAPSED).assertDoesNotExist()
        stopButton().assertIsDisplayed()
        compose.onNode(hasTestTag("scan.stop-sensing") and hasAnyAncestor(hasScrollAction())).assertDoesNotExist()
        compose.runOnIdle { elapsed = 29_999 }
        restoration.emulateSavedInstanceStateRestore()
        stopButton().assertIsDisplayed()
        compose.runOnIdle {
            elapsed = 30_000
            arrival.refresh()
        }
        compose.onNodeWithText("Keep sensing").assertIsDisplayed()
        compose.onNode(hasTestTag("scan.arrival.done") and hasAnyAncestor(hasScrollAction())).assertDoesNotExist()
        compose.onNodeWithContentDescription("First moments").assertExists()
        compose.onNodeWithTag("scan.arrival.done").performClick()
        assertEquals(0, app.fake.leaveEventCallCount)
        compose.onNodeWithContentDescription("Record saved. Still sensing. Keep beid open to keep adding nearby devices.")
            .assertExists()
        app.openDetails()
        compose.onHeading("FIRST MOMENTS").assert(hasContentDescription("First moments"))
        compose.onNodeWithTag(ScanPanelTestTags.ELAPSED).assertExists()
        backArrow()
        compose.onNodeWithContentDescription("Stop sensing").performScrollTo().performClick()
        compose.stopQuestion().assertIsDisplayed()
        compose.onNodeWithTag("scan.stop-confirm.cancel").performClick()
        assertEquals(0, app.fake.leaveEventCallCount)
        app.radioOff()
        compose.onNodeWithContentDescription("Record saved").assertExists()
        compose.onNodeWithContentDescription("Stop sensing").assertDoesNotExist()
        compose.onNodeWithText("Still sensing. Keep beid open to keep adding nearby devices.", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test fun samePictureOnStopNowAndRecordDetail() {
        val app = fixture(recording)
        app.storeRecord()
        app.stopResult = sealedStop(app.recordId, "Nearby gathering")
        val arrival = SensingOpening(TestScope().backgroundScope, { 100L }, null, { false })
        arrival.join(0)
        arrival.hear("a", 0)
        arrival.record(app.recordId, true)
        val session = object : EventJoinSession by app.session {
            override val opening = arrival
            override fun leaveEvent() {
                arrival.stop(app.recordId)
                arrival.reset()
                app.session.leaveEvent()
            }
        }
        compose.setContent { app.App(session) }
        app.stopFromDetails()
        compose.onNodeWithTag("firstRings.picture").assert(hasContentDescription("First moments"))
        compose.onNodeWithText("Done").performClick()
        compose.onHeading("FIRST MOMENTS").assert(hasContentDescription("First moments"))
        compose.onNodeWithText("View record").performScrollTo().performClick()
        compose.onNodeWithTag("firstRings.picture").assert(hasContentDescription("First moments"))
        compose.onHeading("FIRST MOMENTS").assert(hasContentDescription("First moments"))
    }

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
                .assertTextEquals("RECORD SAVED")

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
        for (state in listOf(refused, EventJoinUiState.PermissionDenied, bluetoothOff, cannotTakePart)) {
            compose.runOnIdle { app.fake.emit(state) }
            compose.onNode(hasText("Can't join") and isHeading() and !hasAnyAncestor(hasScrollAction())).assertIsDisplayed()
            compose.onHeading("Sensing").assertDoesNotExist()
        }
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

    // endregion

    // region The Stop button and its question

    private fun stopButton() = compose.onNodeWithTag("scan.stop-sensing")

    /** Every phase of a joined session, also the wait for the first device. */
    @Test fun theStopButtonShowsInEveryPhaseOfASession() {
        val app = fixture(EventJoinUiState.Sensing(ScanPhase.Sensing)).launch()
        app.openDetails()
        val phases = listOf(
            ScanPhase.Sensing,
            ScanPhase.EventFound(event),
            ScanPhase.Recording(event, peersVerified = 3),
            ScanPhase.SignalLost(event, peersVerified = 3),
        )
        for (phase in phases) {
            compose.runOnIdle { app.fake.emit(EventJoinUiState.Sensing(phase)) }
            stopButton().assertIsDisplayed().assertTextEquals("Stop sensing")
            compose.onNodeWithText("Close").assertDoesNotExist()
        }
        compose.runOnIdle { app.fake.emit(refused) }
        details().assertIsDisplayed()
        stopButton().assertDoesNotExist()
    }

    /** A running join cannot be stopped, and leaving the page does not end it. */
    @Test fun whileAJoinIsCheckedThereIsNoStopButtonAndTheArrowLeavesTheJoinRunning() {
        val app = fixture().launch()
        for (checking in listOf(EventJoinUiState.RequestingPermission, EventJoinUiState.VerifyingRegistry)) {
            compose.runOnIdle { app.fake.emit(checking) }
            app.openDetails()
            details().assertIsDisplayed()
            stopButton().assertDoesNotExist()

            backArrow()
            now().assertIsDisplayed()
            assertEquals(checking, app.fake.state.value)
            assertEquals(0, app.fake.leaveEventCallCount)
        }
    }

    /** At twice the text size the page is longer than the window. The button stays below it all the same. */
    @Config(qualifiers = "en-rUS-w360dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun theStopButtonStaysBelowTheScrollingContent() {
        RuntimeEnvironment.setFontScale(2f)
        val app = fixture(recording)
        compose.activityRule.scenario.recreate()
        app.launch()
        app.openDetails()
        stopButton().assertIsDisplayed()
        compose.onNode(hasTestTag("scan.stop-sensing") and hasAnyAncestor(hasScrollAction())).assertDoesNotExist()
        val content = compose.onNode(hasScrollAction()).fetchSemanticsNode()
        assertTrue(content.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f, "the content scrolls")
        assertTrue(content.boundsInRoot.bottom <= stopButton().fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun beforeTheFirstDeviceAStopEndsTheSessionWithoutAQuestion() {
        val app = fixture(EventJoinUiState.Sensing(ScanPhase.Sensing))
        app.currentRecordId = null
        app.stopResult = ScanStopResult.Stopped(recordId = null, eventName = null)
        app.launch().openDetails()
        compose.tapStop()
        compose.stopQuestion().assertDoesNotExist()
        assertEquals(1, app.fake.leaveEventCallCount)
        details().assertDoesNotExist()
        compose.onHeading("Sensing stopped").assertIsDisplayed()
    }

    private fun assertTheQuestionSays(message: String, hasRecord: Boolean) {
        val app = fixture(recording)
        if (!hasRecord) app.currentRecordId = null
        app.launch().openDetails()
        compose.tapStop()
        compose.stopQuestion().assertIsDisplayed()
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithTag("scan.stop-confirm.stop").assertIsDisplayed().assertTextEquals("Stop sensing")
        compose.onNodeWithTag("scan.stop-confirm.cancel").assertIsDisplayed().assertTextEquals("Cancel")
        // The page stays as it is below the question.
        compose.onHeading("Sensing").assertExists()
        compose.onHeading("Nearby gathering").assertExists()
        stopButton().assertExists()
        assertEquals(0, app.fake.leaveEventCallCount)
    }

    @Test fun theQuestionWithARecordLiesOverTheUnchangedPage() = assertTheQuestionSays(
        "This ends your sensing session at this event. Any saved Record stays in Records on this device.",
        hasRecord = true,
    )

    @Test fun theQuestionWithoutARecordLiesOverTheUnchangedPage() = assertTheQuestionSays(
        "This ends your sensing session at this event. No Record has been created yet.",
        hasRecord = false,
    )

    private fun tapOutsideTheDialog() = compose.runOnIdle {
        val dialog = ShadowDialog.getLatestDialog()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val touch = MotionEvent.obtain(0, 0, action, -100f, -100f, 0)
            dialog.onTouchEvent(touch)
            touch.recycle()
        }
    }

    @Test fun cancelBackAndATapOutsideKeepTheSession() {
        val app = fixture(recording).launch()
        app.openDetails()
        val answers = mapOf<String, () -> Unit>(
            "Cancel" to { compose.onNodeWithTag("scan.stop-confirm.cancel").performClick() },
            "Back" to { compose.backInTheDialog() },
            "outside" to { tapOutsideTheDialog() },
        )
        for ((_, answer) in answers) {
            compose.tapStop()
            compose.stopQuestion().assertIsDisplayed()
            answer()
            compose.stopQuestion().assertDoesNotExist()
            details().assertIsDisplayed()
        }
        assertEquals(0, app.fake.leaveEventCallCount)
        assertEquals(recording, app.fake.state.value)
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
        compose.onNodeWithText("No network connection").assertDoesNotExist()
    }

    private val headingOfTheContent = isHeading() and hasAnyAncestor(hasScrollAction()) and
        hasAnyAncestor(hasTestTag(SensingDetailsTestTags.ROOT))
    private fun assertRefused(heading: String, title: String) {
        details().assertIsDisplayed()
        compose.onNode(headingOfTheContent).assertTextEquals(heading)
        compose.onNodeWithText(title).assertIsDisplayed()
    }
    private fun NowGraphFixture.joinNamedEventAndRefuse() {
        compose.runOnIdle { fake.emitNearbyEventCards(listOf(card.copy(verifiedEventName = "Verified name"))) }
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(card.eventCodeHashHex)).performScrollTo().performClick()
        compose.runOnIdle { fake.emit(refused) }
        assertRefused("Verified name", "No network connection")
    }
    private fun openCodeEntry() =
        compose.onNodeWithContentDescription("Enter event code instead").performScrollTo().performClick()

    @Test fun aRefusedEventWithoutAVerifiedNameIsNotNamed() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emit(refused) }
        assertRefused("Can't join", "No network connection")
    }

    @Test fun backFromTheCodeEntryReturnsToTheRefusal() {
        val app = fixture().launch()
        app.joinNamedEventAndRefuse()
        for (back in listOf({ compose.onNodeWithTag(EventJoinScreenTestTags.MANUAL_BACK_BUTTON).performClick(); Unit }, { systemBack() })) {
            openCodeEntry()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            details().assertDoesNotExist()
            back()
            compose.waitForIdle()
            assertRefused("Verified name", "No network connection")
        }
        backArrow()
        now().assertIsDisplayed()
    }

    @Test fun theCodeEntryOpensWithoutTheReasonOfTheRefusedJoinAndShowsItsOwn() {
        val app = fixture().launch()
        app.joinNamedEventAndRefuse()
        openCodeEntry()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.FIELD_ERROR).assertDoesNotExist()

        compose.onNode(hasSetTextAction()).performTextInput("sample-event")
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).performScrollTo().performClick()
        compose.runOnIdle { app.fake.emit(EventJoinUiState.VerifyingRegistry) }
        compose.runOnIdle { app.fake.emit(refused) }
        compose.onNodeWithTag(EventJoinScreenTestTags.FIELD_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.text(R.string.event_join_error_network_required)).assertExists()
    }

    /** `submitCode` goes back once from Sensing details and must then be on Now. */
    @Test fun aCodeJoinedFromARefusalOpensDetailsOnceOverNow() {
        val app = fixture().launch()
        app.joinNamedEventAndRefuse()
        openCodeEntry()
        app.submitCode()
        details().assertDoesNotExist()
    }

    /** The name belongs to the first event, and the refused code to another join. */
    @Test fun aCodeRefusedAfterANamedEventIsNotShownUnderItsName() {
        val app = fixture().launch()
        app.joinNamedEventAndRefuse()
        openCodeEntry()
        compose.runOnIdle {
            app.fake.emit(EventJoinUiState.VerifyingRegistry)
            app.fake.emit(EventJoinUiState.JoinFailed(EventJoinFailureReason.EVENT_NOT_FOUND))
        }
        systemBack()
        compose.waitForIdle()
        assertRefused("Can't join", "Code not registered")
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

    private val bluetoothOff = EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)
    private val cannotTakePart = EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.NOT_SUPPORTED)

    @Test fun bluetoothThatIsOffIsExplainedOnDetailsAndOnlyByItsOwnBlockOnNow() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emit(bluetoothOff) }
        app.radioOff()
        assertRefused("Can't join", "Bluetooth is off")
        compose.onNodeWithText("Open Settings").performClick()
        val started = shadowOf(app.context.applicationContext as Application).nextStartedActivity
            ?: shadowOf(compose.activity).nextStartedActivity
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, started?.action)
        assertFalse(app.fake.openedAppSettings)

        backArrow()
        compose.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Turn on Bluetooth, then join again.").assertDoesNotExist()
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertDoesNotExist()
    }

    @Test fun aPhoneThatCannotTakePartIsToldSoOnDetailsAndOnNow() {
        val app = fixture().launch()
        app.joinFromCard()
        compose.runOnIdle { app.fake.emit(cannotTakePart) }
        assertRefused("Can't join", "This phone can't join events")

        backArrow()
        compose.onNodeWithText("beid needs a phone that can send Bluetooth signals to nearby devices, and this one can't.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertDoesNotExist()
    }

    /** The page below the entry has nothing left to say, so Back must end on Now. */
    @Test fun bluetoothComingBackKeepsTheCodeEntryAndItsCodeAndBackLeadsToNow() {
        val app = fixture().launch()
        app.joinNamedEventAndRefuse()
        openCodeEntry()
        compose.onNode(hasSetTextAction()).performTextInput("sample-event")
        compose.runOnIdle { app.fake.emit(bluetoothOff) }
        compose.onNodeWithText("Turn on Bluetooth, then join again.").performScrollTo().assertIsDisplayed()

        compose.runOnIdle { app.fake.emit(EventJoinUiState.Idle) }
        compose.onNodeWithText("Turn on Bluetooth, then join again.").assertDoesNotExist()
        compose.onNodeWithText("sample-event").assertIsDisplayed()

        systemBack()
        compose.waitForIdle()
        details().assertDoesNotExist()
        now().assertIsDisplayed()
    }

    // endregion

    // region Closing

    private fun NowGraphFixture.stopFromDetails() {
        openDetails()
        compose.tapStop()
        compose.confirmStop()
        assertEquals(1, fake.leaveEventCallCount)
        compose.stopQuestion().assertDoesNotExist()
    }

    @Test fun anOrdinaryStopClosesDetails() {
        val app = fixture(recording).launch()
        app.stopFromDetails()
        details().assertDoesNotExist()
        compose.onHeading("Sensing stopped").assertIsDisplayed()
    }

    /** The screen stays until the person leaves it, and any way of leaving finishes it. */
    private fun assertTheStopScreenStaysUntil(
        result: (NowGraphFixture) -> ScanStopResult,
        title: String,
        nowHeadline: String,
        leave: () -> Unit,
    ) {
        val app = fixture(recording)
        app.storeRecord()
        app.stopResult = result(app)
        app.launch().stopFromDetails()
        compose.idleFor(30)
        details().assertIsDisplayed()
        compose.onNode(hasText(title) and isHeading() and hasNoScrollingAncestor).assertIsDisplayed()
        stopButton().assertDoesNotExist()
        compose.onHeading("Sensing").assertDoesNotExist()
        assertEquals(0, app.fake.finishStopScreenCalls)

        leave()
        details().assertDoesNotExist()
        compose.onHeading(nowHeadline).assertIsDisplayed()
        assertTrue(app.fake.finishStopScreenCalls > 0)
    }

    private val hasNoScrollingAncestor = !hasAnyAncestor(hasScrollAction())

    private fun assertRecordSavedStaysUntil(leave: () -> Unit) = assertTheStopScreenStaysUntil(
        { sealedStop(it.recordId, "Nearby gathering") }, "Record saved", "You're done.", leave,
    )

    private fun assertRecordNotSavedStaysUntil(leave: () -> Unit) = assertTheStopScreenStaysUntil(
        { ScanStopResult.NoRecordSaved("Nearby gathering") }, "Record not saved", "Sensing stopped", leave,
    )

    @Test fun recordSavedStaysUntilDone() = assertRecordSavedStaysUntil { compose.onNodeWithText("Done").performClick() }
    @Test fun recordSavedStaysUntilTheArrow() = assertRecordSavedStaysUntil { backArrow() }
    @Test fun recordSavedStaysUntilSystemBack() = assertRecordSavedStaysUntil { systemBack() }

    @Test fun recordNotSavedStaysUntilItsButton() = assertRecordNotSavedStaysUntil {
        compose.onNodeWithText("Your Record could not be saved for this session. Return to Now to join again.")
            .assertIsDisplayed()
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.onNodeWithText("Back to Now").performScrollTo().performClick()
    }
    @Test fun recordNotSavedStaysUntilTheArrow() = assertRecordNotSavedStaysUntil { backArrow() }
    @Test fun recordNotSavedStaysUntilSystemBack() = assertRecordNotSavedStaysUntil { systemBack() }

    /** Built again after its stop screen was finished, as after a rotation, the page has nothing left to show. */
    @Test fun aFinishedStopScreenDoesNotComeBack() {
        val app = fixture(recording)
        app.storeRecord()
        app.stopResult = sealedStop(app.recordId, "Nearby gathering")
        val restoration = StateRestorationTester(compose)
        restoration.setContent { app.App() }
        app.stopFromDetails()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        details().assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        details().assertDoesNotExist()
        compose.onHeading("You're done.").assertIsDisplayed()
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
        compose.tapStop()
        compose.stopQuestion().assertExists()
        compose.runOnIdle { app.endPeriod() }
        compose.stopQuestion().assertDoesNotExist()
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
        compose.tapStop()
        compose.confirmStop()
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
