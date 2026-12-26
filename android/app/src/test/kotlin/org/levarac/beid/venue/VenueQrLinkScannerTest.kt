package org.levarac.beid.venue

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import java.io.File
import java.util.Base64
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
class VenueQrLinkScannerTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @get:Rule val folder = TemporaryFolder()
    @After fun close() { scope.cancel() }

    private fun controller(importer: VenuePackImporter, radio: VenueRadio) =
        venueTestController(importer, radio, scope, File(folder.root, "venue-public-artifact.json"))

    @Test fun scannedLinkUsesTheSameSharedDecodeAndAcquisitionPathAsPaste() {
        val handoff = requireNotNull(javaClass.getResourceAsStream("/full-schedule.venue-handoff.hex"))
            .use { it.readBytes().decodeToString().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        val link = "https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(handoff)
        val fetched = mutableListOf<String>()
        val radio = VenueTestRadio()
        val controller = controller(SharedVenuePackImporter(null, VenueBundleAcquirer { fetched += it; null }), radio)
        val scanner = FakeQrScanner(VenueQrScanResult.Link(link))
        compose.setContent { BeidAppTheme { VenueScreen(controller, scanner) } }
        compose.onNodeWithTag("venue-scan").performClick()
        compose.onNodeWithTag("venue-message")
            .assertContentDescriptionEquals("Pack unavailable. The pack could not be fetched.")
        kotlin.test.assertEquals(1, scanner.calls)
        kotlin.test.assertEquals(listOf(org.levarac.parallax.venue.decodeVenueHandoffLink(link)!!.bundleUrl), fetched)
        kotlin.test.assertEquals(0, radio.starts)
    }

    @Test fun malformedScannedLinkShowsTheSameInputRefusalWithoutFetching() {
        val controller = controller(SharedVenuePackImporter(null, VenueBundleAcquirer { error("must not fetch") }), VenueTestRadio())
        compose.setContent { BeidAppTheme { VenueScreen(controller, FakeQrScanner(VenueQrScanResult.Link("broken"))) } }
        compose.onNodeWithTag("venue-scan").performClick()
        compose.onNodeWithTag("venue-link-message").assertContentDescriptionEquals(
            "Not a venue link. That is not a venue link. Paste the whole link, including everything after the #.",
        )
    }

    @Test fun aRefusedScanOpensTheFieldThatExplainsItWhileAPackIsReady() {
        val importer = FakeVenueImporter()
        val controller = controller(importer, VenueTestRadio())
        compose.setContent { BeidAppTheme { VenueScreen(controller, FakeQrScanner(VenueQrScanResult.Link("broken"))) } }
        compose.runOnIdle { controller.useLink(VENUE_LINK) }
        compose.onNodeWithTag("venue-link").assertDoesNotExist()
        importer.reading = VenueLinkReading.Refused(VenueLinkFailure.MALFORMED_LINK)

        compose.onNodeWithTag("venue-scan").performClick()

        compose.onNodeWithTag("venue-link-message").assertIsDisplayed()
        kotlin.test.assertIs<VenueServingStatus.Ready>(controller.state.value.status)
    }

    @Test fun cancellingScannerDoesNotImportOrTouchTheRadio() {
        val radio = VenueTestRadio()
        val importer = FakeVenueImporter()
        val controller = controller(importer, radio)
        compose.setContent { BeidAppTheme { VenueScreen(controller, FakeQrScanner(VenueQrScanResult.Cancelled)) } }
        compose.onNodeWithTag("venue-scan").performClick()
        compose.waitForIdle()
        kotlin.test.assertEquals(0, radio.starts)
        kotlin.test.assertEquals(0, radio.stops)
        kotlin.test.assertEquals(emptyList<String>(), importer.log)
        kotlin.test.assertEquals(VenueServingStatus.Idle, controller.state.value.status)
    }

    private class FakeQrScanner(private val result: VenueQrScanResult) : VenueQrLinkScanner {
        var calls = 0
        override suspend fun scan(): VenueQrScanResult { calls++; return result }
    }
}
