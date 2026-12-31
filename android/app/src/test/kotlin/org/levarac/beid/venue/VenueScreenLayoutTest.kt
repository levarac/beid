package org.levarac.beid.venue

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.venue.VenueImportOutcome.NotReady
import org.levarac.beid.venue.VenueImportOutcome.Ready
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The order of the Venue screen, its rows and what TalkBack reads for them.
 * Native graphics, because the legacy mode measures every character as 1 px wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VenueScreenLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val venue by lazy { VenueScreenHarness(compose) }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @After fun close() = venue.close()

    private fun assertOrder(vararg tags: String) {
        val tops = tags.map { it to compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sortedBy { it.second }.map { it.first }, tags.toList(), "from top to bottom: $tops")
        assertEquals(tops.size, tops.map { it.second }.distinct().size, "one below the other: $tops")
    }

    @Test fun aReadyPackIsShownAboveTheWaysToReplaceIt() {
        venue.show().load()
        assertOrder(
            "venue-event-name", "venue-permit-end", "venue-remaining", "venue-status", "venue-bluetooth", "venue-scan",
            "venue-show-link", "venue-event-id", "venue-registrar", "venue-digest", "venue-delivery",
            "venue-schedule-end", "venue-battery",
        )
        assertFalse(venue.exists("venue-intro"))
        assertFalse(venue.exists("venue-link"), "the field closes once a pack is loaded")
    }

    @Test fun aBroadcastIsShownAboveTheWaysToReplaceIt() {
        venue.show().broadcastWithPending()
        assertOrder(
            "venue-event-name", "venue-permit-end", "venue-remaining", "venue-bluetooth", "venue-interruption-warning",
            "venue-pending", "venue-scan", "venue-show-link", "venue-event-id", "venue-battery",
        )
    }

    @Test fun aProblemOfTheLoadedPackIsShownAboveTheWaysToReplaceIt() {
        venue.show().broadcast().interrupt()
        assertOrder("venue-event-name", "venue-message", "venue-bluetooth", "venue-scan", "venue-battery")
        venue.on { stop() }
        venue.expiry.setClock(1_790_294_400)
        venue.load().on { start() }.on { venue.radio.onEnded!!(VenueRadioFailure.ADVERTISE_FAILED) }
        assertOrder("venue-event-name", "venue-status", "venue-message", "venue-bluetooth", "venue-scan", "venue-battery")
    }

    @Test fun withoutALoadedPackTheWaysToGetOneComeFirst() {
        venue.show()
        assertOrder("venue-intro", "venue-scan", "venue-link", "venue-use-link", "venue-saved-pack", "venue-bluetooth", "venue-battery")
        assertFalse(venue.exists("venue-event-id"))
        venue.load(answer = NotReady("expired"))
        assertOrder("venue-intro", "venue-scan", "venue-link", "venue-message", "venue-bluetooth", "venue-battery")
    }

    @Test fun theLinkFieldOpensAndClosesOnRequest() {
        venue.show(saved = true)
        assertFalse(venue.exists("venue-link"))
        venue.click("venue-show-link")
        compose.onNodeWithTag("venue-link").assertIsDisplayed()
        venue.click("venue-show-link")
        assertFalse(venue.exists("venue-link"))
    }

    @Test fun receptionIsCalledUnconfirmedOnlyWhileAskedToBroadcast() {
        venue.show().load()
        assertEquals("Bluetooth stopped.", venue.said("venue-bluetooth"))
        assertFalse(venue.exists("venue-unconfirmed"))
        venue.on { start() }
        assertEquals("Asked to broadcast. Reception is unconfirmed.", venue.said("venue-bluetooth"))
        assertTrue(venue.exists("venue-unconfirmed"))
        venue.on { venue.radio.onEnded!!(VenueRadioFailure.BLUETOOTH_UNAVAILABLE) }
        assertEquals("Bluetooth failed.", venue.said("venue-bluetooth"))
        assertFalse(venue.exists("venue-unconfirmed"))
    }

    @Test fun everyRowIsReadAsOneSentence() {
        venue.show().load()
        for ((tag, said) in mapOf(
            "venue-permit-end" to "Current broadcast permit ends: Fri, 09/25, 12:05 AM UTC",
            "venue-registrar" to "Registrar: 0x1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a",
            "venue-digest" to "Pack digest: 0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c",
            "venue-delivery" to "Delivery: Direct · hop 0",
            "venue-schedule-end" to "Pack schedule ends: Sun, 09/27, 12:00 AM UTC",
            "venue-battery" to "Battery: Not yet available",
        )) assertEquals(said, venue.said(tag))
    }

    @Test fun timesFollowThe24HourSettingOfTheDevice() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        venue.show().load()
        assertEquals("Current broadcast permit ends: Fri, 09/25, 00:05 UTC", venue.said("venue-permit-end"))
    }

    @Test fun aSavedPackNamesItsSourceAndTime() {
        venue.show(saved = true)
        compose.onNodeWithText("Saved on this device. Check the pack to continue.").assertIsDisplayed()
        assertEquals("Source: Pack file from saved.example", venue.said("venue-source"))
        assertEquals("Saved: Sep 21, 2026, 2:13 PM", venue.said("venue-saved-at"))
    }

    /** The button offers the saved pack beside the refused link, so the screen says which one that is. */
    @Test fun aRefusedLinkLeavesTheSavedPackNamed() {
        venue.show(saved = true).load(answer = VenueImportOutcome.FetchFailed)
        assertEquals("Source: Pack file from saved.example", venue.said("venue-source"))
        compose.onNodeWithText("Saved on this device. Check the pack to continue.").assertIsDisplayed()

        // A download that failed is no check of the saved pack, also when its own link was used.
        venue.load(SAVED_LINK, VenueImportOutcome.FetchFailed)
        compose.onNodeWithText("Saved on this device. Check the pack to continue.").assertIsDisplayed()

        venue.importer.answer = NotReady("expired")
        venue.click("venue-check-saved")
        assertEquals("Source: Pack file from saved.example", venue.said("venue-source"))
        // It has just been checked, and that did not let the operator continue.
        compose.onNodeWithText("Saved on this device. Check the pack to continue.").assertDoesNotExist()
    }

    @Test fun theEndOfTheScheduleIsLeftOutIfThePermitReachesIt() {
        val pack = venueTestPack()
        venue.show().load(
            answer = Ready(pack.copy(details = pack.details.copy(scheduleEndsAtUnixSeconds = 1_790_294_700))),
        )
        assertTrue(venue.exists("venue-permit-end") && !venue.exists("venue-schedule-end"))
    }

    @Test fun aRelayedAnnouncementNamesItsHops() {
        val pack = venueTestPack()
        venue.show().load(answer = Ready(pack.copy(details = pack.details.copy(relayHopCount = 2))))
        assertEquals("Delivery: Relayed · hop 2", venue.said("venue-delivery"))
    }

    @Test fun theWholeEventIdIsCopied() {
        venue.show().load()
        compose.onNodeWithTag("venue-event-id").assertContentDescriptionEquals("Copy event ID").performClick()
        val id = "0303030303030303030303030303030303030303030303030303030303030303"
        assertEquals(
            id, compose.onNodeWithTag("venue-event-id").fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertEquals(id, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun theBatteryFollowsTheSystem() {
        venue.show()
        for ((level, shown) in listOf(80 to "80%", 5 to "5%")) {
            context.sendStickyBroadcast(
                Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100),
            )
            compose.waitForIdle()
            assertEquals("Battery: $shown", venue.said("venue-battery"))
        }
    }

    @Test fun aLabelStandsBesideItsValueAtTheNormalSizeAndAboveItAtLargeSizes() {
        venue.show().load()
        for (row in listOf("venue-permit-end", "venue-remaining", "venue-digest", "venue-battery")) {
            val (label, value) = parts(row)
            assertTrue(label.right <= value.left, "$row: $label beside $value")
        }
        venue.fontScale = 2f
        compose.waitForIdle()
        for (row in listOf("venue-permit-end", "venue-remaining", "venue-bluetooth", "venue-registrar", "venue-battery")) {
            val (label, value) = parts(row)
            assertTrue(label.bottom <= value.top, "$row: $label above $value")
            assertEquals(label.left, value.left, "$row starts at one edge")
        }
    }

    @Test fun bothActionsStayReachableAtTheLargestSize() {
        venue.fontScale = 2f
        venue.show().broadcastWithPending()
        for (tag in listOf("venue-battery", "venue-event-name")) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("venue-use-new-pack").assertIsDisplayed()
            compose.onNodeWithTag("venue-stop").assertIsDisplayed()
        }
    }

    private fun parts(row: String) = listOf("$row-label", "$row-value").map {
        compose.onNodeWithTag(it, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    }
}
