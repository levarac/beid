package org.levarac.parallax.venue

/** Whether a downloaded pack may be kept on the device. See [venuePackSaveRule]. */
public enum class VenuePackSaveRule {
    /** Save it, also in place of the saved one. */
    ALWAYS,

    /** Save it only where it replaces nothing. */
    IF_NONE_IS_SAVED,

    /** Do not save it. The saved one stays. */
    NEVER,
}

/**
 * Whether a downloaded pack may be saved after its check, and may replace the saved one (#1245).
 *
 * - A pack that passed is saved always: one that may be broadcast now, and one that is only too early
 *   (`notStarted`), because nothing but time is missing.
 * - A refused pack is saved never, so that one bad link cannot cost the operator a good pack. These
 *   codes refuse it: `expired`, `noCurrentEnvelope` (no time is left in it), `envelopeRejected` and
 *   `staleDefinition` from the check for a permit, every code of the identity check but
 *   `registry_unavailable`, and two that the apps find out themselves.
 * - A check that did not finish says nothing about the pack, so the pack is saved only if none is.
 *   These are `clockUnavailable`, `registryUnavailable`, `registry_unavailable`, a code that this
 *   version does not know, and no code. No code does not mean that the pack passed.
 * - While a broadcast is started, only a pack that may be broadcast now is saved. It is the one that
 *   can follow the pack on the air, whose saved copy no other may replace.
 *
 * The app keeps the file and writes it. It does not ask when nothing was downloaded.
 *
 * iOS does not call this function yet. It stores a pack that came from a link or a file whatever its
 * check says (#1245).
 *
 * @param canBroadcastNow whether the check gave a [VenueCurrentLeaseDecision.lease]. [code] then
 *   does not matter.
 * @param code why there is no lease: [VenueCurrentLeaseDecision.blockCode],
 *   [VenueBundleIdentityCheck.failureCode], or one of the two for which shared has no answer of its own:
 *   `malformed_or_out_of_bounds` when the bundle could not be decoded, and `gated_event_unsupported`
 *   when the event asks for a code to enter. Null when the reason is not known.
 * @param broadcastWasStarted whether the operator started a broadcast and has not stopped it. It
 *   stays true while the broadcast is interrupted.
 */
public fun venuePackSaveRule(
    canBroadcastNow: Boolean,
    code: String?,
    broadcastWasStarted: Boolean,
): VenuePackSaveRule = when {
    canBroadcastNow -> VenuePackSaveRule.ALWAYS
    broadcastWasStarted -> VenuePackSaveRule.NEVER
    else -> when (code) {
        "notStarted" -> VenuePackSaveRule.ALWAYS
        "expired", "noCurrentEnvelope", "envelopeRejected", "staleDefinition",
        "handoff_mismatch", "deployment_mismatch", "registry_source_mismatch",
        "definition_not_registered", "invalid_definition",
        "malformed_or_out_of_bounds", "gated_event_unsupported",
        -> VenuePackSaveRule.NEVER
        else -> VenuePackSaveRule.IF_NONE_IS_SAVED
    }
}
