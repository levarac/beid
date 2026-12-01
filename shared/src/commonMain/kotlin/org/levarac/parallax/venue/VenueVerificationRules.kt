package org.levarac.parallax.venue

import org.levarac.parallax.registry.EventJoinMode

/** Maps the declared join mode to the byte supplied to Barnard by the venue adapter. */
public fun venueBarnardJoinMode(mode: EventJoinMode?): Int? = when (mode) {
    EventJoinMode.OPEN -> 0
    EventJoinMode.GATED -> 1
    else -> null
}

/** Gated declarations get a dedicated import failure before the normal definition and schedule checks. */
public fun venueRejectsImport(classification: VenueDefinitionClassification): Boolean =
    classification == VenueDefinitionClassification.GATED_REQUIRES_EXTERNAL_HASH

/** A future event requires a nonnegative recheck instant. Other blocks carry only the reason. */
public fun venueServingRejectionIsValid(reason: String, recheckAtUnixSeconds: Long?): Boolean =
    if (reason == "notStarted") {
        recheckAtUnixSeconds != null && recheckAtUnixSeconds >= 0
    } else {
        recheckAtUnixSeconds == null
    }
