package org.levarac.beid.venue

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.venue.VenueImportOutcome.NotReady
import org.levarac.beid.venue.VenueImportOutcome.Ready
import org.levarac.beid.venue.VenueImportOutcome.VerificationFailed
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the screen says about an answer depends on what the answer is about and on what it ended. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1600dp-mdpi")
class VenueScreenTextTest {
    @get:Rule val compose = createComposeRule()
    private val venue by lazy { VenueScreenHarness(compose) }
    @After fun close() = venue.close()

    private fun message() = venue.said("venue-message")
    private fun linkMessage() = venue.said("venue-link-message")

    private val refusals = mapOf(
        VenueImportOutcome.FetchFailed to "Pack unavailable. The pack could not be fetched.",
        VenueImportOutcome.LinkPackMismatch to
            "Pack rejected. The link and the pack do not agree. Ask the organizer for a current link.",
        VerificationFailed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS) to "Pack rejected. This pack could not be read.",
        VerificationFailed(VenueImportFailure.HANDOFF_MISMATCH) to
            "Pack rejected. The link and the pack do not agree. Ask the organizer for a current link.",
        VerificationFailed(VenueImportFailure.UNSUPPORTED_DEPLOYMENT) to
            "Pack rejected. This pack is for a network this app does not support.",
        VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE) to
            "Could not check pack. The event record could not be reached, so the pack was not checked.",
        VerificationFailed(VenueImportFailure.REGISTRY_SOURCE_MISMATCH) to
            "Pack rejected. This pack came from a different event record than the one this app is set up for.",
        VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING) to
            "Pack rejected. This event isn't in the event registration list.",
        VerificationFailed(VenueImportFailure.DEFINITION_REJECTED) to
            "Pack rejected. This pack's signature or event details did not check out.",
        VerificationFailed(VenueImportFailure.GATED_EVENT_UNSUPPORTED) to
            "Pack rejected. This event needs an entry code. Broadcasting those is not supported yet.",
        VerificationFailed(null) to "Could not check pack. The pack could not be verified.",
        NotReady("clockUnavailable") to
            "Cannot broadcast. This device needs a working clock to check when it can broadcast.",
        NotReady("notStarted") to "Cannot broadcast. This event has not started yet.",
        NotReady("notStarted", 1_790_294_500) to
            "Cannot broadcast. Broadcasting can start at Fri, 09/25, 12:01 AM UTC.",
        NotReady("expired") to "Lease ended. The pack has expired. Paste a current link.",
        NotReady("noCurrentEnvelope") to
            "No valid announcements. This pack has no announcement valid now. Paste a current link.",
        NotReady("envelopeRejected") to
            "Announcement rejected. This announcement's signature or event details did not check out. " +
            "Ask the organizer for a current link.",
        NotReady("staleDefinition") to
            "Cannot broadcast. This event has been updated. Ask the organizer for a current link.",
        NotReady("registryUnavailable") to
            "Cannot broadcast. The event record could not be reached, so it is unknown whether this may broadcast.",
        NotReady("a new code") to "Cannot broadcast. This pack cannot broadcast now. Ask the organizer for a current link.",
    )

    @Test fun everyAnswerToALinkIsSaidWithItsOwnReason() {
        assertEquals(
            VenueImportFailure.entries.toSet(),
            refusals.keys.mapNotNull { (it as? VerificationFailed)?.failure }.toSet(),
        )
        venue.show()
        for ((answer, said) in refusals) {
            venue.load(answer = answer)
            assertEquals(said, message(), "$answer")
            assertNull(linkMessage(), "$answer")
        }
        assertEquals(0, venue.radio.starts)
    }

    @Test fun aRefusedStartIsSaidInTheSameWords() {
        venue.show()
        for ((answer, said) in refusals) {
            venue.load()
            venue.importer.answer = answer
            venue.on { start() }
            assertEquals(said, message(), "$answer")
            assertEquals("Example Event", venue.said("venue-event-name"), "the pack stays loaded")
        }
    }

    @Test fun aLinkThatCannotBeUsedIsExplainedAtTheField() {
        venue.show()
        for ((answer, said) in mapOf(
            VenueImportOutcome.LinkUnreadable to
                "Not a venue link. That is not a venue link. Paste the whole link, including everything after the #.",
            VenueImportOutcome.BundleAddressMissing to
                "Link names no source. This link names an event but does not say where to get its pack.",
            VenueImportOutcome.BundleAddressUnsupported to
                "Source not supported. This link points somewhere this app cannot fetch from.",
        )) {
            venue.load(answer = answer)
            assertEquals(said, linkMessage())
            assertNull(message())
        }
    }

    /** Titles such as "Lease ended" would read like a problem of the broadcast. */
    @Test fun aRefusedNewLinkIsNoProblemOfTheRunningBroadcast() {
        venue.show().broadcast()
        for ((answer, said) in refusals) {
            venue.load(NEXT_LINK, answer)
            assertNull(message(), "$answer")
            assertEquals("New pack not loaded. " + said.substringAfter(". "), linkMessage(), "$answer")
            assertEquals("Asked to broadcast. Reception is unconfirmed.", venue.said("venue-bluetooth"))
            assertEquals(listOf("venue-stop"), venue.footer())
            assertTop("venue-bluetooth", above = "venue-link-message")
        }
        venue.load(NEXT_LINK, VenueImportOutcome.LinkUnreadable)
        assertEquals(
            "Not a venue link. That is not a venue link. Paste the whole link, including everything after the #.", linkMessage(),
        )
        assertEquals(0, venue.radio.stops)
    }

    @Test fun aRefusedNewLinkDoesNotReplaceTheReasonOfAnInterruption() {
        venue.show().broadcast().interrupt()
        val reason = message()
        venue.load(NEXT_LINK, NotReady("expired"))
        assertEquals(reason, message())
        assertEquals("New pack not loaded. The pack has expired. Paste a current link.", linkMessage())

        // The next check answers about the broadcast, and the link stays refused.
        venue.importer.answer = VenueScreenHarness.unreachable
        venue.passTo(1_790_294_730)
        assertEquals(reason, message())
        assertEquals("New pack not loaded. The pack has expired. Paste a current link.", linkMessage())
    }

    @Test fun aPendingPackThatIsRefusedAtItsStartIsNoProblemOfTheBroadcast() {
        venue.show().broadcastWithPending()
        venue.importer.answer = NotReady("staleDefinition")
        venue.click("venue-use-new-pack")
        assertNull(message())
        assertEquals(
            "New pack not loaded. This event has been updated. Ask the organizer for a current link.", linkMessage(),
        )
        assertFalse(venue.exists("venue-pending"))
        assertEquals("Example Event", venue.said("venue-event-name"))
        assertTrue(venue.state.isBroadcasting)
    }

    @Test fun anInterruptionSaysWhyAndWhatHappensNext() {
        val checks = "Broadcasting stopped. beid checks again every 30 seconds and continues when a check passes. " +
            "Keep this screen open."
        venue.show()
        for ((answer, said) in mapOf(
            VenueScreenHarness.unreachable to "The event record could not be reached. $checks",
            NotReady("registryUnavailable") to "The event record could not be reached. $checks",
            VerificationFailed(VenueImportFailure.REGISTRY_SOURCE_MISMATCH) to
                "This pack came from a different event record than the one this app is set up for. $checks",
            VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING) to
                "This event isn't in the event registration list. $checks",
            VerificationFailed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS) to
                "This pack could not be read. $checks",
            VerificationFailed(null) to "The pack could not be verified. $checks",
            NotReady("notStarted", 1_790_295_000) to "Broadcasting stopped. It continues by itself at " +
                "Fri, 09/25, 12:10 AM UTC. Keep this screen open.",
        )) {
            venue.broadcast().interrupt(answer)
            assertTrue(venue.state.isInterrupted, "precondition: $answer")
            assertEquals("Broadcast interrupted. $said", message(), "$answer")
            assertEquals(listOf("venue-check-again", "venue-stop"), venue.footer(), "$answer")
            assertEquals("Bluetooth stopped.", venue.said("venue-bluetooth"))
            assertFalse(venue.exists("venue-permit-end") || venue.exists("venue-remaining"))
            venue.on { stop() }
            venue.expiry.setClock(1_790_294_400)
        }
    }

    @Test fun anInterruptionWithoutAnAnswerNamesNoReasonThatIsNotKnown() {
        venue.show().broadcast()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.interrupt()
        // The answers are for another time than now, also that of the check that is repeated for it.
        venue.expiry.setClock(1_790_294_701)
        compose.runOnIdle { venue.importer.release(next = VenueImportStage.CHECKING) }
        venue.expiry.setClock(1_790_294_702)
        compose.runOnIdle { venue.importer.release() }
        compose.waitForIdle()
        assertEquals(listOf("venue-check-again", "venue-stop"), venue.footer(), "precondition")
        assertEquals(
            "Broadcast interrupted. The pack could not be verified. Broadcasting stopped. beid checks again every " +
                "30 seconds and continues when a check passes. Keep this screen open.",
            message(),
        )

        // A scanned link cuts the first check after a permit off.
        venue.on { stop() }
        venue.expiry.setClock(1_790_294_400)
        venue.broadcast()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.interrupt()
        venue.on { useLink(NEXT_LINK) }
        assertEquals(
            "Broadcast interrupted. Broadcasting stopped. beid checks again every 30 seconds and continues when a " +
                "check passes. Keep this screen open.",
            message(),
        )
    }

    /** TalkBack would otherwise announce every check, each 30 seconds. */
    @Test fun aRepeatedCheckOfAnInterruptionChangesNothingThatIsAnnounced() {
        venue.show().broadcast().interrupt()
        val reason = message()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.passTo(1_790_294_730)
        assertEquals(listOf("venue-progress", "venue-stop"), venue.footer(), "precondition: it checks")
        assertEquals(reason, message())
        assertFalse(venue.exists("venue-status"))
    }

    /** The first check follows each permit at once and mostly passes, so it is no problem yet. */
    @Test fun theFirstCheckAfterAPermitIsNoProblemYet() {
        venue.show().broadcast()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.interrupt()
        assertNull(message())
        assertEquals("Checking pack", venue.said("venue-status"))
        assertEquals("Example Event", venue.said("venue-event-name"))
    }

    @Test fun anAnswerThatEndsABroadcastSaysSo() {
        venue.show()
        for ((answer, said) in mapOf(
            VerificationFailed(VenueImportFailure.DEFINITION_REJECTED) to
                "Pack rejected. This pack's signature or event details did not check out.",
            VerificationFailed(VenueImportFailure.GATED_EVENT_UNSUPPORTED) to
                "Pack rejected. This event needs an entry code. Broadcasting those is not supported yet.",
            VerificationFailed(VenueImportFailure.UNSUPPORTED_DEPLOYMENT) to
                "Pack rejected. This pack is for a network this app does not support.",
            VerificationFailed(VenueImportFailure.HANDOFF_MISMATCH) to
                "Pack rejected. The link and the pack do not agree. Ask the organizer for a current link.",
            VenueImportOutcome.LinkPackMismatch to
                "Pack rejected. The link and the pack do not agree. Ask the organizer for a current link.",
            NotReady("expired") to "Lease ended. The lease ended. Broadcasting stopped. Load a current pack.",
            NotReady("noCurrentEnvelope") to
                "No valid announcements. No valid announcements remain. Broadcasting stopped. Load a current pack.",
            NotReady("envelopeRejected") to "Announcement rejected. This announcement's signature or event details " +
                "did not check out. Broadcasting stopped.",
            NotReady("staleDefinition") to
                "Cannot broadcast. This event has been updated. Ask the organizer for a current link.",
        )) {
            venue.broadcast().interrupt(answer)
            assertFalse(venue.state.isInterrupted, "precondition: $answer")
            assertEquals(said, message(), "$answer")
            assertEquals("Bluetooth stopped.", venue.said("venue-bluetooth"))
            assertFalse(venue.exists("venue-permit-end") || venue.exists("venue-remaining"))
            assertEquals(listOf("venue-check-saved"), venue.footer(), "$answer")
            compose.onNodeWithText("Check saved pack").assertIsDisplayed()

            // The same answer to a later check ends no broadcast.
            venue.click("venue-check-saved")
            assertEquals("check saved $VENUE_LINK", venue.importer.log.last())
            assertEquals(refusals[answer], message(), "$answer")
            venue.expiry.setClock(1_790_294_400)
        }
    }

    @Test fun anUnreachableRecordAtTheEndOfTheEventIsTheEndOfTheLease() {
        venue.show()
        for (answer in listOf(VenueScreenHarness.unreachable, VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING))) {
            venue.load(answer = Ready(venueTestPack().copy(validUntilUnixSeconds = 1_790_294_720))).on { start() }
            venue.interrupt(answer)
            assertTrue(venue.state.isInterrupted, "precondition: $answer")
            venue.passTo(1_790_294_721)
            assertFalse(venue.state.isInterrupted, "precondition: the event is over")
            assertEquals("Lease ended. The lease ended. Broadcasting stopped. Load a current pack.", message())
            assertEquals(listOf("venue-check-saved"), venue.footer(), "$answer")
            venue.expiry.setClock(1_790_294_400)
        }
    }

    @Test fun aFailedStartAndAnEndedBroadcastAreNotTheSame() {
        venue.show()
        val messages = mapOf(
            VenueRadioFailure.CONTAINER_REJECTED to "The radio refused this pack and nothing is going out.",
            VenueRadioFailure.BLUETOOTH_UNAVAILABLE to "Bluetooth is unavailable for this device.",
            VenueRadioFailure.ADVERTISE_FAILED to "Broadcasting could not start.",
            VenueRadioFailure.PERMISSION_DENIED to "Bluetooth permission is needed to broadcast.",
        )
        assertEquals(VenueRadioFailure.entries.toSet(), messages.keys)
        for ((failure, said) in messages) {
            venue.radio.startResult = false
            venue.radio.startFailure = failure
            venue.broadcast()
            assertEquals("Could not start broadcasting. $said", message())
            assertEquals("Bluetooth failed.", venue.said("venue-bluetooth"))

            venue.radio.startResult = true
            venue.broadcast().on { venue.radio.onEnded!!(failure) }
            assertEquals("Broadcast interrupted. $said", message())
            assertEquals("Radio stopped", venue.said("venue-status"))
        }
    }

    @Test fun aPendingPackIsNamedAndSaidNotToBeOnTheAir() {
        venue.show().broadcastWithPending()
        assertEquals("Next Event. New pack checked. It is not broadcasting yet.", venue.said("venue-pending"))
        assertEquals("Example Event", venue.said("venue-event-name"))
        venue.click("venue-stop")
        assertFalse(venue.exists("venue-pending"))
        assertEquals("Next Event", venue.said("venue-event-name"))
    }

    @Test fun theRemainingTimeCountsDownWithoutBeingAnnounced() {
        venue.show().broadcast()
        assertEquals("Time remaining: 5 min left", venue.said("venue-remaining"))
        for ((now, said) in listOf(
            1_790_294_401L to "Time remaining: 4 min, 59 sec left", 1_790_294_460L to "Time remaining: 4 min left",
            1_790_294_699L to "Time remaining: 1 sec left",
        )) {
            venue.passTo(now)
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(said, venue.said("venue-remaining"))
        }
        val row = compose.onNodeWithTag("venue-remaining").fetchSemanticsNode()
        assertNull(row.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test fun hoursAreNamedInTheRemainingTime() {
        venue.show().load(answer = Ready(venueTestPack().copy(stopAtUnixSeconds = 1_790_294_400 + 8_040)))
        assertEquals("Time remaining: 2 hr, 14 min left", venue.said("venue-remaining"))
    }

    @Test fun changesOfTheStateAreAnnounced() {
        venue.show(saved = true)
        assertAnnounced("venue-status")
        assertAnnounced("venue-bluetooth")
        venue.broadcast().interrupt()
        assertAnnounced("venue-message")
        venue.load(NEXT_LINK, NotReady("expired"))
        assertAnnounced("venue-link-message")
    }

    /** Android stops the broadcast when the screen is hidden, so the sentence of iOS is true here too. */
    @Test fun aBroadcastWarnsAboutLeavingTheScreen() {
        val warning = "Leaving this screen or locking this device interrupts broadcasting. Keeping the screen awake " +
            "uses more battery. Connect to power for long events."
        venue.show().load()
        compose.onNodeWithText(warning).assertDoesNotExist()
        venue.click("venue-start")
        compose.onNodeWithText(warning).assertIsDisplayed()
    }

    private fun assertAnnounced(tag: String) = assertEquals(
        LiveRegionMode.Polite,
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        tag,
    )

    private fun assertTop(tag: String, above: String) {
        val (upper, lower) = listOf(tag, above).map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        assertTrue(upper.bottom <= lower.top, "$tag $upper above $above $lower")
    }
}
