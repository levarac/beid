package org.levarac.beid.venue

import android.app.Activity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
        compose.onNodeWithText("No pack yet. Paste the link the organiser gave you, or scan its QR code.").assertIsDisplayed()
        compose.onNodeWithTag("venue-scan").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("venue-start").assertIsNotEnabled()
    }

    @Test fun unavailableQrExplainsThePasteAlternative() {
        show()
        compose.onNodeWithTag("venue-scan").performClick()
        compose.onNodeWithText("QR scanning is not available in this build. Paste the link instead.").assertIsDisplayed()
    }

    @Test fun importedPackShowsIdentityPeriodAndExplicitStart() {
        show()
        paste()
        compose.onNodeWithText("Example Event").assertIsDisplayed()
        compose.onNodeWithText("0303030303030303…").assertIsDisplayed()
        compose.onNodeWithText("Valid", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Pack checked. Start broadcasting when ready.").assertIsDisplayed()
        compose.onNodeWithText("Start broadcasting").assertIsDisplayed()
        kotlin.test.assertEquals(0, radio.starts)
    }

    @Test fun startRefreshAndStopDescribeThePackWithoutClaimingOnAirProof() {
        show()
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Asked to broadcast").assertIsDisplayed()
        compose.onNodeWithText("Reception is unconfirmed.").assertIsDisplayed()
        compose.onNodeWithText("Refresh pack").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("venue-stop").performClick()
        compose.onNodeWithText("Broadcast stopped.").assertIsDisplayed()
        compose.onNodeWithText("Example Event").assertIsDisplayed()
    }

    @Test fun packThatReachedItsStopTimeIsNoLongerShownAsRequested() {
        var result: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
        show(VenuePackImporter { result })
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Asked to broadcast").assertIsDisplayed()

        result = VenueImportOutcome.FetchFailed
        compose.runOnIdle { expiry.advanceTo(1_790_294_700) }
        compose.waitForIdle()

        compose.onNodeWithText("Asked to broadcast").assertDoesNotExist()
        compose.onNodeWithText("Requested until", substring = true).assertDoesNotExist()
        compose.onNodeWithText("This pack’s current period has ended. Refresh it.").assertIsDisplayed()
        compose.onNodeWithText("Waiting for Bluetooth permission.").assertDoesNotExist()
        compose.onNodeWithText("Start broadcasting").assertIsDisplayed().assertIsEnabled()
        kotlin.test.assertEquals(1, radio.stops)

        // The next check is planned, so Stop has something to end.
        compose.onNodeWithTag("venue-stop").assertIsEnabled().performClick()
        compose.onNodeWithText("Broadcast stopped.").assertIsDisplayed()
        compose.onNodeWithTag("venue-stop").assertIsNotEnabled()
        kotlin.test.assertNull(expiry.armedFor)
    }

    @Test fun decodedEventIsVisibleBeforeFetchingWithoutInventingAName() {
        val fetch = CompletableDeferred<ByteArray?>()
        show(SharedVenuePackImporter(null, VenueBundleAcquirer { fetch.await() }))
        val handoff = requireNotNull(javaClass.getResourceAsStream("/full-schedule.venue-handoff.hex"))
            .use { it.readBytes().decodeToString().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        paste("https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(handoff))
        compose.onNodeWithText("Link event: 996ab4d7cd078519…").assertIsDisplayed()
        compose.onNodeWithText("Getting pack").assertIsDisplayed()
        compose.onNodeWithText("Example Event").assertDoesNotExist()
        compose.onNodeWithTag("venue-start").assertIsNotEnabled()
        kotlin.test.assertEquals(0, radio.starts)
    }

    @Test fun malformedLinkHasActionableCopy() {
        show(SharedVenuePackImporter(null, VenueBundleAcquirer { error("must not fetch") }))
        paste("not a link")
        compose.onNodeWithText("That is not a venue link. Paste the whole link, including everything after the #.").assertIsDisplayed()
    }

    @Test fun digestMismatchIsDistinctFromUnreadableLinkAndKeepsRadio() {
        var result: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
        val controller = show(VenuePackImporter { result })
        paste()
        compose.onNodeWithTag("venue-start").performClick()
        compose.waitForIdle()
        result = VenueImportOutcome.LinkPackMismatch
        compose.runOnIdle { controller.useLink("https://venue.example/#changed") }
        compose.onNodeWithText("The link and the pack do not agree. Ask the organizer for a current link.").assertIsDisplayed()
        compose.onNodeWithText("Asked to broadcast").assertIsDisplayed()
        kotlin.test.assertEquals(0, radio.stops)
    }

    @Test fun blockedPackUsesEverydayCopyInsteadOfInternalReason() {
        show(VenuePackImporter { VenueImportOutcome.NotReady("notStarted") })
        paste()
        compose.onNodeWithText("This event has not started yet.").assertIsDisplayed()
        compose.onNodeWithTag("venue-start").assertIsNotEnabled()
    }

    @Test fun missingPackAddressAndInsecureAddressHaveDifferentExplanations() {
        var result: VenueImportOutcome = VenueImportOutcome.BundleAddressMissing
        val controller = show(VenuePackImporter { result })
        paste()
        compose.onNodeWithText("This link names an event but does not say where to get its pack.").assertIsDisplayed()
        result = VenueImportOutcome.BundleAddressUnsupported
        compose.runOnIdle { controller.useLink("another link") }
        compose.onNodeWithText("The pack must use a secure HTTPS address.").assertIsDisplayed()
    }

    @Test fun rejectedPackCannotBeStarted() {
        show(VenuePackImporter { VenueImportOutcome.VerificationFailed })
        paste()
        compose.onNodeWithText("The pack could not be verified.").assertIsDisplayed()
        compose.onNodeWithTag("venue-start").assertIsNotEnabled()
        kotlin.test.assertEquals(0, radio.starts)
    }
}

internal fun venueTestPack() = VenuePack(
    "03".repeat(32), "Example Event", 1_790_294_400, 1_790_467_200, byteArrayOf(3),
    startAtUnixSeconds = 1_790_294_400, stopAtUnixSeconds = 1_790_294_700, bundle = byteArrayOf(),
)

/** Stands still at the start of [venueTestPack]. */
internal fun venueTestClock() = VenueClock(wallMillis = { 1_790_294_400_000 }, sinceBootMillis = { 0 })

internal class VenueTestRadio : VenueRadio {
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
