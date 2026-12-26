package org.levarac.beid.venue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.awaitCancellation
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Opt-in PNG output at the normal and the largest font size; always draws the real Compose screen without devices or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VenueScreenScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun close() { scope.cancel() }

    @get:Rule val folder = TemporaryFolder()

    @Test fun loading() = capture("loading", Setup(loading = true))
    @Test fun empty() = capture("empty")
    @Test fun saved() = capture("saved-unchecked", Setup(saved = true))
    @Test fun savedFieldOpen() = capture("saved-field-open", Setup(saved = true, tap = "venue-show-link"))
    @Test fun savedUnreadable() = capture("saved-unreadable", Setup(damaged = true))
    @Test fun getting() = capture("getting") { importer.fetch = { awaitCancellation() }; it.useLink(VENUE_LINK) }
    @Test fun checking() = capture("checking") { importer.importing = { awaitCancellation() }; it.useLink(VENUE_LINK) }
    @Test fun evaluating() = capture("evaluating") { importer.decide = { awaitCancellation() }; it.useLink(VENUE_LINK) }
    @Test fun ready() = capture("ready") { it.useLink(VENUE_LINK) }
    @Test fun notSaved() = capture("not-saved", Setup(readOnly = true)) { it.useLink(VENUE_LINK) }
    @Test fun heldInMemory() = capture("held-in-memory", Setup(readOnly = true)) { it.useLink(VENUE_LINK); it.stop() }
    @Test fun permissionPending() = capture("starting-permission-open") {
        radio.deferPermission = true
        it.useLink(VENUE_LINK)
        it.start()
    }
    @Test fun startingWithANewCheck() = capture("starting-with-a-new-check") {
        it.useLink(VENUE_LINK)
        nowMillis = 1_790_294_700_000
        importer.decide = { awaitCancellation() }
        it.start()
    }
    @Test fun broadcasting() = capture("broadcasting") { it.useLink(VENUE_LINK); it.start() }
    @Test fun refusedLinkWhileBroadcasting() = capture("broadcasting-link-refused", Setup(tap = "venue-show-link")) {
        it.useLink(VENUE_LINK)
        it.start()
        importer.reading = VenueLinkReading.Refused(VenueLinkFailure.MALFORMED_LINK)
        it.useLink("broken")
    }
    @Test fun stopped() = capture("stopped") { it.useLink(VENUE_LINK); it.start(); it.stop() }
    @Test fun interrupted() = capture("interrupted") {
        it.useLink(VENUE_LINK)
        it.start()
        radio.onUpdate!!(VenueRadioUpdate.Stopped)
    }
    @Test fun radioInterrupted() = captureRadioFailure("radio-interrupted", VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
    @Test fun permissionDenied() = capture("radio-permission-denied") {
        radio.deferPermission = true
        it.useLink(VENUE_LINK)
        it.start()
        radio.permission!!(false)
    }
    @Test fun containerRejected() =
        captureRadioFailure("radio-container-rejected", VenueRadioFailure.CONTAINER_REJECTED, accepted = false)
    @Test fun advertiseFailed() =
        captureRadioFailure("radio-advertise-failed", VenueRadioFailure.ADVERTISE_FAILED, accepted = false)

    @Test fun blockedNotStarted() = captureBlocked(VenueServingBlock.NOT_STARTED, 1_790_294_400)
    @Test fun blockedExpired() = captureBlocked(VenueServingBlock.EXPIRED)
    @Test fun blockedNoEnvelope() = captureBlocked(VenueServingBlock.NO_CURRENT_ENVELOPE)
    @Test fun blockedEnvelopeRejected() = captureBlocked(VenueServingBlock.ENVELOPE_REJECTED)
    @Test fun blockedStale() = captureBlocked(VenueServingBlock.STALE_DEFINITION)
    @Test fun blockedRegistry() = captureBlocked(VenueServingBlock.REGISTRY_UNAVAILABLE)
    @Test fun blockedClock() = captureBlocked(VenueServingBlock.CLOCK_UNAVAILABLE)

    @Test fun rejectedMismatch() = captureRejected(VenueImportFailure.HANDOFF_MISMATCH)
    @Test fun rejectedRegistry() = captureRejected(VenueImportFailure.REGISTRY_UNAVAILABLE)
    @Test fun rejectedDefinition() = captureRejected(VenueImportFailure.DEFINITION_REJECTED)
    @Test fun rejectedGated() = captureRejected(VenueImportFailure.GATED_EVENT_UNSUPPORTED)
    @Test fun rejectedMalformed() = captureRejected(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS)
    @Test fun rejectedNetwork() = captureRejected(VenueImportFailure.UNSUPPORTED_DEPLOYMENT)
    @Test fun rejectedSource() = captureRejected(VenueImportFailure.REGISTRY_SOURCE_MISMATCH)
    @Test fun rejectedUnregistered() = captureRejected(VenueImportFailure.ANCHORED_RECORD_MISSING)
    @Test fun downloadFailed() = capture("download-failed") { importer.fetch = { null }; it.useLink(VENUE_LINK) }

    @Test fun linkUnreadable() = captureRefused(VenueLinkFailure.MALFORMED_LINK)
    @Test fun linkWithoutAddress() = captureRefused(VenueLinkFailure.MISSING_BUNDLE_URL)
    @Test fun linkAddressUnsupported() = captureRefused(VenueLinkFailure.UNSUPPORTED_BUNDLE_URL)
    @Test fun scanUnavailable() = capture("scan-unavailable", Setup(tap = "venue-scan"))

    private val importer = FakeVenueImporter()
    private var nowMillis = 1_790_294_500_000
    private val radio = VenueTestRadio()

    private class Setup(
        val loading: Boolean = false,
        val saved: Boolean = false,
        val damaged: Boolean = false,
        val readOnly: Boolean = false,
        /** Tapped once the state is reached. */
        val tap: String? = null,
    )

    private fun captureRefused(failure: VenueLinkFailure) = capture("link-${failure.fileName}") {
        importer.reading = VenueLinkReading.Refused(failure)
        it.useLink("refused")
    }

    private fun captureRejected(failure: VenueImportFailure) = capture("rejected-${failure.fileName}") {
        importer.importing = { VenueImportResult.Rejected(failure) }
        it.useLink(VENUE_LINK)
    }

    private fun captureBlocked(reason: VenueServingBlock, recheckAt: Long? = null) = capture("blocked-${reason.fileName}") {
        importer.decide = { VenueServingDecision.Blocked(reason, recheckAt) }
        it.useLink(VENUE_LINK)
    }

    private fun captureRadioFailure(name: String, failure: VenueRadioFailure, accepted: Boolean = true) = capture(name) {
        radio.startResult = accepted
        it.useLink(VENUE_LINK)
        it.start()
        radio.onUpdate!!(VenueRadioUpdate.Failed(failure))
    }

    private val Enum<*>.fileName get() = name.lowercase().replace('_', '-')

    private fun capture(name: String, setup: Setup = Setup(), act: (VenueController) -> Unit = {}) {
        val file = File(folder.root, "venue-public-artifact.json")
        if (setup.saved) VenuePublicArtifactStore(file).store(savedVenueRecord())
        if (setup.damaged) file.writeText("not json")
        if (setup.readOnly) kotlin.test.assertTrue(folder.root.setWritable(false))
        val fileWork = if (setup.loading) HeldFileWork() else Dispatchers.Unconfined
        val controller = venueTestController(importer, radio, scope, file, fileWork) { nowMillis }
        var fontScale by mutableFloatStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme { VenueScreen(controller) }
            }
        }
        compose.runOnIdle { act(controller) }
        setup.tap?.let { compose.onNodeWithTag(it).performClick() }
        folder.root.setWritable(true)
        draw(name)
        compose.runOnIdle { fontScale = 2f }
        draw("$name-large")
        compose.onNodeWithTag("venue-battery").performScrollTo()
        draw("$name-large-end")
    }

    private fun draw(name: String) = compose.runOnIdle {
        val view = requireNotNull(findComposeView(compose.activity.window.decorView))
        kotlin.test.assertTrue(view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        kotlin.test.assertTrue(bitmap.getPixel(0, 0) != 0, "The screen must be painted")
        System.getProperty("beid.venue.screenshotDir")?.let { directory ->
            val file = File(directory, "venue-$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        bitmap.recycle()
    }

    private fun findComposeView(view: View): ComposeView? {
        if (view is ComposeView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findComposeView(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
