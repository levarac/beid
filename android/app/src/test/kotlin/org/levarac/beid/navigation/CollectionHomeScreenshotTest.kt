package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.NearbyEventCardVerification
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.ui.screens.AccountScreenTestTags
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.levarac.beid.ui.screens.HomeScreenTestTags
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.NowStateTestTags
import org.levarac.beid.ui.screens.RecordsHomeScreenTestTags
import org.levarac.beid.ui.screens.RecordsScreenTestTags
import org.levarac.beid.ui.screens.SensingDetailsTestTags
import org.levarac.beid.ui.screens.WelcomeScreenTestTags
import org.levarac.beid.ui.screens.sealedStop
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.annotation.GraphicsMode

/**
 * Opt-in review artifacts from the production navigation graph and composables:
 * Home's Now / Records shell (iOS #795), Account, Records-from-Account.
 * No device, radio, screenshot library, or alternate Home renderer is involved.
 *
 * Pass -Dbeid.screenshots.dir=<absolute-directory> to the TEST JVM, e.g. through
 * JAVA_TOOL_OPTIONS (Gradle does not forward arbitrary -D flags to test workers).
 * Run :app:testDebugUnitTest --tests '*CollectionHomeScreenshotTest'.
 * Pin -Duser.timezone=UTC for reproducible date labels. The class is skipped
 * before activity/rule setup when the opt-in property is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionHomeScreenshotTest {
    @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var store: ProofRecordStore
    private lateinit var screenshotView: ComposeView
    private val nearby = NearbyEventCard(
        "Community meetup",
        eventIdHex = "ab".repeat(16),
        eventCodeHashHex = "cd".repeat(8),
        verification = NearbyEventCardVerification.READY,
    )
    private val alsoNearby = listOf(
        NearbyEventCard(
            "Design review",
            eventIdHex = "ef".repeat(16),
            eventCodeHashHex = "12".repeat(8),
            verification = NearbyEventCardVerification.READY,
        ),
        NearbyEventCard("Hallway beacon", eventCodeHashHex = "34".repeat(8)),
    )

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    @Before fun prepare() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        val file = File(context.cacheDir, "collection-review-records.json")
        check(!file.exists() || file.delete())
        store = ProofRecordStore(file)
    }

    private fun record(index: Int, code: String, date: String, name: String, peers: Int) = ProofRecord(
        id = UUID.fromString("00000000-0000-0000-0000-%012d".format(index)),
        eventCode = code,
        createdAt = Instant.parse(date),
        peersVerified = peers,
        eventName = name,
    ).also(store::add)

    private fun seedCollection(): List<ProofRecord> = listOf(
        record(1, "morning-meetup", "2026-10-24T09:30:00Z", "Morning meetup", 8),
        record(2, "design-review", "2026-10-23T15:45:00Z", "Design review", 6),
        record(3, " DESIGN-REVIEW ", "2026-10-23T14:30:00Z", "Design review", 4),
        record(4, "design-review", "2026-10-23T13:00:00Z", "Design review", 3),
        record(5, "community-workshop", "2026-10-21T11:00:00Z", "Community workshop", 12),
    )

    private fun launch(
        fontScale: Float = 1f,
        session: FakeEventJoinSession = FakeEventJoinSession(nearbyEventCards = listOf(nearby)),
        bluetoothOff: Boolean = false,
    ) {
        setAppContent(fontScale, session)
        composeTestRule.onNodeWithTag(HomeScreenTestTags.ROOT).assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).assertIsDisplayed()
        if (bluetoothOff) radioOff()
    }

    /** Home is reached with the radio on; the radio then drops, as `BluetoothStateMonitor` hears it. */
    private fun radioOff() {
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(false)
        composeTestRule.activity.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF),
        )
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
    }

    /** Production [AppNavHost]; its start destination follows the onboarding preference. */
    private fun setAppContent(
        fontScale: Float = 1f,
        session: FakeEventJoinSession = FakeEventJoinSession(nearbyEventCards = listOf(nearby)),
    ) {
        composeTestRule.runOnUiThread {
            screenshotView = ComposeView(composeTestRule.activity)
            composeTestRule.activity.setContentView(screenshotView)
            screenshotView.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    BeidAppTheme {
                        AppNavHost(session, store, clockPreflight = { rememberUnansweredClockPreflight() })
                    }
                }
            }
        }
    }

    /** Robolectric's shadowed uptime and the standby ticker advance together. */
    private fun idleFor(seconds: Long) {
        composeTestRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        composeTestRule.waitForIdle()
    }

    private fun openAccount() {
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).performClick()
        // The Bluetooth row leads the list, so it is on screen at any font scale.
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW).assertIsDisplayed()
    }

    private fun capture(name: String) {
        composeTestRule.waitForIdle()
        // PixelCopy's forceRedraw waits for a frame Robolectric never supplies.
        // Draw the attached production composition after Compose has settled.
        val bitmap = composeTestRule.runOnIdle {
            check(screenshotView.isAttachedToWindow)
            check(screenshotView.width > 0 && screenshotView.height > 0)
            Bitmap.createBitmap(screenshotView.width, screenshotView.height, Bitmap.Config.ARGB_8888).also {
                screenshotView.draw(Canvas(it))
            }
        }
        val firstPixel = bitmap.getPixel(0, 0)
        check((0 until bitmap.height).any { y ->
            (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != firstPixel }
        }) { "Screenshot must not be blank or a single color" }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        println("Screenshot: $name.png ${bitmap.width}x${bitmap.height}")
    }

    @Test fun nowListening() {
        launch(session = FakeEventJoinSession())
        idleFor(12)
        composeTestRule.onNodeWithTag(NowStateTestTags.STATUS).assertIsDisplayed()
        capture("now-listening")
    }

    @Test fun nowJoinAndAlsoNearby() {
        launch(session = FakeEventJoinSession(nearbyEventCards = listOf(nearby) + alsoNearby))
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(nearby.eventCodeHashHex))
            .performScrollTo()
        composeTestRule.onNodeWithText(context.getString(R.string.now_state_also_nearby)).performScrollTo().assertIsDisplayed()
        capture("now-join-also-nearby")
    }

    @Test fun nowCodeEntryOffered() {
        launch(session = FakeEventJoinSession())
        idleFor(31)
        composeTestRule.onNodeWithText(context.getString(R.string.now_state_headline_not_found_yet)).assertIsDisplayed()
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().assertIsDisplayed()
        capture("now-code-entry-offered")
    }

    @Test fun nowCodeEntryAtLargeTextSize() {
        launch(session = FakeEventJoinSession(), fontScale = 2f)
        val entry = composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE)
        entry.performScrollTo().assertIsDisplayed()
        capture("now-code-entry-compact-large")
        idleFor(31)
        entry.performScrollTo().assertIsDisplayed()
        capture("now-code-entry-primary-large")
    }

    @Test fun nowLargeFont() {
        launch(fontScale = 1.5f)
        capture("now-large-font")
    }

    @Test fun nowBluetoothOffIdle() {
        launch(session = FakeEventJoinSession(), bluetoothOff = true)
        composeTestRule.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).assertIsDisplayed()
        capture("now-bluetooth-off-idle")
    }

    @Test fun nowBluetoothOffSensing() {
        val session = FakeEventJoinSession(
            EventJoinUiState.Sensing(ScanPhase.Recording(ScanEventSession("community-meetup"), peersVerified = 4)),
        )
        launch(session = session, bluetoothOff = true)
        composeTestRule.onNodeWithTag(NowScreenTestTags.BLUETOOTH_OFF).assertIsDisplayed()
        capture("now-bluetooth-off-sensing")
    }

    private val event = ScanEventSession("community-meetup", eventName = "Community meetup")
    private val live = ScanPhase.Recording(event, peersVerified = 12)

    /** Two devices heard now, and the first device 12 minutes and 34 seconds ago. */
    private fun liveSession(phase: ScanPhase, isStored: Boolean = true) = FakeEventJoinSession(
        EventJoinUiState.Sensing(phase),
        currentProofId = UUID.fromString("00000000-0000-0000-0000-000000000009"),
    ).apply {
        emitLiveRecordStatus(LiveRecordStatus(firstSightingAt = Instant.now().minusSeconds(754), recordIsStored = isStored))
        emitRadarPeers(
            listOf(SensingRadarPeerSignal("d0000a01", null), SensingRadarPeerSignal("d0000a02", -48.0)),
            heardAtMillis = System.currentTimeMillis(),
        )
        emitScanSessionMetrics(::threeWindows)
    }

    /** What the panel replays: 3, 12 and 2 devices in the last three windows of five minutes. */
    private fun threeWindows(): ScanSessionMetrics {
        val input = createAggregationObservationInput()
        val current = Instant.now().epochSecond / 300
        for ((ago, count) in listOf(2L to 3, 1L to 12, 0L to 2)) {
            repeat(count) { addAggregationObservation(input, current - ago, "peer-$it", null, false) }
        }
        return ScanSessionMetrics(aggregate = aggregateObservationsForSession(input, windowsPerBand = 1))
    }

    private fun stoppedSession(result: ScanStopResult) = FakeEventJoinSession(initialScanStopResult = result)

    private fun openDetails() =
        composeTestRule.onNodeWithText(context.getString(R.string.now_state_open_details)).performScrollTo().performClick()

    @Test fun nowJoining() {
        val session = FakeEventJoinSession(nearbyEventCards = listOf(nearby.copy(verifiedEventName = "Community meetup")))
        session.stateOnNearbyJoin = EventJoinUiState.VerifyingRegistry
        launch(session = session)
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(nearby.eventCodeHashHex))
            .performScrollTo().performClick()
        composeTestRule.onNodeWithTag(SensingDetailsTestTags.BACK).performClick()
        composeTestRule.onNodeWithTag(HomeScreenTestTags.ROOT).assertIsDisplayed()
        capture("now-joining")
    }

    @Test fun nowJoiningByCode() {
        launch(session = FakeEventJoinSession(EventJoinUiState.VerifyingRegistry))
        capture("now-joining-by-code")
    }

    @Test fun nowEventFound() {
        launch(session = liveSession(ScanPhase.EventFound(event)))
        capture("now-event-found")
    }

    @Test fun nowRecording() {
        launch(session = liveSession(live, isStored = false))
        capture("now-recording")
    }

    @Test fun nowRecordCreated() {
        launch(session = liveSession(live))
        capture("now-record-created")
    }

    @Test fun nowRecordCreatedLargeFont() {
        launch(fontScale = 1.5f, session = liveSession(live))
        capture("now-record-created-large-font")
    }

    @Test fun nowSignalLost() {
        launch(session = liveSession(ScanPhase.SignalLost(event, peersVerified = 12)))
        capture("now-signal-lost")
    }

    @Test fun nowStopped() {
        launch(session = stoppedSession(ScanStopResult.Stopped(null, event.eventName)))
        capture("now-stopped")
    }

    @Test fun nowStoppedWithRecord() {
        val id = seedCollection().first().id
        launch(session = stoppedSession(ScanStopResult.Stopped(id, event.eventName)))
        capture("now-stopped-with-record")
    }

    @Test fun nowSaved() {
        val id = seedCollection().first().id
        launch(session = stoppedSession(sealedStop(id, event.eventName)))
        capture("now-saved")
    }

    @Test fun nowRefusedJoin() {
        launch(session = FakeEventJoinSession(EventJoinUiState.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED)))
        capture("now-refused-join")
    }

    /** The four phases of one session on the page. The panel replays it off the main thread, so each picture waits for its bars. */
    private fun captureDetailsPhases(fontScale: Float, suffix: String) {
        val session = FakeEventJoinSession(EventJoinUiState.Sensing(ScanPhase.Sensing))
        launch(fontScale, session)
        openDetails()
        composeTestRule.onNodeWithTag(SensingDetailsTestTags.ROOT).assertIsDisplayed()
        capture("details-waiting$suffix")

        val source = liveSession(live)
        composeTestRule.runOnIdle {
            session.emitLiveRecordStatus(source.liveRecordStatus.value)
            session.emitScanSessionMetrics(::threeWindows)
            session.emitRadarPeers(source.radarPeers.value, heardAtMillis = System.currentTimeMillis())
            session.emit(EventJoinUiState.Sensing(ScanPhase.EventFound(event)))
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodes(hasContentDescription("Devices heard in each five-minute interval", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        capture("details-event-found$suffix")
        composeTestRule.runOnIdle { session.emit(EventJoinUiState.Sensing(live)) }
        capture("details-recording$suffix")
        composeTestRule.runOnIdle { session.emit(EventJoinUiState.Sensing(ScanPhase.SignalLost(event, peersVerified = 12))) }
        capture("details-signal-lost$suffix")
    }

    @Test fun detailsInEveryPhase() = captureDetailsPhases(fontScale = 1f, suffix = "")

    /** Taller than a phone, so that one picture holds the whole page. */
    @Config(qualifiers = "+h1500dp")
    @Test fun detailsInEveryPhaseAtTwiceTheTextSize() = captureDetailsPhases(fontScale = 2f, suffix = "-200pct")

    @Test fun detailsJoiningAtTwiceTheTextSize() {
        launch(fontScale = 2f, session = FakeEventJoinSession(EventJoinUiState.VerifyingRegistry))
        openDetails()
        capture("details-joining-200pct")
    }

    /** An event without a name shows its code; the full one is 64 characters long. */
    @Test fun nowEventWithoutANameAtTwiceTheTextSize() {
        launch(fontScale = 2f, session = liveSession(ScanPhase.EventFound(ScanEventSession("0123456789abcdef".repeat(4)))))
        capture("now-event-found-code-200pct")
    }

    /** The heading is the event's verified name, or "Can't join" without one. */
    private fun captureRefusedNearbyJoin(name: String, verifiedName: String?, fontScale: Float) {
        val session = FakeEventJoinSession(nearbyEventCards = listOf(nearby.copy(verifiedEventName = verifiedName)))
        session.stateOnNearbyJoin = EventJoinUiState.VerifyingRegistry
        launch(fontScale, session)
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin(nearby.eventCodeHashHex))
            .performScrollTo().performClick()
        val refusal = when (name) {
            "permission" -> EventJoinUiState.PermissionDenied
            "bluetooth-off" -> bluetoothOff
            "phone" -> EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.NOT_SUPPORTED)
            else -> EventJoinUiState.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED)
        }
        composeTestRule.runOnIdle { session.emit(refusal) }
        val picture = "cant-join-$name-${(fontScale * 100).toInt()}pct"
        capture(picture)
        if (fontScale > 1f && refusal is EventJoinUiState.JoinFailed) {
            composeTestRule.onNodeWithContentDescription("Enter event code instead").performScrollTo()
            capture("$picture-end")
        }
    }

    private val bluetoothOff = EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF)
    private val longName = "International community workshop and evening reception"

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinALongName() = captureRefusedNearbyJoin("long-name", longName, 1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinALongNameAtTwiceTheTextSize() = captureRefusedNearbyJoin("long-name", longName, 2f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithoutAName() = captureRefusedNearbyJoin("no-name", null, 1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithoutANameAtTwiceTheTextSize() = captureRefusedNearbyJoin("no-name", null, 2f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithoutPermission() = captureRefusedNearbyJoin("permission", null, 1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithoutPermissionAtTwiceTheTextSize() = captureRefusedNearbyJoin("permission", null, 2f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithBluetoothOff() = captureRefusedNearbyJoin("bluetooth-off", "Community meetup", 1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithBluetoothOffAtTwiceTheTextSize() = captureRefusedNearbyJoin("bluetooth-off", "Community meetup", 2f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithAPhoneThatCannotTakePart() = captureRefusedNearbyJoin("phone", "Community meetup", 1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun cantJoinWithAPhoneThatCannotTakePartAtTwiceTheTextSize() = captureRefusedNearbyJoin("phone", "Community meetup", 2f)

    private fun captureCodeEntryWithBluetoothOff(fontScale: Float) {
        val session = FakeEventJoinSession()
        launch(fontScale, session)
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().performClick()
        composeTestRule.onNode(hasSetTextAction()).performTextInput("sample-event")
        composeTestRule.runOnIdle { session.emit(bluetoothOff) }
        val picture = "code-entry-bluetooth-off-${(fontScale * 100).toInt()}pct"
        capture(picture)
        if (fontScale > 1f) {
            composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).performScrollTo()
            capture("$picture-end")
        }
    }

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun codeEntryWithBluetoothOff() = captureCodeEntryWithBluetoothOff(1f)

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun codeEntryWithBluetoothOffAtTwiceTheTextSize() = captureCodeEntryWithBluetoothOff(2f)

    @Test fun detailsJoiningThenRefused() {
        val session = FakeEventJoinSession(EventJoinUiState.VerifyingRegistry)
        launch(session = session)
        openDetails()
        composeTestRule.onNodeWithTag(SensingDetailsTestTags.ROOT).assertIsDisplayed()
        capture("details-joining")
        composeTestRule.runOnIdle { session.emit(EventJoinUiState.JoinFailed(EventJoinFailureReason.NETWORK_REQUIRED)) }
        capture("details-refused")
        composeTestRule.runOnIdle { session.emit(EventJoinUiState.PermissionDenied) }
        capture("details-permission-denied")
    }

    @Test fun recordsTab() {
        seedCollection()
        launch()
        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.ROOT).assertIsDisplayed()
        composeTestRule.onAllNodesWithTag(RecordsHomeScreenTestTags.ATTENDANCE_TILE, useUnmergedTree = true)
            .assertCountEquals(3)
        capture("records-tab")
    }

    @Test fun recordsTabEmpty() {
        launch()
        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()
        capture("records-tab-empty")
    }

    /** Replaces the render once reached through the old Home group card. */
    @Test fun eventRecordsList() {
        val records = seedCollection()
        launch()
        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.BY_EVENT_CONTROL).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.byEventRow(records[1].id)).performScrollTo().performClick()
        records.subList(1, 4).forEach {
            composeTestRule.onNodeWithTag(RecordsScreenTestTags.recordRow(it.id)).assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag(RecordsScreenTestTags.recordRow(records[0].id)).assertDoesNotExist()
        capture("event-records-list")
    }

    @Test fun accountFromToolbar() {
        seedCollection()
        launch()
        openAccount()
        capture("account-from-toolbar")
    }

    @Test fun welcome() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        setAppContent()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag("collection_home").assertDoesNotExist()
        capture("welcome")
    }

    @Test fun account() {
        seedCollection()
        launch()
        openAccount()
        capture("account") // Top of the scrollable Account column.
    }

    @Test fun accountLargeFont() {
        seedCollection()
        launch(fontScale = 1.5f)
        openAccount()
        capture("account-large-font")
    }

    // With Records, Enter event code and the wallet reference gone, the
    // Account column fits one 411x891dp frame even at 1.5x, so this render
    // matches account-large-font; it stays to catch a regrowth. The version
    // footer is pinned below the list (iOS safeAreaInset), not its last row,
    // so scroll the list to its end — Venue broadcast, alone and last since the owner decision of
    // 2026-12-23 (iOS d1ef71a9) — and check the support row and its
    // description sit above it and the footer is still on screen beneath it.
    @Test fun accountLargeFontScrolledToEnd() {
        seedCollection()
        launch(fontScale = 1.5f)
        openAccount()
        val venue = composeTestRule.onNodeWithTag(AccountScreenTestTags.VENUE_BROADCAST_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
        val description = composeTestRule.onNodeWithText(context.getString(R.string.account_support_description))
        val footer = composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT).assertIsDisplayed()
        check(description.getUnclippedBoundsInRoot().bottom <= venue.getUnclippedBoundsInRoot().top) {
            "the support description sits above Venue broadcast"
        }
        check(venue.getUnclippedBoundsInRoot().bottom <= footer.getUnclippedBoundsInRoot().top) {
            "the footer sits below the list's last row"
        }
        capture("account-large-font-scrolled-to-end")
    }
}
