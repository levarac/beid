package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.navigation.LocalOpenAboutSensing
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Opt-in review PNGs of the live panel on Sensing details, in every phase and at
 * font scales 1.0 and 2.0. The window is taller than a phone, so one picture
 * holds the whole panel and what is below it.
 *
 * Pass -Dbeid.screenshots.dir=<absolute-directory> to the TEST JVM through
 * JAVA_TOOL_OPTIONS. Skipped when the property is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanFlowScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    private val event = ScanEventSession("community-meetup", eventName = "Community meetup")
    private val longCode = ScanEventSession("5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195")
    private val now = Instant.parse("2026-10-25T10:34:15Z")
    private val peers = listOf(null, -48.0, -62.0, -77.0, -91.0)
        .mapIndexed { index, dbm -> SensingRadarPeerSignal("d0000a0$index", dbm) }

    /** Six windows with a gap, from 10:07 on. */
    private val metrics: () -> ScanSessionMetrics = {
        val input = createAggregationObservationInput()
        val current = now.epochSecond / 300
        for ((ago, count) in listOf(5L to 1, 4L to 4, 2L to 14, 1L to 6, 0L to 5)) {
            repeat(count) { addAggregationObservation(input, current - ago, "peer-$it", null, false) }
        }
        ScanSessionMetrics(aggregate = aggregateObservationsForSession(input, windowsPerBand = 1))
    }

    private fun live(since: String, stored: Boolean) =
        LiveSession(LiveRecordStatus(Instant.parse(since), recordIsStored = stored), metrics)

    private fun capture(name: String, phase: ScanPhase, live: LiveSession, fontScale: Float, heard: List<SensingRadarPeerSignal> = peers) {
        lateinit var view: ComposeView
        compose.runOnUiThread {
            view = ComposeView(compose.activity)
            compose.activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(
                    LocalSessionRadarClock provides { now.toEpochMilli() },
                    LocalSessionMetricsDispatcher provides Dispatchers.Unconfined,
                    LocalOpenAboutSensing provides {},
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    BeidAppTheme {
                        Box(Modifier.fillMaxSize().background(BeidTheme.colors.surfaceCanvas)) {
                            SensingDetailsContent(
                                state = EventJoinScreenState(
                                    sessionState = EventJoinUiState.Sensing(phase),
                                    liveSession = live,
                                ),
                                onOpenSettings = {},
                                onSimulateSignalLost = {}, onResumeSensing = {},
                                radarPeers = if (phase == ScanPhase.Sensing) emptyList() else heard,
                                radarPeerLastHeardAtMillis = { now.toEpochMilli() },
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag(ScanPanelTestTags.PANEL).assertIsDisplayed()
        val bitmap = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun waiting(scale: Float) = capture("panel-waiting-$scale", ScanPhase.Sensing, LiveSession(), scale)

    private fun eventFound(scale: Float) =
        capture("panel-event-found-$scale", ScanPhase.EventFound(event), live("2026-10-25T10:07:30Z", false), scale)

    private fun recording(scale: Float) =
        capture("panel-recording-$scale", ScanPhase.Recording(event, 14), live("2026-10-25T10:07:30Z", true), scale)

    private fun signalLost(scale: Float) =
        capture("panel-signal-lost-$scale", ScanPhase.SignalLost(event, 14), live("2026-10-25T09:22:10Z", true), scale)

    @Test fun waitingPhase() = waiting(1f)

    @Test fun eventFoundPhase() = eventFound(1f)

    @Test fun recordingPhase() = recording(1f)

    @Test fun signalLostPhase() = signalLost(1f)

    @Config(qualifiers = "+h1300dp")
    @Test fun waitingPhaseAtLargeText() = waiting(2f)

    @Config(qualifiers = "+h1300dp")
    @Test fun eventFoundPhaseAtLargeText() = eventFound(2f)

    @Config(qualifiers = "+h1300dp")
    @Test fun recordingPhaseAtLargeText() = recording(2f)

    @Config(qualifiers = "+h1300dp")
    @Test fun signalLostPhaseAtLargeText() = signalLost(2f)

    @Config(qualifiers = "+h1500dp")
    @Test fun aLongCodeAtLargeText() =
        capture("panel-long-code-2.0", ScanPhase.Recording(longCode, 14), live("2026-10-25T09:22:10Z", false), 2f)

    private fun oneDevice(scale: Float) =
        capture(
            "panel-one-device-$scale",
            ScanPhase.Recording(event, 1),
            live("2026-10-25T10:07:30Z", true).copy(evaluateMetrics = oneDeviceMetrics),
            scale,
            heard = peers.takeLast(1),
        )

    private val oneDeviceMetrics: () -> ScanSessionMetrics = {
        val input = createAggregationObservationInput()
        for (ago in 5L downTo 0L) addAggregationObservation(input, now.epochSecond / 300 - ago, "peer-0", null, false)
        ScanSessionMetrics(aggregate = aggregateObservationsForSession(input, windowsPerBand = 1))
    }

    @Config(qualifiers = "+w360dp-h800dp")
    @Test fun aStoredRecordAndOneDevice() = oneDevice(1f)

    @Config(qualifiers = "+w360dp-h1300dp")
    @Test fun aStoredRecordAndOneDeviceAtLargeText() = oneDevice(2f)

    /** The narrowest phone, with twelve hours on the clock. */
    @Config(qualifiers = "+w320dp-h900dp")
    @Test fun aNarrowPhoneAfterTwelveHours() =
        capture("panel-narrow-12h-1.0", ScanPhase.Recording(event, 128), live("2026-10-24T22:04:10Z", true), 1f)
}
