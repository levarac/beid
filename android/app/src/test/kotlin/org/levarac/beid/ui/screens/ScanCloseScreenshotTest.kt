package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import java.io.File
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.navigation.confirmStop
import org.levarac.beid.navigation.tapStop
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SealedSession
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.sigil.SigilInput
import org.levarac.beid.shared.sigil.addSigilPresence
import org.levarac.beid.shared.sigil.createSigilInput
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The platform's `config_prefDialogWidth` on a phone in portrait. */
private const val DIALOG_PREFERRED_WIDTH_DP = 320

/** Opt-in review renders of the end of a session, with the same contract as [RecordsHomeScreenshotTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanCloseScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var view: ComposeView
    private val zone = TimeZone.getDefault()

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    @Before fun useUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private val recordId = UUID(0, 1)
    private val first = Instant.parse("2026-12-23T09:41:10Z")

    /** Six five-minute windows, the first one at [start]. */
    private fun metrics(start: Instant): ScanSessionMetrics {
        val input = createAggregationObservationInput()
        listOf(2, 5, 9, 12, 7, 3).forEachIndexed { offset, count ->
            repeat(count) { addAggregationObservation(input, start.epochSecond / 300 + offset, "peer-$it", null, false) }
        }
        return ScanSessionMetrics(aggregate = aggregateObservationsForSession(input, windowsPerBand = 1))
    }

    private fun sigil() = createSigilInput(6).also { input ->
        listOf(2, 5, 9, 12, 7, 3).forEachIndexed { window, count ->
            repeat(count) { addSigilPresence(input, "peer-$it", window, 1 + it % 3) }
        }
    }

    private val sealed = ScanStopResult.Sealed(
        recordId,
        "Community meetup",
        SealedSession("ABC123", 12, first, Instant.parse("2026-12-23T10:08:44Z")) { metrics(first) },
    )

    /** The real page. The font scale is that of the device, because a dialog window reads it from there. */
    private fun show(fontScale: Float, hasRecord: Boolean, result: ScanStopResult = sealed, sigil: SigilInput? = null) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val event = ScanEventSession("ABC123", "Community meetup")
        val fake = FakeEventJoinSession(EventJoinUiState.Sensing(ScanPhase.Recording(event, 12)))
        val liveStart = Instant.now().minusSeconds(25 * 60)
        fake.emitScanSessionMetrics { metrics(liveStart) }
        fake.emitLiveRecordStatus(LiveRecordStatus(liveStart, recordIsStored = hasRecord))
        val session = object : EventJoinSession by fake {
            override val currentProofId = recordId.takeIf { hasRecord }
            override fun sigilInput(proofId: UUID) = sigil
            override fun leaveEvent() = fake.stopWith(result)
        }
        val model = EventJoinViewModel(session)
        compose.runOnUiThread {
            view = ComposeView(compose.activity)
            compose.activity.setContentView(view)
            view.setContent {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    BeidAppTheme { SensingDetailsRoute(model, session, onClose = {}, onOpenEventCodeEntry = {}, onOpenBluetoothSettings = {}) }
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("oldest first: 2, 5, 9, 12, 7, 3", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.tapStop()
    }

    private fun capture(name: String, fontScale: Float, dialog: Boolean = false) {
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                if (dialog) {
                    val window = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
                    // Android first offers a dialog its preferred width; Robolectric gives it the whole screen.
                    val preferred = (DIALOG_PREFERRED_WIDTH_DP * view.resources.displayMetrics.density).toInt()
                    window.measure(
                        MeasureSpec.makeMeasureSpec(minOf(preferred, view.width), MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(view.height, MeasureSpec.AT_MOST),
                    )
                    window.layout(0, 0, window.measuredWidth, window.measuredHeight)
                    canvas.drawColor(0x99000000.toInt())
                    canvas.translate((view.width - window.width) / 2f, (view.height - window.height) / 2f)
                    window.draw(canvas)
                }
            }
        }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "$name-${(fontScale * 100).toInt()}pct.png")
        check(!file.exists()) { "Refusing to overwrite ${file.path}" }
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun question(fontScale: Float, hasRecord: Boolean) {
        show(fontScale, hasRecord)
        capture(if (hasRecord) "question-with-record" else "question-without-record", fontScale, dialog = true)
    }

    private fun saved(fontScale: Float, sigil: SigilInput?) {
        show(fontScale, hasRecord = true, sigil = sigil)
        compose.confirmStop()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("The chart ends at", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        val name = if (sigil != null) "record-saved-sigil" else "record-saved-ring"
        capture(name, fontScale)
        compose.onNodeWithTag(StopSensingTestTags.SAVED_EXPLAINER).performScrollTo()
        capture("$name-end", fontScale)
    }

    private fun notSaved(fontScale: Float) {
        show(fontScale, hasRecord = true, result = ScanStopResult.NoRecordSaved("Community meetup"))
        compose.confirmStop()
        capture("record-not-saved", fontScale)
    }

    @Test fun questionWithARecord() = question(1f, hasRecord = true)
    @Test fun questionWithARecordAtTwiceTheTextSize() = question(2f, hasRecord = true)
    @Test fun questionWithoutARecord() = question(1f, hasRecord = false)
    @Test fun questionWithoutARecordAtTwiceTheTextSize() = question(2f, hasRecord = false)
    @Test fun savedWithASigil() = saved(1f, sigil())
    @Test fun savedWithASigilAtTwiceTheTextSize() = saved(2f, sigil())
    @Test fun savedWithTheRing() = saved(1f, null)
    @Test fun savedWithTheRingAtTwiceTheTextSize() = saved(2f, null)
    @Test fun notSaved() = notSaved(1f)
    @Test fun notSavedAtTwiceTheTextSize() = notSaved(2f)
}
