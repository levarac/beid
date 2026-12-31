package org.levarac.beid.venue

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The link field, what is saved beside it, and Scan. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1600dp-mdpi")
class VenueLinkFieldTest {
    @get:Rule val compose = createComposeRule()
    private val venue by lazy { VenueScreenHarness(compose) }
    @After fun close() = venue.close()

    private fun type(link: String) = compose.onNodeWithTag("venue-link").performTextInput(link)

    @Test fun theScreenDoesNotSayThatThereIsNoPackBeforeTheFileHasBeenRead() {
        val files = VenueSavedPackTest.HeldFileWork()
        venue.show(fileWork = files)
        compose.onNodeWithText("Looking for a saved pack…").assertIsDisplayed()
        compose.onNodeWithText("No pack yet.").assertDoesNotExist()
        assertEquals(emptyList(), venue.footer())
        assertFalse(venue.exists("venue-link"))

        compose.runOnIdle { files.release() }
        compose.waitForIdle()

        compose.onNodeWithText("Looking for a saved pack…").assertDoesNotExist()
        compose.onNodeWithText("No pack yet.").assertIsDisplayed()
        assertTrue(venue.exists("venue-link"))
    }

    @Test fun anUnreadableSavedPackIsNotCalledMissing() {
        venue.damageTheFile()
        venue.show()
        assertEquals("Saved pack unreadable. Paste a new link.", venue.said("venue-saved-pack"))
        compose.onNodeWithText("No pack yet.").assertDoesNotExist()
        assertEquals(emptyList(), venue.footer())
    }

    @Test fun aPackThatCouldNotBeSavedIsSaidToBeUnsaved() {
        assertTrue(venue.folder.setWritable(false))
        val unsaved = "Not saved. This pack could not be saved. It stays on this device only until the app closes."
        venue.show().load()
        assertEquals(unsaved, venue.said("venue-not-saved"))
        venue.click("venue-start")
        assertEquals(unsaved, venue.said("venue-not-saved"))

        // Once it is no longer loaded, the button offers to check it.
        venue.click("venue-stop")
        venue.importer.answer = VenueScreenHarness.unreachable
        venue.on { checkSavedPack() }
        assertFalse(venue.exists("venue-not-saved"))
        assertEquals("Source: Pack file from packs.example", venue.said("venue-source"))
        assertFalse(venue.exists("venue-saved-at"))
        venue.load(NEXT_LINK, VenueImportOutcome.FetchFailed)
        compose.onNodeWithText("This pack is held only in memory. Check the pack to continue.").assertIsDisplayed()
    }

    @Test fun aLinkCanReplaceOneThatIsStillBeingFetched() {
        venue.show()
        venue.importer.hold = VenueImportStage.GETTING
        type(VENUE_LINK)
        venue.click("venue-use-link")
        assertEquals(listOf("venue-progress"), venue.footer())
        venue.importer.hold = null
        venue.click("venue-show-link").click("venue-use-link")
        assertEquals(listOf("venue-start"), venue.footer())
    }

    /** A new link would silently end the Start. */
    @Test fun noLinkCanBeUsedWhileAStartIsUnderWay() {
        venue.show().load()
        venue.click("venue-show-link")
        type(NEXT_LINK)
        venue.importer.hold = VenueImportStage.CHECKING
        venue.click("venue-start")
        compose.onNodeWithTag("venue-use-link").assertIsNotEnabled()
        compose.onNodeWithTag("venue-scan").assertIsNotEnabled()
        venue.importer.release()
        compose.waitForIdle()
        assertTrue(venue.state.isBroadcasting)
        compose.onNodeWithTag("venue-use-link").assertIsEnabled()
    }

    @Test fun aFailedDownloadKeepsTheLink() {
        venue.show()
        venue.importer.answer = VenueImportOutcome.FetchFailed
        type(VENUE_LINK)
        venue.click("venue-use-link")
        compose.onNodeWithTag("venue-link").assertTextContains(VENUE_LINK)
        compose.onNodeWithTag("venue-use-link").assertIsEnabled()
    }

    @Test fun pasteTakesTheLinkFromTheClipboard() {
        ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("link", VENUE_LINK))
        venue.show()
        compose.onNodeWithTag("venue-use-link").assertIsNotEnabled()
        compose.onNodeWithTag("venue-paste").assertContentDescriptionEquals("Paste venue link")
        venue.click("venue-paste")
        compose.onNodeWithTag("venue-link").assertTextContains(VENUE_LINK)
        assertEquals(emptyList(), venue.importer.log)
        compose.onNodeWithTag("venue-use-link").assertIsEnabled()
    }

    /** The field opens on request here, so both its text and that it is open have to survive. */
    @Test fun theOpenFieldAndItsLinkSurviveANewActivity() {
        venue.saveEarlier()
        venue.create()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { BeidAppTheme { VenueScreen(venue.controller) } }
        venue.click("venue-show-link")
        type(VENUE_LINK)

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag("venue-link").assertTextContains(VENUE_LINK)
    }

    @Test fun stopAlsoClearsTheLinkThatIsNoLongerInUse() {
        venue.show()
        type(VENUE_LINK)
        venue.click("venue-use-link").click("venue-start").click("venue-stop").click("venue-show-link")
        compose.onNodeWithTag("venue-use-link").assertIsNotEnabled()
    }

    @Test fun unavailableScanOpensTheField() {
        venue.show(saved = true)
        assertFalse(venue.exists("venue-link"))
        venue.click("venue-scan")
        assertEquals(
            "Scanning unavailable. QR scanning is not available in this build. Paste the link instead.",
            venue.said("venue-scan-unavailable"),
        )
        compose.onNodeWithTag("venue-link").assertIsDisplayed()
    }

    @Test fun aRefusedScanOpensTheFieldThatExplainsItWhileAPackIsReady() {
        venue.show(scanner = object : VenueQrLinkScanner {
            override suspend fun scan() = VenueQrScanResult.Link("broken")
        }).load()
        assertFalse(venue.exists("venue-link"))
        venue.importer.answer = VenueImportOutcome.LinkUnreadable
        venue.click("venue-scan")
        compose.onNodeWithTag("venue-link-message").assertIsDisplayed()
        compose.onNodeWithTag("venue-link").assertTextContains("broken")
        assertEquals(listOf("venue-start"), venue.footer())
    }
}
