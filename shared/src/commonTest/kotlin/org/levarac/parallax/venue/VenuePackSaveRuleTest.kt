package org.levarac.parallax.venue

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Rules 1 to 3 of #1245 with the group of every code, and the stricter rule during a broadcast.
 * Rule 4, that the saved pack can be checked right after a failed download or check, is about the
 * screen and is tested in the app.
 */
class VenuePackSaveRuleTest {
    @Test
    fun rule1APackThatPassedReplacesTheSavedOneAlsoBeforeItsEventStarts() {
        assertEquals(VenuePackSaveRule.ALWAYS, rule(null, canBroadcastNow = true))
        assertEquals(VenuePackSaveRule.ALWAYS, rule("notStarted"))
    }

    @Test
    fun rule2ARefusedPackIsNeverSaved() {
        for (code in REFUSED) assertEquals(VenuePackSaveRule.NEVER, rule(code), code)
    }

    @Test
    fun rule3APackWhoseCheckDidNotFinishIsSavedOnlyIfNoneIs() {
        for (code in listOf("clockUnavailable", "registryUnavailable", "registry_unavailable")) {
            assertEquals(VenuePackSaveRule.IF_NONE_IS_SAVED, rule(code), code)
        }
    }

    /** A code that this version does not know says nothing about the pack, and neither does a missing one. */
    @Test
    fun rule3AnAnswerWithoutAKnownCodeIsNoPassAndNoRefusal() {
        for (code in listOf(null, "", "unknown", "somethingNew", "NotStarted", "Expired")) {
            assertEquals(VenuePackSaveRule.IF_NONE_IS_SAVED, rule(code), "$code")
        }
    }

    @Test
    fun duringABroadcastAPackThatCanBeBroadcastReplacesTheSavedOne() {
        assertEquals(VenuePackSaveRule.ALWAYS, rule(null, canBroadcastNow = true, broadcastWasStarted = true))
    }

    @Test
    fun duringABroadcastNoOtherPackIsSavedAlsoNotOneThatIsTooEarly() {
        val others = listOf("notStarted", "clockUnavailable", "registryUnavailable", "registry_unavailable", "somethingNew", null)
        for (code in REFUSED + others) {
            assertEquals(VenuePackSaveRule.NEVER, rule(code, broadcastWasStarted = true), "$code")
        }
    }

    /** The lease is the answer. A code beside it does not take it back. */
    @Test
    fun aLeaseCountsMoreThanACode() {
        for (started in listOf(true, false)) {
            assertEquals(VenuePackSaveRule.ALWAYS, rule("expired", canBroadcastNow = true, broadcastWasStarted = started))
        }
    }

    private fun rule(code: String?, canBroadcastNow: Boolean = false, broadcastWasStarted: Boolean = false) =
        venuePackSaveRule(canBroadcastNow, code, broadcastWasStarted)

    private companion object {
        val REFUSED = listOf(
            // The check for a permit.
            "expired", "noCurrentEnvelope", "envelopeRejected", "staleDefinition",
            // The identity check.
            "handoff_mismatch", "deployment_mismatch", "registry_source_mismatch",
            "definition_not_registered", "invalid_definition",
            // What the apps find out themselves.
            "malformed_or_out_of_bounds", "gated_event_unsupported",
        )
    }
}
