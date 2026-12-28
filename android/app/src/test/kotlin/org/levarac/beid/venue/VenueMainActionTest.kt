package org.levarac.beid.venue

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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

/** What stands below the content in each state, whether it works, and when a pack may be called ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1600dp-mdpi")
class VenueMainActionTest {
    @get:Rule val compose = createComposeRule()
    private val venue by lazy { VenueScreenHarness(compose) }
    @After fun close() = venue.close()

    private fun assertFooter(vararg tags: String, message: String? = null) =
        assertEquals(tags.toList(), venue.footer(), message)

    private fun assertLinkFieldIsOpen(isOpen: Boolean, message: String? = null) =
        assertEquals(isOpen, venue.exists("venue-link"), message)

    @Test fun anImportWithNothingOnTheAirShowsOnlyItsProgress() {
        venue.show()
        for ((stage, label) in mapOf(
            VenueImportStage.GETTING to "Getting pack", VenueImportStage.CHECKING to "Checking pack",
        )) {
            venue.importer.hold = stage
            venue.load()
            assertFooter("venue-progress", message = label)
            compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals(label)
        }
    }

    @Test fun aCheckOfTheSavedPackShowsOnlyItsProgress() {
        venue.show(saved = true)
        venue.importer.hold = VenueImportStage.CHECKING
        venue.click("venue-check-saved")
        assertFooter("venue-progress")
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Checking pack")
    }

    @Test fun aStartUnderWayCanBeStopped() {
        venue.show().load()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.click("venue-start")
        assertFooter("venue-progress", "venue-stop")
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Starting broadcast")

        venue.click("venue-stop")
        assertFooter("venue-start")
        assertEquals("Not broadcasting", venue.said("venue-status"))
        venue.importer.release()
        compose.waitForIdle()
        assertEquals(0, venue.radio.starts)
    }

    @Test fun anOpenPermissionRequestCanBeStopped() {
        venue.radio.deferPermission = true
        venue.show().broadcast()
        assertFooter("venue-progress", "venue-stop")
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Starting broadcast")
        assertEquals("Waiting for Bluetooth.", venue.said("venue-bluetooth"))
    }

    @Test fun aCheckOfAnInterruptedBroadcastCanBeStopped() {
        venue.show().broadcast()
        venue.importer.hold = VenueImportStage.CHECKING
        venue.interrupt()
        assertFooter("venue-progress", "venue-stop")
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Checking pack")
    }

    @Test fun aBroadcastCanOnlyBeStopped() {
        venue.show().broadcast()
        assertFooter("venue-stop")
        compose.onNodeWithText("Refresh pack").assertDoesNotExist()
        compose.onNodeWithText("Stop broadcasting").assertIsDisplayed()
    }

    @Test fun anInterruptedBroadcastCanBeCheckedAtOnceOrStopped() {
        venue.show().broadcast().interrupt()
        assertFooter("venue-check-again", "venue-stop")
        compose.onNodeWithText("Check again").assertIsDisplayed()
        venue.importer.answer = Ready(venueTestPack().copy(stopAtUnixSeconds = 1_790_295_000))

        venue.click("venue-check-again")

        assertEquals("recheck $VENUE_LINK", venue.importer.log.last())
        assertTrue(venue.state.isBroadcasting)
        assertFooter("venue-stop")
    }

    @Test fun aPendingPackCanBeUsedInPlaceOfTheOneOnTheAir() {
        venue.show().broadcastWithPending()
        assertFooter("venue-use-new-pack", "venue-stop")
        compose.onNodeWithText("Use new pack").assertIsDisplayed()

        venue.click("venue-use-new-pack")

        assertEquals(listOf<Byte>(3, 4), venue.radio.containers.map { it.single() })
        assertFooter("venue-stop")
        assertEquals("Next Event", venue.said("venue-event-name"))
    }

    @Test fun aPendingPackCanBeUsedInAnInterruption() {
        venue.show().broadcastWithPending().interrupt()
        assertFooter("venue-use-new-pack", "venue-stop")
        venue.importer.answer = Ready(nextVenuePack().copy(stopAtUnixSeconds = 1_790_295_000))
        venue.click("venue-use-new-pack")
        assertEquals("Next Event", venue.said("venue-event-name"))
        assertTrue(venue.state.isBroadcasting)
    }

    /** The checks have ended for good, so there is nothing that Stop could end. */
    @Test fun aPendingPackCanBeUsedWithoutStopAfterTheEventOnTheAirHasEnded() {
        venue.show().broadcastWithPending().interrupt(NotReady("expired"))
        assertFalse(venue.state.isInterrupted, "precondition")
        assertFooter("venue-use-new-pack")
        assertEquals("Lease ended. The lease ended. Broadcasting stopped. Load a current pack.", venue.said("venue-message"))
        assertEquals("Next Event. New pack checked. It is not broadcasting yet.", venue.said("venue-pending"))

        venue.importer.answer = Ready(nextVenuePack().copy(stopAtUnixSeconds = 1_790_295_000))
        venue.click("venue-use-new-pack")

        assertEquals(listOf<Byte>(3, 4), venue.radio.containers.map { it.single() })
        assertEquals("Next Event", venue.said("venue-event-name"))
        assertFooter("venue-stop")
    }

    @Test fun aPendingPackCanBeUsedWithoutStopAfterThePermissionWasRefusedInAnInterruption() {
        venue.show().broadcastWithPending().interrupt()
        venue.importer.answer = Ready(nextVenuePack().copy(stopAtUnixSeconds = 1_790_295_000))
        venue.radio.deferPermission = true
        venue.click("venue-use-new-pack")
        assertFooter("venue-progress", "venue-stop")

        venue.on { venue.radio.permission!!(false) }

        assertFooter("venue-use-new-pack")
        assertEquals("Broadcast interrupted. Bluetooth permission is needed to broadcast.", venue.said("venue-message"))
        assertEquals("Next Event. New pack checked. It is not broadcasting yet.", venue.said("venue-pending"))
    }

    @Test fun anImportAfterTheBroadcastHasEndedShowsOnlyItsProgressAlsoWithAPendingPack() {
        venue.show().broadcastWithPending().interrupt(NotReady("expired"))
        venue.importer.hold = VenueImportStage.GETTING
        venue.on { useLink(VENUE_LINK) }
        assertFooter("venue-progress")
        compose.onNodeWithTag("venue-progress").assertContentDescriptionEquals("Getting pack")
    }

    /** The controller ignores a Start while it imports a link, so the button must not look as if it worked. */
    @Test fun aPendingPackWaitsWhileAThirdLinkIsImported() {
        venue.show().broadcastWithPending()
        venue.importer.hold = VenueImportStage.GETTING
        venue.on { useLink(VENUE_LINK) }
        assertFooter("venue-use-new-pack", "venue-stop")
        compose.onNodeWithTag("venue-use-new-pack").assertIsNotEnabled()
        compose.onNodeWithTag("venue-stop").assertIsEnabled()
        assertEquals("Getting pack", venue.said("venue-link-progress"))
    }

    @Test fun aLoadedPackCanBeStartedAlsoAfterStopAndAfterAFailedRadio() {
        venue.show().load()
        assertFooter("venue-start")
        compose.onNodeWithText("Start broadcasting").assertIsDisplayed()

        venue.click("venue-start").click("venue-stop")
        assertFooter("venue-start", message = "after Stop")

        venue.click("venue-start").on { venue.radio.onEnded!!(VenueRadioFailure.BLUETOOTH_UNAVAILABLE) }
        assertFooter("venue-start", message = "after a broadcast that the radio ended")

        venue.radio.startResult = false
        venue.click("venue-start")
        assertFooter("venue-start", message = "after a Start that the radio refused")

        venue.radio.startResult = true
        venue.click("venue-start")
        assertFooter("venue-stop")
    }

    @Test fun aSavedPackIsCheckedFirst() {
        venue.show(saved = true)
        assertFooter("venue-check-saved")
        compose.onNodeWithText("Check saved pack").assertIsDisplayed()
        assertLinkFieldIsOpen(false)
        assertEquals("Unchecked pack", venue.said("venue-status"))

        venue.click("venue-check-saved")

        assertFooter("venue-start")
        assertEquals("Ready to broadcast", venue.said("venue-status"))
        assertEquals(0, venue.radio.starts)
    }

    @Test fun aCheckOfTheSavedPackThatTimeCanChangeIsOfferedAgain() {
        venue.show(saved = true)
        val labels = mapOf(
            VenueScreenHarness.unreachable to "Check again",
            NotReady("registryUnavailable") to "Check again",
            NotReady("clockUnavailable") to "Check again",
            NotReady("notStarted", 1_790_294_500) to "Check again",
            VerificationFailed(null) to "Check again",
            NotReady("expired") to "Check saved pack",
            NotReady("staleDefinition") to "Check saved pack",
            VerificationFailed(VenueImportFailure.DEFINITION_REJECTED) to "Check saved pack",
            VenueImportOutcome.LinkUnreadable to "Check saved pack",
        )
        for ((answer, label) in labels) {
            venue.importer.answer = answer
            venue.click("venue-check-saved")
            assertFooter("venue-check-saved", message = "$answer")
            compose.onNodeWithText(label).assertIsDisplayed()
            assertLinkFieldIsOpen(true, "$answer")
        }
    }

    /** The answer was about the pasted link, and a check of the saved pack is another one. */
    @Test fun aLinkThatCouldNotBeCheckedDoesNotRenameTheCheckOfTheSavedPack() {
        venue.show(saved = true).load(answer = VenueScreenHarness.unreachable)
        assertFooter("venue-check-saved")
        compose.onNodeWithText("Check saved pack").assertIsDisplayed()
    }

    @Test fun aPastedPackThatIsTooEarlyIsSavedAndCanBeCheckedAgain() {
        venue.show().load(answer = NotReady("notStarted", 1_790_294_500))
        assertFooter("venue-check-saved")
        compose.onNodeWithText("Check again").assertIsDisplayed()
    }

    @Test fun withoutAnyPackTheLinkFieldIsOpenAndNothingStandsBelow() {
        venue.show()
        assertFooter()
        assertLinkFieldIsOpen(true)
        assertFalse(venue.exists("venue-show-link"), "a row that opens an open field")
        // Scan is a row in the content, above the last row, and it is there once.
        compose.onAllNodesWithText("Scan QR code").assertCountEquals(1)
        val scan = compose.onNodeWithTag("venue-scan").fetchSemanticsNode().boundsInRoot
        val battery = compose.onNodeWithTag("venue-battery").fetchSemanticsNode().boundsInRoot
        assertTrue(scan.bottom < battery.top, "Scan $scan above $battery")
    }

    @Test fun afterAFailedDownloadOrARefusedPackTheSavedOneCanBeCheckedAtOnce() {
        venue.show(saved = true)
        for (answer in listOf(VenueImportOutcome.FetchFailed, VenueImportOutcome.LinkPackMismatch, NotReady("expired"))) {
            venue.load(answer = answer)
            assertFooter("venue-check-saved", message = "$answer")
            compose.onNodeWithText("Check saved pack").assertIsDisplayed()
            assertLinkFieldIsOpen(true, "$answer")

            venue.importer.answer = Ready(venueTestPack())
            venue.click("venue-check-saved")

            assertEquals("check saved $SAVED_LINK", venue.importer.log.last())
            assertFooter("venue-start", message = "$answer")
            // Back to no loaded pack.
            venue.importer.answer = NotReady("expired")
            venue.on { checkSavedPack() }
            assertNull(venue.state.pack)
        }
    }

    @Test fun aRefusedStartLeadsToACheckAndIsNotReady() {
        venue.show().load()
        for ((answer, label) in mapOf(
            VenueScreenHarness.unreachable to "Check again", NotReady("expired") to "Check saved pack",
        )) {
            venue.importer.answer = answer
            venue.click("venue-start")
            assertFooter("venue-check-saved", message = "$answer")
            compose.onNodeWithText(label).assertIsDisplayed()
            compose.onNodeWithText("Ready to broadcast", ignoreCase = true).assertDoesNotExist()
            assertLinkFieldIsOpen(true, "$answer")

            venue.importer.answer = Ready(venueTestPack())
            venue.click("venue-check-saved")
            assertFooter("venue-start")
        }
    }

    @Test fun aRefusedStartWithoutASavedPackCanOnlyBeTriedAgain() {
        // The file is still being read, so no saved pack is known.
        venue.show(fileWork = VenueSavedPackTest.HeldFileWork()).load()
        venue.importer.answer = VenueScreenHarness.unreachable
        venue.click("venue-start")
        assertFooter("venue-start")
        compose.onNodeWithText("Ready to broadcast", ignoreCase = true).assertDoesNotExist()
    }

    /** The controller keeps the loaded pack, so Start stays, and the refusal stands at the link. */
    @Test fun aRefusedNewLinkLeavesTheLoadedPackReady() {
        venue.show().load().load(NEXT_LINK, NotReady("expired"))
        assertFooter("venue-start")
        assertEquals("Ready to broadcast", venue.said("venue-status"))
        assertNull(venue.said("venue-message"))
        assertEquals("New pack not loaded. The pack has expired. Paste a current link.", venue.said("venue-link-message"))
    }

    @Test fun onlyAPackThatPassedItsLastCheckIsReady() {
        venue.show().load()
        assertEquals("Ready to broadcast", venue.said("venue-status"))

        venue.click("venue-start").click("venue-stop")
        assertEquals("Not broadcasting", venue.said("venue-status"))
        assertFalse(venue.exists("venue-permit-end") || venue.exists("venue-remaining"))

        venue.load()
        assertEquals("Ready to broadcast", venue.said("venue-status"))
        venue.click("venue-start").on { venue.radio.onEnded!!(VenueRadioFailure.ADVERTISE_FAILED) }
        assertEquals("Radio stopped", venue.said("venue-status"))
    }

    /** Start asks for a new permit, so the pack stays, but the old one no longer makes it ready. */
    @Test fun aPackWhosePermitRanOutBeforeStartIsNoLongerReady() {
        venue.show().load().passTo(1_790_294_700)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("Not broadcasting", venue.said("venue-status"))
        assertFalse(venue.exists("venue-permit-end") || venue.exists("venue-remaining"))
        assertFooter("venue-start")
    }
}
