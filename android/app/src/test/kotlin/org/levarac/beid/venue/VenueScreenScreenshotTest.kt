package org.levarac.beid.venue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.venue.VenueImportOutcome.NotReady
import org.levarac.beid.venue.VenueImportOutcome.VerificationFailed
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Draws every state at the normal and at the largest font size, without devices or network. Writes a PNG
 * of each only if beid.venue.screenshotDir is set. [capture] also checks what stands below the content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VenueScreenScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val venue by lazy { VenueScreenHarness(compose) }
    private val radio get() = venue.radio
    private val importer get() = venue.importer
    @After fun close() = venue.close()

    private val start = "venue-start"
    private val check = "venue-check-saved"
    private val progress = "venue-progress"
    private val stop = "venue-stop"
    private val useNew = "venue-use-new-pack"

    @Test fun readingTheFile() {
        venue.show(fileWork = VenueSavedPackTest.HeldFileWork())
        capture("reading-saved-pack")
    }
    @Test fun empty() { venue.show(); capture("empty") }
    @Test fun saved() { venue.show(saved = true); capture("saved-unchecked", check) }
    @Test fun savedFieldOpen() { venue.show(saved = true).click("venue-show-link"); capture("saved-field-open", check) }
    @Test fun savedUnreadable() { venue.damageTheFile(); venue.show(); capture("saved-unreadable") }
    @Test fun qrUnavailable() { venue.show().click("venue-scan"); capture("scan-unavailable") }

    @Test fun getting() { importer.hold = VenueImportStage.GETTING; venue.show().load(); capture("getting", progress) }
    @Test fun checking() { importer.hold = VenueImportStage.CHECKING; venue.show().load(); capture("checking", progress) }
    @Test fun ready() { venue.show().load(); capture("ready", start) }
    @Test fun notSaved() {
        assertTrue(venue.folder.setWritable(false))
        venue.show().load()
        capture("not-saved", start)
    }
    @Test fun loadedLinkRefused() {
        venue.show().load().load(NEXT_LINK, NotReady("expired"))
        capture("ready-new-link-refused", start)
    }

    @Test fun starting() {
        venue.show().load()
        importer.hold = VenueImportStage.CHECKING
        venue.on { start() }
        capture("starting", progress, stop)
    }
    @Test fun permissionPending() {
        radio.deferPermission = true
        venue.show().broadcast()
        capture("starting-permission-open", progress, stop)
    }
    @Test fun startRefused() {
        venue.show().load()
        importer.answer = VenueScreenHarness.unreachable
        venue.on { start() }
        capture("start-refused", check)
    }
    @Test fun broadcasting() { venue.show().broadcast(); capture("broadcasting", stop) }
    @Test fun broadcastingGettingALink() {
        venue.show().broadcast()
        importer.hold = VenueImportStage.GETTING
        venue.on { useLink(NEXT_LINK) }
        capture("broadcasting-getting-a-link", stop)
    }
    @Test fun broadcastingLinkRefused() {
        venue.show().broadcast().load(NEXT_LINK, NotReady("expired"))
        capture("broadcasting-new-link-refused", stop)
    }
    @Test fun broadcastingLinkUnreadable() {
        venue.show().broadcast().load(NEXT_LINK, VenueImportOutcome.LinkUnreadable)
        capture("broadcasting-new-link-unreadable", stop)
    }
    @Test fun pending() { venue.show().broadcastWithPending(); capture("broadcasting-pending-pack", useNew, stop) }
    @Test fun stopped() { venue.show().broadcast().on { stop() }; capture("stopped", start) }
    @Test fun stoppedPending() { venue.show().broadcastWithPending().on { stop() }; capture("stopped-pending-pack", start) }

    @Test fun interruptedChecking() {
        venue.show().broadcast()
        importer.hold = VenueImportStage.CHECKING
        venue.interrupt()
        capture("interrupted-first-check", progress, stop)
    }
    @Test fun interrupted() = captureInterrupted("record-unreachable", VenueScreenHarness.unreachable)
    @Test fun interruptedOther() =
        captureInterrupted("other-reason", VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING))
    @Test fun interruptedSourceMismatch() =
        captureInterrupted("other-record", VerificationFailed(VenueImportFailure.REGISTRY_SOURCE_MISMATCH))
    @Test fun interruptedUnreadablePack() =
        captureInterrupted("unreadable-pack", VerificationFailed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS))
    @Test fun interruptedEarly() = captureInterrupted("not-started", NotReady("notStarted", 1_790_295_000))
    @Test fun interruptedPending() {
        venue.show().broadcastWithPending().interrupt()
        capture("interrupted-pending-pack", useNew, stop)
    }

    @Test fun endedPending() {
        venue.show().broadcastWithPending().interrupt(NotReady("expired"))
        capture("broadcast-ended-pending-pack", useNew)
    }
    @Test fun endedExpired() = captureEnded("expired", NotReady("expired"))
    @Test fun endedNoAnnouncement() = captureEnded("no-announcement", NotReady("noCurrentEnvelope"))
    @Test fun endedRejected() = captureEnded("announcement-rejected", NotReady("envelopeRejected"))
    @Test fun endedUpdated() = captureEnded("event-updated", NotReady("staleDefinition"))
    @Test fun endedDefinitionRejected() =
        captureEnded("definition-rejected", VerificationFailed(VenueImportFailure.DEFINITION_REJECTED))
    @Test fun endedGated() = captureEnded("gated", VerificationFailed(VenueImportFailure.GATED_EVENT_UNSUPPORTED))
    @Test fun endedOtherNetwork() =
        captureEnded("other-network", VerificationFailed(VenueImportFailure.UNSUPPORTED_DEPLOYMENT))
    @Test fun endedLinkMismatch() = captureEnded("link-pack-mismatch", VenueImportOutcome.LinkPackMismatch)

    @Test fun radioEnded() {
        venue.show().broadcast().on { radio.onEnded!!(VenueRadioFailure.BLUETOOTH_UNAVAILABLE) }
        capture("radio-ended-broadcast", start)
    }
    @Test fun containerRejected() = captureFailedStart("container-rejected", VenueRadioFailure.CONTAINER_REJECTED)
    @Test fun advertiseFailed() = captureFailedStart("advertise-failed", VenueRadioFailure.ADVERTISE_FAILED)
    @Test fun permissionDenied() {
        radio.deferPermission = true
        venue.show().broadcast().on { radio.permission!!(false) }
        capture("start-failed-permission-denied", start)
    }

    @Test fun blockedNotStarted() = captureRefused("not-started", NotReady("notStarted", 1_790_294_500), check)
    @Test fun blockedExpired() = captureRefused("expired", NotReady("expired"))
    @Test fun blockedNoAnnouncement() = captureRefused("no-announcement", NotReady("noCurrentEnvelope"))
    @Test fun blockedRejected() = captureRefused("announcement-rejected", NotReady("envelopeRejected"))
    @Test fun blockedUpdated() = captureRefused("event-updated", NotReady("staleDefinition"))
    @Test fun blockedClock() = captureRefused("clock-unavailable", NotReady("clockUnavailable"), check)
    @Test fun rejectedMismatch() = captureRefused("link-pack-mismatch", VenueImportOutcome.LinkPackMismatch)
    @Test fun recordUnreachable() = captureRefused("record-unreachable", VenueScreenHarness.unreachable, check)
    @Test fun rejectedMalformed() = captureRefused("malformed", VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS)
    @Test fun rejectedNetwork() = captureRefused("other-network", VenueImportFailure.UNSUPPORTED_DEPLOYMENT)
    @Test fun rejectedSource() = captureRefused("other-record", VenueImportFailure.REGISTRY_SOURCE_MISMATCH)
    @Test fun rejectedUnregistered() = captureRefused("unregistered", VenueImportFailure.ANCHORED_RECORD_MISSING)
    @Test fun rejectedDefinition() = captureRefused("definition-rejected", VenueImportFailure.DEFINITION_REJECTED)
    @Test fun rejectedGated() = captureRefused("gated", VenueImportFailure.GATED_EVENT_UNSUPPORTED)
    @Test fun downloadFailed() = captureRefused("download-failed", VenueImportOutcome.FetchFailed)
    @Test fun downloadFailedWithASavedPack() {
        venue.show(saved = true).load(answer = VenueImportOutcome.FetchFailed)
        capture("refused-download-failed-with-saved-pack", check)
    }
    @Test fun linkUnreadable() = captureRefused("link-unreadable", VenueImportOutcome.LinkUnreadable)
    @Test fun addressMissing() = captureRefused("link-without-address", VenueImportOutcome.BundleAddressMissing)
    @Test fun addressUnsupported() = captureRefused("link-address-unsupported", VenueImportOutcome.BundleAddressUnsupported)

    private fun captureInterrupted(name: String, answer: VenueImportOutcome) {
        venue.show().broadcast().interrupt(answer)
        assertTrue(venue.state.isInterrupted, name)
        capture("interrupted-$name", "venue-check-again", stop)
    }

    private fun captureEnded(name: String, answer: VenueImportOutcome) {
        venue.show().broadcast().interrupt(answer)
        assertEquals(true, venue.state.refusal?.endedBroadcast, name)
        capture("broadcast-ended-$name", check)
    }

    private fun captureFailedStart(name: String, failure: VenueRadioFailure) {
        radio.startResult = false
        radio.startFailure = failure
        venue.show().broadcast()
        capture("start-failed-$name", start)
    }

    private fun captureRefused(name: String, failure: VenueImportFailure) = captureRefused(name, VerificationFailed(failure))

    private fun captureRefused(name: String, answer: VenueImportOutcome, vararg footer: String) {
        venue.show().load(answer = answer)
        capture("refused-$name", *footer)
    }

    private fun capture(name: String, vararg footer: String) {
        assertEquals(footer.toList(), venue.footer(), name)
        draw(name)
        compose.runOnIdle { venue.fontScale = 2f }
        draw("$name-large")
        scrollToTheEnd()
        draw("$name-large-end")
    }

    private fun scrollToTheEnd() {
        // The first one is the content. A link field can scroll too.
        val content = compose.onAllNodes(hasScrollAction()).onFirst()
        content.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        compose.waitForIdle()
        val range = content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(range.maxValue(), range.value())
    }

    private fun draw(name: String) = compose.runOnIdle {
        val view = requireNotNull(findComposeView(compose.activity.window.decorView))
        assertTrue(view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        assertTrue(bitmap.getPixel(0, 0) != 0, "The screen must be painted")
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
