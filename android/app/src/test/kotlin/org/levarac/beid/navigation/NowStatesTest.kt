package org.levarac.beid.navigation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.NearbyEventCardVerification
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.LocalSessionRadarClock
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.NowStateTestTags
import org.levarac.beid.ui.screens.RecordDetailScreenTestTags
import org.levarac.beid.ui.screens.SensingDetailsTestTags
import org.levarac.beid.ui.screens.nowHeadline
import org.levarac.beid.ui.screens.sealedStop
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Now's state views through the production graph, driven by the session's own state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowStatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val event = ScanEventSession("ABC123", eventName = "Nearby gathering")
    private val recording = EventJoinUiState.Sensing(ScanPhase.Recording(event, peersVerified = 12))
    private val signalLost = EventJoinUiState.Sensing(ScanPhase.SignalLost(event, peersVerified = 12))
    private var clockMillis = 1_764_000_000_000L
    private var clockReads = 0

    private fun launch(initial: EventJoinUiState = EventJoinUiState.Idle, fontScale: Float = 1f): NowGraphFixture {
        val app = NowGraphFixture(folder.root, initial)
        val clock = { clockReads += 1; clockMillis }
        compose.setContent {
            CompositionLocalProvider(
                LocalSessionRadarClock provides clock,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                BeidAppTheme { AppNavHost(app.session, app.store, clockPreflight = { rememberUnansweredClockPreflight() }) }
            }
        }
        compose.waitForIdle()
        return app
    }

    private fun NowGraphFixture.assertHeadline(kind: NowStateKind) =
        compose.onHeading(context.getString(nowHeadline(kind))).performScrollTo().assertIsDisplayed()

    /** Moves the clock and lets Now's one-second tick read it. */
    private fun advance(seconds: Long) {
        clockMillis += seconds * 1_000
        tick()
    }

    /** Effects of a composition wait on Compose's test clock, not on the looper's. */
    private fun tick() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun assertMetric(name: String, value: String) {
        compose.onNodeWithTag(NowStateTestTags.metric(name)).assert(hasAnyDescendant(hasText(value)))
    }

    @Test fun listening() {
        launch().assertHeadline(NowStateKind.LISTENING)
        compose.onNodeWithTag(NowStateTestTags.STATUS).assertExists()
    }

    @Test fun listeningPaused() {
        val app = launch()
        app.radioOff()
        app.assertHeadline(NowStateKind.LISTENING_PAUSED)
        compose.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).performScrollTo().assertIsDisplayed()
    }

    @Test fun eventNearbyAndEachCandidatesOwnReason() {
        val app = launch()
        compose.runOnIdle {
            app.fake.emitNearbyEventCards(
                listOf(
                    app.card,
                    NearbyEventCard("Checking", eventCodeHashHex = "01"),
                    NearbyEventCard("Retrying", eventCodeHashHex = "02", verification = NearbyEventCardVerification.RETRYING),
                    NearbyEventCard("Unknown", eventCodeHashHex = "03", verification = NearbyEventCardVerification.NOT_REGISTERED),
                ),
            )
        }
        app.assertHeadline(NowStateKind.EVENT_NEARBY)
        listOf(
            "01" to R.string.now_state_candidate_checking,
            "02" to R.string.event_join_verification_retrying,
            "03" to R.string.event_join_verification_not_registered,
        ).forEach { (hash, sentence) ->
            compose.onNodeWithText(app.context.getString(sentence)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(hash)).assertIsNotEnabled()
        }
    }

    @Test fun notFoundYet() {
        val app = launch()
        // The wait can start a moment after the clock this moves; HomeStandbyViewModelTest checks the exact limit.
        compose.idleFor(31)
        app.assertHeadline(NowStateKind.NOT_FOUND_YET)
        app.codeButton().performScrollTo().assertIsDisplayed()
        app.smallCodeControl().assertDoesNotExist()
    }

    /** Both forms carry one tag. The small one is drawn in capitals, so its words are its description. */
    private fun NowGraphFixture.smallCodeControl() =
        compose.onNode(hasTestTag(NowScreenTestTags.ENTER_CODE) and hasContentDescription(context.getString(R.string.now_state_enter_code)))

    private fun NowGraphFixture.codeButton() =
        compose.onNode(hasTestTag(NowScreenTestTags.ENTER_CODE) and hasText(context.getString(R.string.now_state_enter_code)))

    @Test fun codeEntryIsASmallControlFromTheStartOfListening() {
        val app = launch()
        app.smallCodeControl().performScrollTo().assertIsDisplayed()
        compose.idleFor(29)
        app.assertHeadline(NowStateKind.LISTENING)
        app.smallCodeControl().performScrollTo().assertIsDisplayed()
        app.codeButton().assertDoesNotExist()
    }

    @Test fun onlyAJoinableEventTakesTheSmallCodeControlAway() {
        val app = launch()
        compose.runOnIdle { app.fake.emitNearbyEventCards(listOf(app.card.copy(eventIdHex = null))) }
        app.smallCodeControl().performScrollTo().assertIsDisplayed()
        compose.runOnIdle { app.fake.emitNearbyEventCards(listOf(app.card)) }
        compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE).assertDoesNotExist()
        compose.runOnIdle { app.fake.emitNearbyEventCards(emptyList()) }
        app.smallCodeControl().performScrollTo().assertIsDisplayed()
    }

    @Test fun bluetoothOffTakesTheSmallCodeControlAway() {
        val app = launch()
        app.smallCodeControl().performScrollTo().assertIsDisplayed()
        app.radioOff()
        app.assertHeadline(NowStateKind.LISTENING_PAUSED)
        compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE).assertDoesNotExist()
    }

    @Test fun joiningCoversEveryStepBeforeTheEventIsFound() {
        val app = launch(EventJoinUiState.RequestingPermission)
        app.assertHeadline(NowStateKind.JOINING)
        listOf(EventJoinUiState.VerifyingRegistry, EventJoinUiState.Sensing(ScanPhase.Sensing)).forEach { step ->
            compose.runOnIdle { app.fake.emit(step) }
            app.assertHeadline(NowStateKind.JOINING)
        }
    }

    /** Joins [NowGraphFixture.card] with these two names and goes back to Now. */
    private fun NowGraphFixture.joinFromCard(verifiedName: String?) {
        val named = card.copy(beaconDisplayName = "Announced name", verifiedEventName = verifiedName)
        compose.runOnIdle { fake.emitNearbyEventCards(listOf(named)) }
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(card.eventCodeHashHex)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertHeadline(NowStateKind.JOINING)
        compose.onNodeWithText("Announced name").assertDoesNotExist()
    }

    private fun assertJoiningWithoutAName() {
        compose.onNodeWithText("Joining event…").assertExists()
        compose.onNodeWithText("JOINING").assertDoesNotExist()
    }

    @Test fun joiningNamesTheChosenEventAtOnceWithItsVerifiedName() {
        val app = launch()
        app.joinFromCard(verifiedName = "Verified name")
        compose.onNodeWithText("JOINING").assertExists()
        compose.onNodeWithText("Verified name").assertExists()

        // Refused, and then a join by code: it has no name of its own.
        compose.runOnIdle { app.fake.emit(EventJoinUiState.PermissionDenied) }
        compose.runOnIdle { app.fake.emit(EventJoinUiState.VerifyingRegistry) }
        app.assertHeadline(NowStateKind.JOINING)
        compose.onNodeWithText("Verified name").assertDoesNotExist()
        assertJoiningWithoutAName()
    }

    @Test fun joiningNeverShowsAnUnverifiedName() {
        launch().joinFromCard(verifiedName = null)
        assertJoiningWithoutAName()
    }

    @Test fun aStopWhileJoiningIsStoppedWithoutARecordOrAName() {
        val app = launch()
        app.joinFromCard(verifiedName = "Verified name")
        compose.runOnIdle { app.fake.stopWith(ScanStopResult.Stopped(recordId = null, eventName = null)) }
        app.assertHeadline(NowStateKind.STOPPED)
        compose.onNodeWithText("No Record was created for this session.").assertIsDisplayed()
        compose.onNodeWithText("Verified name").assertDoesNotExist()
        app.viewRecordLink().assertDoesNotExist()
    }

    @Test fun eventFound() {
        val app = launch(EventJoinUiState.Sensing(ScanPhase.EventFound(event)))
        app.assertHeadline(NowStateKind.EVENT_FOUND)
        compose.onNodeWithText("Nearby gathering").assertExists()
    }

    /** iOS `EventSession.name`: the verified name, or the code when the event has none. */
    @Test fun aJoinedEventWithoutANameShowsItsCode() {
        val unnamed = ScanEventSession("ABC123")
        val app = launch(EventJoinUiState.Sensing(ScanPhase.EventFound(unnamed)))
        app.assertHeadline(NowStateKind.EVENT_FOUND)
        compose.onNodeWithText("JOINING").assertExists()
        compose.onNodeWithText("ABC123").assertExists()
        compose.onNodeWithText("Joining event…").assertDoesNotExist()

        compose.runOnIdle { app.fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(unnamed, peersVerified = 1))) }
        app.assertHeadline(NowStateKind.RECORDING)
        compose.onHeading("ABC123").assertExists()

        compose.runOnIdle { app.fake.emit(EventJoinUiState.Sensing(ScanPhase.SignalLost(unnamed, peersVerified = 1))) }
        app.assertHeadline(NowStateKind.SIGNAL_LOST)
        compose.onHeading("ABC123").assertExists()
    }

    @Test fun recordingAndItsPausedForm() {
        val app = launch(recording)
        app.assertHeadline(NowStateKind.RECORDING)
        compose.onHeading("Nearby gathering").assertExists()
        compose.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).assertDoesNotExist()
        app.radioOff()
        app.assertHeadline(NowStateKind.RECORDING_PAUSED)
        compose.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).assertExists()
        assertEquals(0, app.fake.leaveEventCallCount)
    }

    @Test fun signalLost() {
        launch(signalLost).assertHeadline(NowStateKind.SIGNAL_LOST)
    }

    @Test fun anActiveSessionHasNoStopOnHome() {
        val app = launch(recording)
        compose.onNodeWithText("Stop sensing").assertDoesNotExist()
        compose.onNodeWithContentDescription(app.context.getString(R.string.home_account_title)).assertIsDisplayed()
    }

    @Test fun recordCreatedFollowsTheStoredRecordAndNotThePhase() {
        val app = launch(recording)
        compose.onNodeWithTag(NowStateTestTags.RECORD_CREATED).assertDoesNotExist()
        compose.runOnIdle { app.fake.emitLiveRecordStatus(LiveRecordStatus(recordIsStored = true)) }
        compose.onNodeWithTag(NowStateTestTags.RECORD_CREATED).assertExists()
    }

    @Test fun recentDevicesAreThoseHeardInTheLastFiveMinutesAndTotalIsTheSessions() {
        val app = launch(recording)
        compose.runOnIdle {
            app.fake.emitRadarPeers(
                listOf(SensingRadarPeerSignal("a", null), SensingRadarPeerSignal("b", null)),
                heardAtMillis = clockMillis,
            )
        }
        assertMetric("recent", "2")
        assertMetric("total", "12")
        // Nothing republishes: only the tick can notice the silence, and "b" was heard again.
        app.fake.hearRadarPeer("b", clockMillis + 200_000)
        advance(299)
        assertMetric("recent", "2")
        advance(1)
        assertMetric("recent", "1")
        assertMetric("total", "12")
    }

    @Test fun elapsedIsZeroBeforeTheFirstSightingAndCountsFromIt() {
        val app = launch(recording)
        advance(30)
        assertMetric("elapsed", "0:00")
        compose.runOnIdle {
            app.fake.emitLiveRecordStatus(LiveRecordStatus(firstSightingAt = Instant.ofEpochMilli(clockMillis - 65_000)))
        }
        assertMetric("elapsed", "1:05")
        advance(5)
        assertMetric("elapsed", "1:10")
        advance(3_529)
        assertMetric("elapsed", "59:59")
        advance(1)
        assertMetric("elapsed", "1:00:00")
    }

    @Test fun theTickRunsOnlyWhileNowIsVisible() {
        launch(recording)
        val whileShown = clockReads
        tick()
        assertTrue(clockReads > whileShown, "the tick runs")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val reads = clockReads
        repeat(5) { tick() }
        assertEquals(reads, clockReads)
    }

    private val name = "Nearby gathering"
    private fun NowGraphFixture.viewRecordLink() =
        compose.onNodeWithContentDescription(context.getString(R.string.now_state_view_record))

    @Test fun stoppedWithoutARecordOffersNone() {
        val app = launch()
        compose.runOnIdle { app.fake.emitScanStopResult(ScanStopResult.Stopped(null, name)) }
        app.assertHeadline(NowStateKind.STOPPED)
        app.viewRecordLink().assertDoesNotExist()
    }

    @Test fun aStoredButUnsignedRecordIsStoppedAndCanBeOpened() {
        val app = launch()
        app.storeRecord()
        compose.runOnIdle { app.fake.emitScanStopResult(ScanStopResult.Stopped(app.recordId, name)) }
        app.assertHeadline(NowStateKind.STOPPED)
        app.viewRecordLink().performScrollTo().performClick()
        compose.onNodeWithTag(RecordDetailScreenTestTags.SELF_PROOF_VALUE).assertExists()
    }

    /** Home opens "Record saved" for a result that comes while it is on top. Now shows the rest after it. */
    private fun leaveRecordSaved() {
        compose.onNodeWithTag("scan.sealed.done").assertIsDisplayed().performClick()
        compose.onNodeWithTag(SensingDetailsTestTags.ROOT).assertDoesNotExist()
    }

    @Test fun savedNeedsTheSignedRecordToStillBeStored() {
        val app = launch()
        compose.runOnIdle { app.fake.emitScanStopResult(sealedStop(UUID.randomUUID(), name)) }
        leaveRecordSaved()
        app.assertHeadline(NowStateKind.STOPPED)
        app.viewRecordLink().assertDoesNotExist()

        app.storeRecord()
        compose.runOnIdle { app.fake.emitScanStopResult(sealedStop(app.recordId, name)) }
        leaveRecordSaved()
        app.assertHeadline(NowStateKind.SAVED)
        compose.onNodeWithText(name).assertExists()
        compose.onNodeWithText(app.context.getString(R.string.now_state_view_record)).performScrollTo().performClick()
        compose.onNodeWithTag(RecordDetailScreenTestTags.SELF_PROOF_VALUE).assertExists()
    }

    @Test fun savedNamesTheEventAsItsStoredRecordDoes() {
        val app = launch()
        app.storeRecord(eventName = "Stored name")
        compose.runOnIdle { app.fake.stopWith(sealedStop(app.recordId, eventName = null)) }
        leaveRecordSaved()
        app.assertHeadline(NowStateKind.SAVED)
        compose.onNodeWithText("Stored name").assertExists()
    }

    @Test fun savedShowsTheCodeOfAnEventWithoutAName() {
        val app = launch()
        app.storeRecord(eventName = null)
        compose.runOnIdle { app.fake.stopWith(sealedStop(app.recordId, eventName = null)) }
        leaveRecordSaved()
        app.assertHeadline(NowStateKind.SAVED)
        compose.onNodeWithText("nearby-gathering").assertExists()
    }

    // Where Now is scrolled to. The window is smaller than every state at this text size.

    private fun offset(): Float = compose.onNodeWithTag(NowScreenTestTags.ROOT).fetchSemanticsNode()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun scrollDown(by: Float = 10_000f): Float {
        compose.onNodeWithTag(NowScreenTestTags.ROOT).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        compose.waitForIdle()
        return offset().also { assertTrue(it > 0f, "Now scrolls") }
    }

    private fun assertAtTheTop(headline: String) {
        compose.onHeading(headline).assertIsDisplayed()
        assertEquals(0f, offset())
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun nowStartsAtTheTopWhenASessionStartsWhenItEndsAndWhenListeningStartsAgain() {
        val app = launch(fontScale = 2f)
        scrollDown()
        compose.runOnIdle { app.fake.emit(EventJoinUiState.VerifyingRegistry) }
        assertAtTheTop("Joining.")

        scrollDown()
        compose.runOnIdle { app.fake.stopWith(ScanStopResult.Stopped(recordId = null, eventName = null)) }
        assertAtTheTop("Sensing stopped")

        scrollDown()
        compose.onNodeWithText("Look for events").performClick()
        assertAtTheTop("Listening.")
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun withinASessionNowStaysWhereItIs() {
        val app = launch(EventJoinUiState.VerifyingRegistry, fontScale = 2f)
        val joining = scrollDown(by = 40f)
        listOf(EventJoinUiState.Sensing(ScanPhase.EventFound(event)), recording, signalLost).forEach { step ->
            compose.runOnIdle { app.fake.emit(step) }
            assertEquals(joining, offset(), "$step")
        }
    }

    /** Home is saved and built again around Sensing details. What it saved while listening belongs to that time only. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aPositionSavedBeforeASessionDoesNotReturnDuringOrAfterIt() {
        val app = launch(fontScale = 2f)
        compose.runOnIdle { app.fake.emitNearbyEventCards(listOf(app.card)) }
        scrollDown()
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(app.card.eventCodeHashHex)).performClick()
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertAtTheTop("Joining.")

        compose.runOnIdle {
            app.fake.emitNearbyEventCards(emptyList())
            app.endPeriod()
        }
        assertAtTheTop("Listening.")
    }

    /** The session ends behind Sensing details, so Home is built again for another group than the one it saved. */
    private fun assertTopAfterEndingOnDetails(headline: String, end: NowGraphFixture.() -> Unit) {
        val app = launch(recording, fontScale = 2f)
        scrollDown()
        // A click by action, because scrolling to the button would move Now.
        compose.onNodeWithText("Sensing details").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag(SensingDetailsTestTags.ROOT).assertIsDisplayed()
        compose.runOnIdle { app.end() }
        assertAtTheTop(headline)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun nowStartsAtTheTopAfterAPeriodThatEndsOnDetails() =
        assertTopAfterEndingOnDetails("Listening.") { endPeriod() }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun nowStartsAtTheTopAfterAStopOnDetails() =
        assertTopAfterEndingOnDetails("Sensing stopped") { fake.stopWith(stopResult) }

    @Test fun nowHasOneHeadlineAndNoSeparateTitle() {
        val app = launch()
        compose.onNode(isHeading() and hasAnyAncestor(hasTestTag(NowScreenTestTags.ROOT))).assertTextEquals(
            app.context.getString(nowHeadline(NowStateKind.LISTENING)),
        )
    }
}
