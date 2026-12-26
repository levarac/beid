package org.levarac.beid.venue

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import java.io.File
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import androidx.test.core.app.ApplicationProvider
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
class VenueLinkScreenTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private val importer = FakeVenueImporter()
    private val file by lazy { File(folder.root, "venue-public-artifact.json") }
    @After fun close() { scope.cancel() }

    private fun show(
        importer: VenuePackImporter = this.importer,
        fileWork: CoroutineDispatcher = Dispatchers.Unconfined,
    ): VenueController {
        val controller = venueTestController(importer, radio, scope, file, fileWork)
        compose.setContent { BeidAppTheme { VenueScreen(controller) } }
        return controller
    }

    private fun paste(link: String = VENUE_LINK) {
        compose.onNodeWithTag("venue-link").performTextInput(link)
        compose.onNodeWithTag("venue-use-link").performClick()
        compose.waitForIdle()
    }

    private fun save() = VenuePublicArtifactStore(file).store(savedVenueRecord())

    @Test fun theScreenDoesNotSayThatThereIsNoPackBeforeTheFileHasBeenRead() {
        val files = HeldFileWork()
        show(fileWork = files)
        compose.onNodeWithText("Looking for a saved pack…").assertIsDisplayed()
        compose.onNodeWithText("No pack yet.").assertDoesNotExist()
        compose.onNodeWithTag("venue-check-saved").assertDoesNotExist()
        compose.onNodeWithTag("venue-link").assertDoesNotExist()

        compose.runOnIdle { files.release() }
        compose.waitForIdle()

        compose.onNodeWithText("Looking for a saved pack…").assertDoesNotExist()
        compose.onNodeWithText("No pack yet.").assertIsDisplayed()
        compose.onNodeWithTag("venue-check-saved").assertDoesNotExist()
    }

    @Test fun aSavedPackOpensUncheckedAndIsReadyOnlyAfterACheck() {
        save()
        show()
        compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Unchecked pack")
        compose.onNodeWithTag("venue-start").assertDoesNotExist()

        compose.onNodeWithTag("venue-check-saved").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Ready to broadcast")
        compose.onNodeWithText("Example Event").assertIsDisplayed()
        compose.onNodeWithTag("venue-start").assertIsEnabled()
        assertEquals(0, radio.starts)
    }

    @Test fun anUnreadableSavedPackIsNotCalledMissing() {
        file.writeText("not json")
        show()
        assertSaid("venue-saved-pack", "Saved pack unreadable. Paste a new link.")
        compose.onNodeWithText("No pack yet.").assertDoesNotExist()
        compose.onNodeWithTag("venue-check-saved").assertDoesNotExist()
    }

    @Test fun aPackThatCouldNotBeSavedIsSaidToBeUnsaved() {
        assertTrue(folder.root.setWritable(false))
        try {
            show()
            paste()
            val unsaved = "Not saved. This pack could not be saved. It stays on this device only until the app closes."
            assertSaid("venue-not-saved", unsaved)
            compose.onNodeWithTag("venue-start").performClick()
            assertSaid("venue-not-saved", unsaved)
            compose.onNodeWithTag("venue-stop").performClick()
            compose.onNodeWithTag("venue-not-saved").assertDoesNotExist()
            compose.onNodeWithText("This pack is held only in memory. Check the pack to continue.").assertIsDisplayed()
            compose.onNodeWithTag("venue-source").assertContentDescriptionEquals("Source: Pack file from packs.example")
            compose.onNodeWithTag("venue-saved-at").assertDoesNotExist()
        } finally {
            folder.root.setWritable(true)
        }
    }

    @Test fun aRefusedLinkIsSaidBesideTheRunningBroadcast() {
        show()
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        importer.reading = VenueLinkReading.Refused(VenueLinkFailure.MALFORMED_LINK)

        compose.onNodeWithTag("venue-show-link").performClick()
        compose.onNodeWithTag("venue-use-link").performScrollTo().performClick()

        compose.onNodeWithTag("venue-link-message").assertExists()
        compose.onNodeWithTag("venue-bluetooth")
            .assertContentDescriptionEquals("Asked to broadcast. Reception is unconfirmed.")
        compose.onNodeWithTag("venue-stop").assertIsDisplayed()
        assertEquals(1, radio.starts)
    }

    @Test fun everyLinkRefusalSaysWhatIsWrongWithTheLink() {
        val controller = show()
        val messages = mapOf(
            VenueLinkFailure.MALFORMED_LINK to
                "Not a venue link. That is not a venue link. Paste the whole link, including everything after the #.",
            VenueLinkFailure.MISSING_BUNDLE_URL to
                "Link names no source. This link names an event but does not say where to get its pack.",
            VenueLinkFailure.UNSUPPORTED_BUNDLE_URL to
                "Source not supported. This link points somewhere this app cannot fetch from.",
        )
        assertEquals(VenueLinkFailure.entries.toSet(), messages.keys)
        for ((failure, message) in messages) {
            importer.reading = VenueLinkReading.Refused(failure)
            compose.runOnIdle { controller.useLink("refused") }
            assertSaid("venue-link-message", message)
            compose.onNodeWithTag("venue-message").assertDoesNotExist()
        }
    }

    @Test fun everyImportFailureHasItsOwnMessage() {
        val controller = show()
        val messages = mapOf(
            VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS to "Pack rejected. This pack could not be read.",
            VenueImportFailure.HANDOFF_MISMATCH to
                "Pack rejected. The link and the pack do not agree. Ask the organizer for a current link.",
            VenueImportFailure.UNSUPPORTED_DEPLOYMENT to
                "Pack rejected. This pack is for a network this app does not support.",
            VenueImportFailure.REGISTRY_UNAVAILABLE to
                "Could not check pack. The event record could not be reached, so the pack was not checked.",
            VenueImportFailure.REGISTRY_SOURCE_MISMATCH to
                "Pack rejected. This pack came from a different event record than the one this app is set up for.",
            VenueImportFailure.ANCHORED_RECORD_MISSING to
                "Pack rejected. This event isn't in the event registration list.",
            VenueImportFailure.DEFINITION_REJECTED to
                "Pack rejected. This pack's signature or event details did not check out.",
            VenueImportFailure.GATED_EVENT_UNSUPPORTED to
                "Pack rejected. This event needs an entry code. Broadcasting those is not supported yet.",
        )
        assertEquals(VenueImportFailure.entries.toSet(), messages.keys)
        for ((failure, message) in messages) {
            importer.importing = { VenueImportResult.Rejected(failure) }
            compose.runOnIdle { controller.useLink(VENUE_LINK) }
            assertSaid("venue-message", message)
            compose.onNodeWithTag("venue-link-message").assertDoesNotExist()
        }
        assertEquals(0, radio.starts)
    }

    @Test fun everyBlockHasItsOwnMessage() {
        val controller = show()
        val messages = mapOf(
            VenueServingBlock.CLOCK_UNAVAILABLE to
                "Cannot broadcast. This device needs a working clock to check when it can broadcast.",
            VenueServingBlock.NOT_STARTED to "Cannot broadcast. This event has not started yet.",
            VenueServingBlock.EXPIRED to "Lease ended. The pack has expired. Paste a current link.",
            VenueServingBlock.NO_CURRENT_ENVELOPE to
                "No valid announcements. This pack has no announcement valid now. Paste a current link.",
            VenueServingBlock.ENVELOPE_REJECTED to
                "Announcement rejected. This announcement's signature or event details did not check out. " +
                "Ask the organizer for a current link.",
            VenueServingBlock.STALE_DEFINITION to
                "Cannot broadcast. This event has been updated. Ask the organizer for a current link.",
            VenueServingBlock.REGISTRY_UNAVAILABLE to
                "Cannot broadcast. The event record could not be reached, so it is unknown whether this may broadcast.",
        )
        assertEquals(VenueServingBlock.entries.toSet(), messages.keys)
        for ((reason, message) in messages) {
            importer.decide = { VenueServingDecision.Blocked(reason) }
            compose.runOnIdle { controller.useLink(VENUE_LINK) }
            assertSaid("venue-message", message)
        }
    }

    @Test fun aPackThatIsEarlySaysWhenItCanStart() {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            importer.decide = { VenueServingDecision.Blocked(VenueServingBlock.NOT_STARTED, 1_790_294_400) }
            show()
            paste()
            val said = compose.onNodeWithTag("venue-message").fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription].single().replace('\u202f', ' ')
            assertEquals("Cannot broadcast. Broadcasting can start at Fri, 09/25, 12:00 AM UTC.", said)
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test fun aFailedStartAndAnInterruptedBroadcastAreNotTheSame() {
        val controller = show()
        val messages = mapOf(
            VenueRadioFailure.CONTAINER_REJECTED to "The radio refused this pack and nothing is going out.",
            VenueRadioFailure.BLUETOOTH_UNAVAILABLE to "Bluetooth is unavailable for this device.",
            VenueRadioFailure.ADVERTISE_FAILED to "Broadcasting could not start.",
            VenueRadioFailure.PERMISSION_DENIED to "Bluetooth permission is needed to broadcast.",
        )
        assertEquals(VenueRadioFailure.entries.toSet(), messages.keys)
        for ((failure, message) in messages) {
            for ((accepted, title) in listOf(false to "Could not start broadcasting", true to "Broadcast interrupted")) {
                radio.startResult = accepted
                compose.runOnIdle { controller.useLink(VENUE_LINK) }
                compose.runOnIdle { controller.start() }
                compose.runOnIdle { radio.onUpdate!!(VenueRadioUpdate.Failed(failure)) }
                assertSaid("venue-message", "$title. $message")
                compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Radio stopped")
            }
        }
    }

    @Test fun aBroadcastThatTheRadioEndedIsCalledInterrupted() {
        val controller = show()
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.runOnIdle { radio.onUpdate!!(VenueRadioUpdate.Stopped) }
        assertSaid("venue-message", "Broadcast interrupted. Check the saved pack before starting again.")

        compose.runOnIdle { controller.stop() }
        compose.onNodeWithTag("venue-message").assertDoesNotExist()
    }

    @Test fun aFailedDownloadIsNotCalledARejectedPackAndKeepsTheLink() {
        importer.fetch = { null }
        show()
        paste()
        assertSaid("venue-message", "Pack unavailable. The pack could not be fetched.")
        compose.onNodeWithTag("venue-link").assertTextContains(VENUE_LINK)
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
    }

    @Test fun aLinkCanReplaceOneThatIsStillBeingFetched() {
        importer.fetch = { awaitCancellation() }
        show()
        paste()
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
        importer.fetch = { venueBundle }
        compose.onNodeWithTag("venue-show-link").performClick()
        compose.onNodeWithTag("venue-use-link").assertIsEnabled().performClick()
        compose.onNodeWithTag("venue-start").assertIsEnabled()
    }

    /**
     * TalkBack names the editable field "Link" whether it is empty or holds a link. The
     * caption above it is hidden, so that the name is read once.
     */
    @Test fun linkFieldKeepsItsAccessibleLabelEmptyAndPopulated() {
        show()
        compose.onNodeWithTag("venue-link").assertContentDescriptionEquals("Link")

        compose.onNodeWithTag("venue-link").performTextInput("https://venue.example/#test")

        compose.onNodeWithTag("venue-link").assertContentDescriptionEquals("Link")
        compose.onAllNodesWithText("Link", ignoreCase = true).assertCountEquals(0)
    }

    @Test fun pasteTakesTheLinkFromTheClipboard() {
        ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("link", VENUE_LINK))
        show()
        compose.onNodeWithTag("venue-use-link").assertIsNotEnabled()
        compose.onNodeWithTag("venue-paste").assertContentDescriptionEquals("Paste venue link").performClick()
        compose.onNodeWithTag("venue-link").assertTextContains(VENUE_LINK)
        assertEquals(emptyList<String>(), importer.log)
        compose.onNodeWithTag("venue-use-link").assertIsEnabled()
    }

    @Test fun stopAlsoClearsTheLinkThatIsNoLongerInUse() {
        show()
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.onNodeWithTag("venue-stop").performClick()
        compose.onNodeWithTag("venue-show-link").performClick()
        compose.onNodeWithTag("venue-use-link").assertIsNotEnabled()
    }

    @Test fun withoutAPackTheScreenAsksForALinkAndPromisesNoScanner() {
        show()
        compose.onNodeWithText("No pack yet.").assertIsDisplayed()
        compose.onNodeWithText("Paste the link the organizer gave you.").assertIsDisplayed()
        compose.onNodeWithTag("venue-scan-unavailable").assertDoesNotExist()
        compose.onNodeWithTag("venue-scan").assertIsEnabled()
    }

    @Test fun unavailableQrExplainsThePasteAlternativeAndOpensTheField() {
        save()
        show()
        compose.onNodeWithTag("venue-link").assertDoesNotExist()
        compose.onNodeWithTag("venue-scan").performClick()
        assertSaid(
            "venue-scan-unavailable",
            "Scanning unavailable. QR scanning is not available in this build. Paste the link instead.",
        )
        compose.onNodeWithTag("venue-link").assertIsDisplayed()
    }

    private fun assertSaid(tag: String, sentence: String) {
        compose.onNodeWithTag(tag).assertContentDescriptionEquals(sentence)
    }
}
