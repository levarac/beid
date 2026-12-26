package org.levarac.beid.venue

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the Venue screen shows in each state, in which order, and what TalkBack reads.
 * Native graphics, because the legacy mode measures every character as 1 px wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VenueScreenLayoutTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio = VenueTestRadio()
    private val importer = FakeVenueImporter()
    private val file by lazy { File(folder.root, "venue-public-artifact.json") }
    private val zone = TimeZone.getDefault()
    private var nowMillis = 1_790_294_500_000

    @Before fun useOneTimeZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun close() {
        scope.cancel()
        TimeZone.setDefault(zone)
    }

    private fun show(fontScale: Float = 1f, saved: Boolean = false): VenueController {
        if (saved) VenuePublicArtifactStore(file).store(savedVenueRecord())
        val controller = venueTestController(importer, radio, scope, file) { nowMillis }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme { VenueScreen(controller) }
            }
        }
        return controller
    }

    private fun VenueController.on(act: VenueController.() -> Unit) = apply {
        compose.runOnIdle { act() }
        compose.waitForIdle()
    }

    private fun VenueController.ready() = on { useLink(VENUE_LINK) }
    private fun VenueController.broadcasting() = ready().on { start() }

    private fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    private fun assertOrder(vararg tags: String) {
        val tops = tags.map { it to top(it) }
        assertEquals(tops.sortedBy { it.second }.map { it.first }, tags.toList(), "from top to bottom: $tops")
        assertEquals(tops.size, tops.map { it.second }.distinct().size, "one below the other: $tops")
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Every control the footer can hold. */
    private fun footer() =
        listOf("venue-check-saved", "venue-progress", "venue-start", "venue-stop").filter(::exists)

    // Order

    @Test fun aReadyPackIsShownAboveTheWaysToReplaceIt() {
        show().ready()
        assertOrder(
            "venue-event-name", "venue-permit-end", "venue-bluetooth", "venue-scan", "venue-show-link",
            "venue-event-id", "venue-registrar", "venue-digest", "venue-delivery", "venue-schedule-end", "venue-battery",
        )
        assertTrue(!exists("venue-intro"))
    }

    @Test fun aBroadcastIsShownAboveTheWaysToReplaceIt() {
        show().broadcasting()
        assertOrder(
            "venue-event-name", "venue-permit-end", "venue-bluetooth", "venue-interruption-warning",
            "venue-scan", "venue-show-link", "venue-event-id", "venue-battery",
        )
    }

    @Test fun aRefusingRadioIsShownAboveTheWaysToReplaceThePack() {
        show().broadcasting().on { radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED)) }
        assertOrder("venue-message", "venue-bluetooth", "venue-scan", "venue-show-link", "venue-battery")
        assertTrue(!exists("venue-intro") && !exists("venue-event-id"))
    }

    @Test fun withoutACheckedPackTheWaysToGetOneComeFirst() {
        show()
        assertOrder("venue-intro", "venue-scan", "venue-link", "venue-use-link", "venue-saved-pack", "venue-bluetooth", "venue-battery")
    }

    @Test fun aBlockedPackIsExplainedBelowTheWaysToReplaceIt() {
        importer.decide = { VenueServingDecision.Blocked(VenueServingBlock.EXPIRED) }
        show().ready()
        assertOrder("venue-intro", "venue-scan", "venue-link", "venue-message", "venue-bluetooth", "venue-battery")
    }

    // The one main action

    @Test fun theNextStepWithoutAPackIsALinkSoTheFieldIsOpenAndTheFooterEmpty() {
        show()
        assertEquals(emptyList(), footer())
        compose.onNodeWithTag("venue-link").assertIsDisplayed()
        assertTrue(!exists("venue-show-link"), "a row that opens an open field")
    }

    @Test fun aSavedPackIsCheckedFirstAndTheFieldOpensOnRequest() {
        show(saved = true)
        assertEquals(listOf("venue-check-saved"), footer())
        compose.onNodeWithText("Check saved pack").assertIsDisplayed()
        assertTrue(!exists("venue-link"))

        compose.onNodeWithTag("venue-show-link").performClick()
        compose.onNodeWithTag("venue-link").assertIsDisplayed()
        compose.onNodeWithTag("venue-show-link").performClick()
        assertTrue(!exists("venue-link"))
    }

    @Test fun aRunningCheckIsTheOnlyThingInTheFooter() {
        val controller = show()
        for ((label, hold) in listOf<Pair<String, () -> Unit>>(
            "Checking permission" to { importer.decide = { awaitCancellation() } },
            "Checking pack" to { importer.importing = { awaitCancellation() } },
            "Getting pack" to { importer.fetch = { awaitCancellation() } },
        )) {
            hold()
            controller.ready()
            assertEquals(listOf("venue-progress"), footer(), label)
            compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals(label)
        }
    }

    @Test fun readyOffersStartAndABroadcastOffersStop() {
        val controller = show().ready()
        assertEquals(listOf("venue-start"), footer())
        assertTrue(!exists("venue-link"), "the field closes once the pack is ready")
        compose.onNodeWithTag("venue-start").performClick()
        assertEquals(listOf("venue-stop"), footer())
        compose.onNodeWithText("Stop broadcasting").performClick()
        assertEquals(listOf("venue-check-saved"), footer())
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
    }

    @Test fun aBlockDecidesWhetherAnotherCheckCanHelp() {
        val controller = show()
        val again = listOf("venue-check-saved")
        val footers = mapOf(
            VenueServingBlock.CLOCK_UNAVAILABLE to again,
            VenueServingBlock.NOT_STARTED to again,
            VenueServingBlock.REGISTRY_UNAVAILABLE to again,
            VenueServingBlock.EXPIRED to emptyList(),
            VenueServingBlock.NO_CURRENT_ENVELOPE to emptyList(),
            VenueServingBlock.ENVELOPE_REJECTED to emptyList(),
            VenueServingBlock.STALE_DEFINITION to emptyList(),
        )
        assertEquals(VenueServingBlock.entries.toSet(), footers.keys)
        for ((reason, expected) in footers) {
            importer.decide = { VenueServingDecision.Blocked(reason) }
            controller.ready()
            assertEquals(expected, footer(), reason.name)
            assertEquals(expected.isEmpty(), exists("venue-link"), "the field is open if a link is next: $reason")
            if (expected.isNotEmpty()) compose.onNodeWithText("Check again").assertIsDisplayed()
        }
    }

    @Test fun aRejectedPackNeedsALinkUnlessTheRecordWasOnlyOutOfReach() {
        val controller = show()
        for (failure in VenueImportFailure.entries) {
            importer.importing = { VenueImportResult.Rejected(failure) }
            controller.ready()
            val expected = if (failure == VenueImportFailure.REGISTRY_UNAVAILABLE) listOf("venue-check-saved") else emptyList()
            assertEquals(expected, footer(), failure.name)
        }
        importer.fetch = { null }
        controller.ready()
        assertEquals(emptyList(), footer(), "a failed download")
    }

    @Test fun aRefusingRadioLeadsBackToACheck() {
        show().broadcasting().on { radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)) }
        assertEquals(listOf("venue-check-saved"), footer())
        compose.onNodeWithText("Check saved pack").assertIsDisplayed()
    }

    @Test fun anOpenPermissionRequestIsAStartThatCanBeStopped() {
        radio.deferPermission = true
        val controller = show().broadcasting()
        assertEquals(listOf("venue-progress", "venue-stop"), footer())
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Starting broadcast")
        compose.onNodeWithTag("venue-bluetooth").assertContentDescriptionEquals("Waiting for Bluetooth.")
        compose.onNodeWithText("Example Event").assertIsDisplayed()

        compose.onNodeWithTag("venue-stop").performClick()
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
    }

    @Test fun aStartThatChecksAgainIsNotShownAsAnOrdinaryCheck() {
        val controller = show().ready()
        nowMillis = 1_790_294_700_000
        importer.decide = { awaitCancellation() }
        controller.on { start() }

        assertEquals(VenueServingStatus.Evaluating, controller.state.value.status)
        assertEquals(listOf("venue-progress", "venue-stop"), footer())
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Starting broadcast")
        compose.onAllNodesWithText("Checking permission", ignoreCase = true).fetchSemanticsNodes()
            .let { assertEquals(0, it.size) }
        compose.onNodeWithTag("venue-bluetooth").assertContentDescriptionEquals("Bluetooth stopped.")
        assertOrder("venue-status", "venue-bluetooth", "venue-scan")

        compose.onNodeWithTag("venue-stop").assertIsEnabled().performClick()
        assertEquals(VenueServingStatus.Idle, controller.state.value.status)
        assertEquals(0, radio.starts)
    }

    // What is said

    @Test fun receptionIsCalledUnconfirmedOnlyWhileAskedToBroadcast() {
        val controller = show().ready()
        compose.onNodeWithTag("venue-bluetooth").assertContentDescriptionEquals("Bluetooth stopped.")
        assertTrue(!exists("venue-unconfirmed"))
        controller.on { start() }
        compose.onNodeWithTag("venue-bluetooth")
            .assertContentDescriptionEquals("Asked to broadcast. Reception is unconfirmed.")
        assertTrue(exists("venue-unconfirmed"))
        controller.on { radio.onUpdate!!(VenueRadioUpdate.Failed(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)) }
        compose.onNodeWithTag("venue-bluetooth").assertContentDescriptionEquals("Bluetooth failed.")
        assertTrue(!exists("venue-unconfirmed"))
    }

    @Test fun aBroadcastWarnsAboutLeavingAndClaimsNoEndOfItsOwn() {
        val controller = show().ready()
        assertTrue(!exists("venue-interruption-warning"))
        controller.on { start() }
        compose.onNodeWithText(
            "Leaving this screen or locking this device can interrupt broadcasting. " +
                "Keeping the screen awake uses more battery. Connect to power for long events.",
        ).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Time remaining", ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("until", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
    }

    @Test fun everyRowIsReadAsOneSentence() {
        show().ready()
        for ((tag, spoken) in mapOf(
            "venue-permit-end" to "Current broadcast permit ends: Fri, 09/25, 12:05 AM UTC",
            "venue-registrar" to "Registrar: 0x1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a",
            "venue-digest" to "Pack digest: 0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c",
            "venue-delivery" to "Delivery: Direct · hop 0",
            "venue-schedule-end" to "Pack schedule ends: Sun, 09/27, 12:00 AM UTC",
            "venue-battery" to "Battery: Not yet available",
        )) assertEquals(spoken, spoken(tag))
    }

    @Test fun timesFollowThe24HourSettingOfTheDevice() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.System.putString(resolver, Settings.System.TIME_12_24, "24")
        show().ready()
        assertEquals("Current broadcast permit ends: Fri, 09/25, 00:05 UTC", spoken("venue-permit-end"))
    }

    @Test fun talkBackIsToldWhenTheStateChanges() {
        val controller = show(saved = true)
        assertAnnounced("venue-status")
        assertAnnounced("venue-bluetooth")
        controller.broadcasting().on { radio.onUpdate!!(VenueRadioUpdate.Stopped) }
        assertAnnounced("venue-message")
    }

    private fun assertAnnounced(tag: String) = assertEquals(
        LiveRegionMode.Polite,
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        tag,
    )

    @Test fun aSavedPackNamesItsSourceAndTime() {
        show(saved = true)
        compose.onNodeWithTag("venue-saved-pack").assertIsDisplayed()
        compose.onNodeWithText("Saved on this device. Check the pack to continue.").assertIsDisplayed()
        assertEquals("Source: Pack file from saved.example", spoken("venue-source"))
        assertEquals("Saved: Sep 21, 2026, 2:13 PM", spoken("venue-saved-at"))
    }

    @Test fun theEndOfTheScheduleIsLeftOutIfThePermitReachesIt() {
        importer.decide = {
            VenueServingDecision.Permitted(venueTestPermit().copy(scheduleEndsAtUnixSeconds = 1_790_294_700))
        }
        show().ready()
        assertTrue(exists("venue-permit-end") && !exists("venue-schedule-end"))
    }

    @Test fun aRelayedAnnouncementNamesItsHops() {
        importer.decide = { VenueServingDecision.Permitted(venueTestPermit().copy(relayHopCount = 2)) }
        show().ready()
        assertEquals("Delivery: Relayed · hop 2", spoken("venue-delivery"))
    }

    @Test fun theWholeEventIdIsCopied() {
        show().ready()
        compose.onNodeWithTag("venue-event-id").assertContentDescriptionEquals("Copy event ID").performClick()
        val id = "0303030303030303030303030303030303030303030303030303030303030303"
        assertEquals(
            id,
            compose.onNodeWithTag("venue-event-id").fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        assertEquals(id, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun theBatteryFollowsTheSystem() {
        show()
        for ((level, shown) in listOf(80 to "80%", 5 to "5%")) {
            ApplicationProvider.getApplicationContext<Context>().sendStickyBroadcast(
                Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100),
            )
            compose.waitForIdle()
            assertEquals("Battery: $shown", spoken("venue-battery"))
        }
    }

    // Font size

    @Test fun aLabelStandsBesideItsValueAtTheNormalSize() {
        show(fontScale = 1f).ready()
        for (row in listOf("venue-permit-end", "venue-digest", "venue-battery")) {
            val (label, value) = parts(row)
            assertTrue(label.right <= value.left, "$row: $label beside $value")
        }
    }

    @Test fun aLabelStandsAboveItsValueAtLargeSizes() {
        show(fontScale = 2f).ready()
        for (row in listOf("venue-permit-end", "venue-bluetooth", "venue-registrar", "venue-digest", "venue-battery")) {
            val (label, value) = parts(row)
            assertTrue(label.bottom <= value.top, "$row: $label above $value")
            assertEquals(label.left, value.left, "$row starts at one edge")
        }
    }

    @Test fun theMainActionStaysReachableAtTheLargestSize() {
        show(fontScale = 2f).broadcasting()
        compose.onNodeWithTag("venue-stop").assertIsDisplayed()
        compose.onNodeWithTag("venue-battery").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("venue-stop").assertIsDisplayed()
    }

    /** The time format separates the hour from AM or PM with a narrow no-break space on some versions. */
    private fun spoken(tag: String): String? = compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.replace('\u202f', ' ')

    private fun parts(row: String) = listOf("$row-label", "$row-value").map {
        compose.onNodeWithTag(it, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    }
}
