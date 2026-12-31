package org.levarac.beid.venue

import android.app.Activity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.core.app.ApplicationProvider
import org.levarac.beid.R
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-mdpi")
class VenueLinkScreenTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    @After fun close() { scope.cancel() }

    private fun show(importer: VenuePackImporter = VenuePackImporter { VenueImportOutcome.Ready(venueTestPack()) }): VenueController {
        val controller = VenueController(importer, radio, scope, clock = expiry.clock, expiry = expiry)
        compose.setContent { BeidAppTheme { VenueScreen(controller) } }
        return controller
    }

    private fun paste(link: String = "https://venue.example/#test") {
        compose.onNodeWithTag("venue-link").performTextInput(link)
        compose.onNodeWithTag("venue-use-link").performClick()
        compose.waitForIdle()
    }

    /**
     * TalkBack names the editable link field "Link" whether it is empty
     * or holds a link, as release/1.1.0's Material `label` did. The visual
     * caption above the field is hidden from semantics so the name is read
     * once, on the field it labels.
     */
    @Test fun linkFieldKeepsItsAccessibleLabelEmptyAndPopulated() {
        val label = ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.venue_link_label)
        show()

        compose.onNodeWithTag("venue-link").assertContentDescriptionEquals(label)

        compose.onNodeWithTag("venue-link").performTextInput("https://venue.example/#test")

        compose.onNodeWithTag("venue-link").assertContentDescriptionEquals(label)
        compose.onAllNodesWithText(label, ignoreCase = true).assertCountEquals(0)
    }

    @Test fun emptyPackExplainsBothInputsAndShowsQrBeforeAnyPermission() {
        show()
        compose.onNodeWithText("No pack yet.").assertIsDisplayed()
        compose.onNodeWithText("Paste the link the organizer gave you.").assertIsDisplayed()
        compose.onNodeWithTag("venue-scan").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
    }

    @Test fun unavailableQrExplainsThePasteAlternative() {
        show()
        compose.onNodeWithTag("venue-scan").performClick()
        compose.onNodeWithTag("venue-scan-unavailable").assertContentDescriptionEquals(
            "Scanning unavailable. QR scanning is not available in this build. Paste the link instead.",
        )
    }

    @Test fun importedPackShowsIdentityPeriodAndExplicitStart() {
        show()
        paste()
        compose.onNodeWithText("Example Event").assertIsDisplayed()
        compose.onNodeWithTag("venue-event-id").assertIsDisplayed().assert(
            hasStateDescription("0303030303030303030303030303030303030303030303030303030303030303"),
        )
        compose.onNodeWithTag("venue-permit-end").assertIsDisplayed()
        compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Ready to broadcast")
        compose.onNodeWithText("Start broadcasting").assertIsDisplayed()
        kotlin.test.assertEquals(0, radio.starts)
    }

    @Test fun startAndStopDescribeThePackWithoutClaimingOnAirProof() {
        show()
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        assertAskedToBroadcast()
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
        compose.onNodeWithTag("venue-stop").performClick()
        compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Not broadcasting")
        compose.onNodeWithText("Example Event").assertIsDisplayed()
    }

    @Test fun packThatReachedItsStopTimeIsNoLongerShownAsRequested() {
        var result: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
        show(VenuePackImporter { result })
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        assertAskedToBroadcast()

        result = VenueImportOutcome.FetchFailed
        compose.runOnIdle { expiry.advanceTo(1_790_294_700) }
        compose.waitForIdle()

        compose.onNodeWithTag("venue-bluetooth").assertContentDescriptionEquals("Bluetooth stopped.")
        compose.onNodeWithTag("venue-permit-end").assertDoesNotExist()
        compose.onNodeWithTag("venue-message").assertContentDescriptionEquals(
            "Broadcast interrupted. The pack could not be fetched. Broadcasting stopped. beid checks again every " +
                "30 seconds and continues when a check passes. Keep this screen open.",
        )
        compose.onNodeWithText("Check again").assertIsDisplayed().assertIsEnabled()
        kotlin.test.assertEquals(1, radio.stops)

        // The next check is planned, so Stop has something to end.
        compose.onNodeWithTag("venue-stop").assertIsEnabled().performClick()
        compose.onNodeWithTag("venue-status").assertContentDescriptionEquals("Not broadcasting")
        compose.onNodeWithTag("venue-stop").assertDoesNotExist()
        kotlin.test.assertNull(expiry.armedFor)
    }

    @Test fun decodedEventIsVisibleBeforeFetchingWithoutInventingAName() {
        val fetch = CompletableDeferred<ByteArray?>()
        show(SharedVenuePackImporter(null, VenueBundleAcquirer { fetch.await() }))
        val handoff = requireNotNull(javaClass.getResourceAsStream("/full-schedule.venue-handoff.hex"))
            .use { it.readBytes().decodeToString().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        paste("https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(handoff))
        compose.onNodeWithTag("venue-link-event").assertContentDescriptionContains("Link event: 996ab4d7cd078519", substring = true)
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Getting pack")
        compose.onNodeWithText("Example Event").assertDoesNotExist()
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
        kotlin.test.assertEquals(0, radio.starts)
    }

    @Test fun malformedLinkHasActionableCopy() {
        show(SharedVenuePackImporter(null, VenueBundleAcquirer { error("must not fetch") }))
        paste("not a link")
        compose.onNodeWithTag("venue-link-message").assertContentDescriptionEquals(
            "Not a venue link. That is not a venue link. Paste the whole link, including everything after the #.",
        )
    }

    @Test fun digestMismatchIsDistinctFromUnreadableLinkAndKeepsRadio() {
        var result: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
        val controller = show(VenuePackImporter { result })
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        result = VenueImportOutcome.LinkPackMismatch
        compose.runOnIdle { controller.useLink("https://venue.example/#changed") }
        compose.onNodeWithTag("venue-link-message").assertContentDescriptionEquals(
            "New pack not loaded. The link and the pack do not agree. Ask the organizer for a current link.",
        )
        assertAskedToBroadcast()
        kotlin.test.assertEquals(0, radio.stops)
    }

    @Test fun blockedPackUsesEverydayCopyInsteadOfInternalReason() {
        show(VenuePackImporter { VenueImportOutcome.NotReady("notStarted") })
        paste()
        compose.onNodeWithTag("venue-message").assertContentDescriptionEquals("Cannot broadcast. This event has not started yet.")
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
    }

    @Test fun missingPackAddressAndInsecureAddressHaveDifferentExplanations() {
        var result: VenueImportOutcome = VenueImportOutcome.BundleAddressMissing
        val controller = show(VenuePackImporter { result })
        paste()
        compose.onNodeWithTag("venue-link-message").assertContentDescriptionEquals(
            "Link names no source. This link names an event but does not say where to get its pack.",
        )
        result = VenueImportOutcome.BundleAddressUnsupported
        compose.runOnIdle { controller.useLink("another link") }
        compose.onNodeWithTag("venue-link-message").assertContentDescriptionEquals(
            "Source not supported. This link points somewhere this app cannot fetch from.",
        )
    }

    @Test fun rejectedPackCannotBeStarted() {
        show(VenuePackImporter { VenueImportOutcome.VerificationFailed(null) })
        paste()
        compose.onNodeWithTag("venue-message").assertContentDescriptionEquals("Could not check pack. The pack could not be verified.")
        compose.onNodeWithTag("venue-start").assertDoesNotExist()
        kotlin.test.assertEquals(0, radio.starts)
    }

    private fun assertAskedToBroadcast() = compose.onNodeWithTag("venue-bluetooth")
        .assertContentDescriptionEquals("Asked to broadcast. Reception is unconfirmed.")
}

internal fun venueTestPack() = VenuePack(
    "03".repeat(32), "Example Event", 1_790_294_400, 1_790_467_200, byteArrayOf(3),
    startAtUnixSeconds = 1_790_294_400, stopAtUnixSeconds = 1_790_294_700, bundle = byteArrayOf(),
    details = VenuePackDetails(
        registrarHex = "0x" + "1a".repeat(20), bundleDigestHex = "0c".repeat(32), relayHopCount = 0,
        scheduleEndsAtUnixSeconds = 1_790_467_200,
    ),
)

/** Stands still at the start of [venueTestPack]. */
internal fun venueTestClock() = VenueClock(wallMillis = { 1_790_294_400_000 }, sinceBootMillis = { 0 })

internal class VenueTestRadio : VenueRadio {
    override var onEnded: ((VenueRadioFailure) -> Unit)? = null
    override var startFailure = VenueRadioFailure.ADVERTISE_FAILED
    var starts = 0
    var stops = 0
    var permission: ((Boolean) -> Unit)? = null
    var deferPermission = false
    var startResult = true
    val containers = mutableListOf<ByteArray>()
    override fun setActivity(activity: Activity?) = Unit
    override fun requestPermission(completion: (Boolean) -> Unit) {
        if (deferPermission) permission = completion else completion(true)
    }
    override fun start(container: ByteArray): Boolean { starts++; containers += container; return startResult }
    override fun stop() { stops++ }
    override fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = false
    override fun dispose() = Unit
}

/**
 * Runs the task when time passes up to its stop time, when a test changes the clock, and at once when
 * the stop time has come already.
 */
internal class VenueTestExpiry(now: Long = 0) : VenueExpiryScheduler {
    var now = now
        private set
    private var sinceBoot = 0L
    private var waiting: Pair<Long, () -> Unit>? = null
    val clock = VenueClock(wallMillis = { this.now * 1_000 }, sinceBootMillis = { sinceBoot * 1_000 })
    val armedFor: Long? get() = waiting?.first
    override fun schedule(stopAtUnixSeconds: Long, task: () -> Unit) {
        waiting = stopAtUnixSeconds to task
        advanceTo(now)
    }
    override fun cancel() { waiting = null }

    /** Time passes. */
    fun advanceTo(time: Long) {
        sinceBoot += time - now
        now = time
        if (now >= (armedFor ?: return)) run()
    }

    /** Someone sets the clock, and no time passes. */
    fun setClock(time: Long) {
        now = time
        run()
    }

    private fun run() {
        val task = waiting?.second ?: return
        waiting = null
        task()
    }
}
