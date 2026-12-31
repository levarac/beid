package org.levarac.beid.ui.screens

import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.navigation.LocalOpenAboutSensing
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.ui.designsystem.SensingRadar
import org.levarac.beid.ui.designsystem.SensingWindowBars
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The live Sensing panel in its four phases, and the join on its way before it.
 *
 * Robolectric-backed Compose test — see android/README.md "Testing" for why
 * this runs as a JVM `:app:testDebugUnitTest` test instead of an
 * instrumented `androidTest`. Native graphics, because text must be measured.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h1000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanFlowScreensTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val event = ScanEventSession(eventCode = "ABC123", eventName = "Community meetup")
    private val eventFound = ScanPhase.EventFound(event)
    private val recording = ScanPhase.Recording(event, peersVerified = 3)
    private val signalLost = ScanPhase.SignalLost(event, peersVerified = 3)

    /** The first device is heard in the window that starts at 9:30. */
    private val firstSighting = Instant.parse("2026-10-25T09:32:10Z")
    private val heardOnce = LiveRecordStatus(firstSightingAt = firstSighting, recordIsStored = false)
    private val stored = LiveRecordStatus(firstSightingAt = firstSighting, recordIsStored = true)
    private val zone = TimeZone.getDefault()
    private var now = Instant.parse("2026-10-25T09:34:15Z")
    private var evaluations = 0

    @Before fun useUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    /** An evaluator that counts its calls. Each of [counts] is a window's start and its devices. */
    private fun metrics(vararg counts: Pair<String, Int>): () -> ScanSessionMetrics {
        val input = createAggregationObservationInput()
        for ((start, count) in counts) {
            val window = Instant.parse(start).epochSecond / 300
            repeat(count) { assertTrue(addAggregationObservation(input, window, "peer-$it", null, false)) }
        }
        val aggregate: SessionAggregate = aggregateObservationsForSession(input, windowsPerBand = 1)
        return {
            evaluations++
            ScanSessionMetrics(aggregate = aggregate)
        }
    }

    private fun peers(count: Int) = List(count) { SensingRadarPeerSignal("d0000a0$it", -50.0) }

    private var phase by mutableStateOf<ScanPhase>(ScanPhase.Sensing)
    private var live by mutableStateOf(LiveSession())

    private fun show(
        shown: ScanPhase,
        session: LiveSession = LiveSession(heardOnce, metrics("2026-10-25T09:30:00Z" to 3)),
        peers: List<SensingRadarPeerSignal> = emptyList(),
        width: Dp = 363.dp,
        fontScale: Float = 1f,
        showSimulateSignalLost: Boolean = false,
        onSimulateSignalLost: () -> Unit = {},
        onResumeSensing: () -> Unit = {},
        onOpenAbout: (() -> Unit)? = {},
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) {
        phase = shown
        live = session
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalSessionRadarClock provides { now.toEpochMilli() },
                LocalSessionMetricsDispatcher provides dispatcher,
                LocalOpenAboutSensing provides onOpenAbout,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                BeidAppTheme {
                    Column(Modifier.width(width).verticalScroll(rememberScrollState())) {
                        ScanFlowScreen(
                            phase = phase,
                            liveSession = live,
                            showSimulateSignalLost = showSimulateSignalLost,
                            onSimulateSignalLost = onSimulateSignalLost,
                            onResumeSensing = onResumeSensing,
                            radarPeers = peers,
                            radarPeerLastHeardAtMillis = { now.toEpochMilli() },
                        )
                    }
                }
            }
        }
    }

    /** Moves the wall clock and lets the one-second ticker fire once. */
    private fun tick(to: String) {
        now = Instant.parse(to)
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.mainClock.advanceTimeByFrame()
    }

    /** JDK 21 puts a narrow no-break space before AM and PM, JDK 17 an ordinary one. */
    private fun plainSpaces(text: String) = text.replace('\u202F', ' ')

    private fun node(tag: String) = composeTestRule.onNodeWithTag(tag)

    private fun textsOf(tag: String): List<String> = node(tag).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.Text).orEmpty().map { plainSpaces(it.text) }

    /** Every text in the content, in reading order; the bars speak through their description instead. */
    private fun allTexts(): List<String> = composeTestRule
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        .flatMap { it.config[SemanticsProperties.Text] }.map { plainSpaces(it.text) }

    private fun spokenBars(): String? = node(SensingWindowBars.TEST_TAG).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.let(::plainSpaces)

    private fun bounds(tag: String): Rect = node(tag).fetchSemanticsNode().boundsInRoot

    private fun assertAbsent(text: String) =
        composeTestRule.onAllNodesWithText(text, substring = true, ignoreCase = true, useUnmergedTree = true)
            .assertCountEquals(0)

    // region The four phases

    @Test
    fun waitingListensAndSaysThatSensingHasNotStarted() {
        show(ScanPhase.Sensing, LiveSession())

        assertEquals(
            listOf(
                "SENSING",
                "Listening for nearby devices…",
                "HEARD IN THE LAST 5 MINUTES",
                "LOOKING FOR PEERS · STAY NEARBY",
                "0", "DEVICES HEARD",
                "0:00", "ELAPSED",
                "Keep the app open. Sensing starts when beid hears another device at this event.",
            ),
            allTexts(),
        )
        node(ScanPanelTestTags.ABOUT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun eventFoundNamesTheEventAndCountsTheDevicesHeardSoFar() {
        show(eventFound, peers = peers(2))

        assertEquals(
            listOf(
                "SENSING",
                "Community meetup",
                "Since 9:32 AM",
                "HEARD IN THE LAST 5 MINUTES",
                "2", "DEVICES HEARD",
                "2:05", "ELAPSED",
                "Keep the app open nearby to help devices observe each other and keep signed records.",
            ),
            allTexts(),
        )
        node(ScanPanelTestTags.ABOUT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun recordingSaysThatTheRecordExistsOnlyOnceItIsStored() {
        show(recording)
        val before = listOf(
            "SENSING",
            "Community meetup",
            "Since 9:32 AM",
            "HEARD IN THE LAST 5 MINUTES",
            "3", "DEVICES HEARD",
            "2:05", "ELAPSED",
            "Keep the app open nearby to help devices observe each other and keep signed records.",
        )
        assertEquals(before, allTexts())

        live = live.copy(record = stored)
        composeTestRule.waitForIdle()

        assertEquals(
            before.take(4) + "RECORD SAVED" + before.subList(4, 8) +
                "You can stop or keep sensing." + before.last(),
            allTexts(),
        )
        node(ScanPanelTestTags.ABOUT).assertDoesNotExist()
    }

    /** iOS `SensingMetric.devicesHeard`: singular for exactly one. */
    @Test
    fun onlyASingleDeviceIsCountedInTheSingular() {
        show(eventFound)
        for ((count, label) in listOf(0 to "DEVICES HEARD", 1 to "DEVICE HEARD", 2 to "DEVICES HEARD")) {
            phase = ScanPhase.Recording(event, peersVerified = count)
            composeTestRule.waitForIdle()
            assertEquals(listOf("$count", label), textsOf(EventJoinScreenTestTags.PEERS_VERIFIED_ROW))
        }
    }

    @Test
    fun aSingleDeviceIsCountedInTheSingularWhereTheNumbersStack() {
        show(ScanPhase.Recording(event, peersVerified = 1), fontScale = 2f)
        assertEquals(listOf("1", "DEVICE HEARD"), textsOf(EventJoinScreenTestTags.PEERS_VERIFIED_ROW))
    }

    @Test
    fun aStoredRecordIsNotMentionedOutsideRecording() {
        show(eventFound, LiveSession(stored, metrics("2026-10-25T09:30:00Z" to 3)))
        for (other in listOf(eventFound, signalLost, ScanPhase.Sensing)) {
            phase = other
            composeTestRule.waitForIdle()
            assertAbsent("RECORD SAVED")
            assertAbsent("You can stop")
        }
    }

    @Test
    fun signalLostExplainsItselfAndTryAgainGoesOnWithTheSession() {
        var resumed = 0
        show(signalLost, onResumeSensing = { resumed++ })

        assertEquals(
            listOf(
                "SIGNAL LOST",
                "Community meetup",
                "Since 9:32 AM",
                "HEARD IN THE LAST 5 MINUTES",
                "3", "DEVICES HEARD",
                "2:05", "ELAPSED",
                "beid lost the connection to Community meetup. Move closer, then try again.",
                "Try again",
                "Keep the app open nearby to help devices observe each other and keep signed records.",
            ),
            allTexts(),
        )
        node(ScanPanelTestTags.ABOUT).performScrollTo().assertIsDisplayed()
        node(EventJoinScreenTestTags.RESUME_BUTTON).performScrollTo().performClick()
        assertEquals(1, resumed)
    }

    @Test
    fun anEventWithoutANameShowsItsWholeCode() {
        val unnamed = ScanEventSession(eventCode = "ABC123")
        show(ScanPhase.EventFound(unnamed))
        for (shown in listOf(ScanPhase.EventFound(unnamed), ScanPhase.Recording(unnamed, 3), ScanPhase.SignalLost(unnamed, 3))) {
            phase = shown
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("ABC123").assertIsDisplayed()
            assertAbsent("Listening for nearby devices")
        }
        composeTestRule.onNodeWithText("beid lost the connection to ABC123. Move closer, then try again.").assertExists()
    }

    @Test
    fun howSensingWorksOpensAbout() {
        var opened = 0
        show(ScanPhase.Sensing, LiveSession(), onOpenAbout = { opened++ })
        node(ScanPanelTestTags.ABOUT).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun withoutAnAboutRouteThereIsNoLink() {
        show(ScanPhase.Sensing, LiveSession(), onOpenAbout = null)
        node(ScanPanelTestTags.ABOUT).assertDoesNotExist()
    }

    /** TalkBack hears the change of phase: the state line and the event name announce themselves. */
    @Test
    fun theStateAndTheEventNameAnnounceTheirChanges() {
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        show(recording)
        node(EventJoinScreenTestTags.PHASE_STATUS).assert(polite)
        composeTestRule.onNodeWithText("Community meetup").assert(polite)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun recordingScreenOmitsSimulateSignalLostButtonByDefault() {
        show(recording)
        node(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).assertExists()
        node(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON).assertDoesNotExist()
    }

    @Test
    fun theSimulateSignalLostButtonIsOnRecordingOnly() {
        var simulated = 0
        show(recording, showSimulateSignalLost = true, onSimulateSignalLost = { simulated++ })
        node(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON).performScrollTo().performClick()
        assertEquals(1, simulated)
        for (other in listOf(ScanPhase.Sensing, eventFound, signalLost)) {
            phase = other
            composeTestRule.waitForIdle()
            node(EventJoinScreenTestTags.SIMULATE_SIGNAL_LOST_BUTTON).assertDoesNotExist()
        }
    }

    /** Android shows no wallet in a session, and no phase has the old spinner. */
    @Test
    fun noPhaseShowsAWalletOrASpinner() {
        show(recording)
        for (shown in listOf(ScanPhase.Idle, ScanPhase.Sensing, eventFound, recording, signalLost)) {
            phase = shown
            composeTestRule.waitForIdle()
            node(ScanPanelTestTags.PANEL).assertExists()
            assertAbsent("wallet")
            composeTestRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
                .assertCountEquals(0)
        }
    }

    // endregion

    // region Layout

    @Test
    fun everyPhaseHasTheCompactRadarInsideThePanelWithItsCaptionBelow() {
        show(recording, peers = peers(2))
        for (shown in listOf(ScanPhase.Sensing, eventFound, recording, signalLost)) {
            phase = shown
            composeTestRule.waitForIdle()
            node(SensingRadar.TEST_TAG).assertWidthIsEqualTo(240.dp)
            val panel = bounds(ScanPanelTestTags.PANEL)
            val radar = bounds(SensingRadar.TEST_TAG)
            val caption = composeTestRule.onNodeWithText("HEARD IN THE LAST 5 MINUTES").fetchSemanticsNode().boundsInRoot
            assertTrue(panel.contains(radar.topLeft) && radar.right <= panel.right, "$shown: radar $radar in $panel")
            assertTrue(caption.top >= radar.bottom, "$shown: caption $caption below $radar")
            assertTrue(bounds(SensingWindowBars.TEST_TAG).top >= bounds(ScanPanelTestTags.ELAPSED).bottom, "$shown: bars last")
        }
    }

    /** 200dp less 16dp padding on each side. */
    @Test
    fun aNarrowPanelShrinksTheRadarToItsWidth() {
        show(recording, width = 200.dp)
        node(SensingRadar.TEST_TAG).assertWidthIsEqualTo(168.dp)
    }

    @Test
    fun theTwoNumbersStandSideBySideAndStackAtLargeText() {
        show(recording)
        assertEquals(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).top, bounds(ScanPanelTestTags.ELAPSED).top)
        assertTrue(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).right <= bounds(ScanPanelTestTags.ELAPSED).left)
    }

    @Test
    fun largeTextStacksTheTwoNumbers() {
        show(recording, fontScale = 2f)
        assertTrue(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).bottom <= bounds(ScanPanelTestTags.ELAPSED).top)
    }

    /** 312dp is the column on a phone 360dp wide, 272dp on one 320dp wide. */
    @Test
    fun aLongElapsedTimeStaysOnOneLineBesideTheOtherNumber() {
        now = Instant.parse("2026-10-25T10:44:15Z")
        show(recording, width = 312.dp)
        assertElapsedOnOneLine("1:12:05")
        assertTrue(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).right <= bounds(ScanPanelTestTags.ELAPSED).left)
    }

    @Test
    fun aVeryLongElapsedTimeTakesRoomFromTheOtherNumber() {
        now = Instant.parse("2026-10-25T22:02:15Z")
        show(ScanPhase.Recording(event, peersVerified = 14), width = 272.dp)
        assertElapsedOnOneLine("12:30:05")
        assertEquals(1, layoutOf("14").lineCount)
        assertTrue(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).right <= bounds(ScanPanelTestTags.ELAPSED).left)
    }

    @Test
    fun numbersThatDoNotFitSideBySideStack() {
        now = Instant.parse("2026-10-25T22:02:15Z")
        show(ScanPhase.Recording(event, peersVerified = 1_284), width = 272.dp, fontScale = 1.5f)
        assertElapsedOnOneLine("12:30:05")
        assertEquals(1, layoutOf("1284").lineCount)
        assertTrue(bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).bottom <= bounds(ScanPanelTestTags.ELAPSED).top)
    }

    @Test
    fun theRadarCaptionStaysCenteredWhenItWraps() {
        show(recording, fontScale = 2f)
        val caption = layoutOf("HEARD IN THE LAST 5 MINUTES")
        assertEquals(2, caption.lineCount)
        for (line in 0..1) {
            val right = caption.size.width - caption.getLineRight(line)
            assertEquals(caption.getLineLeft(line), right, 2f, "line $line")
        }
    }

    private fun assertElapsedOnOneLine(text: String) {
        assertEquals(1, layoutOf(text).lineCount)
        val panel = bounds(ScanPanelTestTags.PANEL)
        assertTrue(bounds(ScanPanelTestTags.ELAPSED).right <= panel.right - 16, "$text in $panel")
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    /** A code can be 64 characters long. It is shown whole, on as many lines as it needs. */
    @Test
    fun aLongCodeWrapsInsideThePanelAtLargeText() {
        val code = "5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195"
        show(ScanPhase.Recording(ScanEventSession(eventCode = code), 3), fontScale = 2f)

        val heading = composeTestRule.onNodeWithText(code).performScrollTo().fetchSemanticsNode()
        val panel = bounds(ScanPanelTestTags.PANEL)
        assertTrue(heading.boundsInRoot.right <= panel.right - 16, "${heading.boundsInRoot} in $panel")
        val layout = layoutOf(code)
        assertTrue(layout.lineCount >= 3, "lines: ${layout.lineCount}")
        assertEquals(false, layout.hasVisualOverflow)
        assertEquals(64, layout.getLineEnd(layout.lineCount - 1))
    }

    // endregion

    // region Time and evaluation

    /** Now's card reads the same first detection, so both screens agree. */
    @Test
    fun sinceAndElapsedReadTheLiveRecordNotTheMetrics() {
        show(recording, LiveSession(heardOnce, metrics("2026-10-25T08:00:00Z" to 3)))
        composeTestRule.onNodeWithText("9:32", substring = true).assertExists()
        assertAbsent("8:00")
        assertEquals(listOf("2:05", "ELAPSED"), textsOf(ScanPanelTestTags.ELAPSED))
    }

    @Test
    fun elapsedShowsHoursFromOneHour() {
        now = Instant.parse("2026-10-25T10:32:09Z")
        composeTestRule.mainClock.autoAdvance = false
        show(recording)
        assertEquals("59:59", textsOf(ScanPanelTestTags.ELAPSED).first())
        tick("2026-10-25T10:32:10Z")
        assertEquals("1:00:00", textsOf(ScanPanelTestTags.ELAPSED).first())
        tick("2026-10-25T21:37:15Z")
        assertEquals("12:05:05", textsOf(ScanPanelTestTags.ELAPSED).first())
    }

    /** The first detection can be stamped after the last tick. */
    @Test
    fun elapsedIsNeverNegative() {
        now = firstSighting.minusSeconds(1)
        show(recording)
        assertEquals("0:00", textsOf(ScanPanelTestTags.ELAPSED).first())
    }

    @Test
    fun theBarsMoveAtANewWindowWithoutADetectionAndWithoutAnotherEvaluation() {
        now = Instant.parse("2026-10-25T09:34:59Z")
        composeTestRule.mainClock.autoAdvance = false
        show(recording)
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 3. " +
                "The last number is the current interval. The chart starts at 9:05 AM.",
            spokenBars(),
        )

        tick("2026-10-25T09:35:00Z")
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 3, 0. " +
                "The last number is the current interval. The chart starts at 9:10 AM.",
            spokenBars(),
        )
        assertEquals("2:50", textsOf(ScanPanelTestTags.ELAPSED).first())
        repeat(5) { tick("2026-10-25T09:35:0${it + 1}Z") }
        assertEquals(1, evaluations)
    }

    @Test
    fun aSessionWithoutADetectionIsNeverEvaluated() {
        composeTestRule.mainClock.autoAdvance = false
        show(ScanPhase.Sensing, LiveSession(LiveRecordStatus(), metrics()))
        repeat(3) { tick("2026-10-25T09:34:1${it + 5}Z") }
        live = LiveSession(LiveRecordStatus(), metrics())
        repeat(3) { tick("2026-10-25T09:34:2${it}Z") }
        assertEquals(0, evaluations)
        assertEquals(null, spokenBars())
    }

    @Test
    fun aBurstOfDetectionsIsEvaluatedAtMostOncePerSecondAndEndsWithTheLatest() {
        composeTestRule.mainClock.autoAdvance = false
        show(recording, LiveSession(heardOnce, metrics("2026-10-25T09:30:00Z" to 1)))
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(1, evaluations)

        for (count in 2..6) {
            composeTestRule.runOnIdle { live = live.copy(evaluateMetrics = metrics("2026-10-25T09:30:00Z" to count)) }
            composeTestRule.waitForIdle()
            composeTestRule.mainClock.advanceTimeBy(100)
        }
        assertEquals(1, evaluations)

        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(2, evaluations)
        assertTrue(spokenBars()!!.contains("oldest first: 6."), spokenBars())

        composeTestRule.mainClock.advanceTimeBy(5_000)
        assertEquals(2, evaluations)
    }

    @Test
    fun nothingIsEvaluatedOnceThePanelIsGone() {
        composeTestRule.mainClock.autoAdvance = false
        var shown by mutableStateOf(true)
        live = LiveSession(heardOnce, metrics("2026-10-25T09:30:00Z" to 1))
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSessionMetricsDispatcher provides Dispatchers.Unconfined) {
                BeidAppTheme {
                    if (shown) ScanFlowScreen(recording, live, onSimulateSignalLost = {}, onResumeSensing = {})
                }
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(1, evaluations)
        shown = false
        composeTestRule.mainClock.advanceTimeBy(100)
        live = live.copy(evaluateMetrics = metrics("2026-10-25T09:30:00Z" to 2))
        composeTestRule.mainClock.advanceTimeBy(5_000)
        assertEquals(1, evaluations)
    }

    @Test
    fun theEvaluationRunsOffTheMainThread() {
        val inner = metrics("2026-10-25T09:30:00Z" to 3)
        var thread: Thread? = null
        show(
            recording,
            LiveSession(heardOnce) { thread = Thread.currentThread(); inner() },
            dispatcher = Dispatchers.Default,
        )
        composeTestRule.waitUntil(5_000) { spokenBars() != null }
        assertNotEquals(Looper.getMainLooper().thread, thread)
    }

    // endregion

    // region Before the session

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
            EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF),
            EventJoinUiState.Sensing(ScanPhase.Sensing),
        )) {
            state = other
            composeTestRule.onAllNodes(anyText).assertCountEquals(0)
            composeTestRule.onAllNodes(progress).assertCountEquals(0)
        }
    }

    // endregion
}
