package org.levarac.beid.venue

import org.levarac.barnard.BarnardEvent

/** Why nothing is going out. Android's counterpart of iOS's `VenueRadioFailure`. */
internal enum class VenueRadioFailure {
    CONTAINER_REJECTED,
    BLUETOOTH_UNAVAILABLE,
    ADVERTISE_FAILED,

    /** Android only: the runtime permission was missing when Barnard was asked to advertise. */
    PERMISSION_DENIED,
}

/** What the venue radio reports. Only a failure carries a cause, and it always does. */
internal sealed interface VenueRadioUpdate {
    data object Stopped : VenueRadioUpdate

    /** The permission request is open. No Barnard event means this. */
    data object WaitingForBluetooth : VenueRadioUpdate

    /** Barnard asked the system to advertise. The system has not confirmed it. */
    data object AdvertisingRequested : VenueRadioUpdate

    data class Failed(val failure: VenueRadioFailure) : VenueRadioUpdate
}

/** Null means that the event says nothing about this broadcast, so nothing may change. */
internal fun venueRadioUpdate(event: BarnardEvent): VenueRadioUpdate? = when (event) {
    is BarnardEvent.State -> when (event.state.reasonCode) {
        "advertise_start" -> VenueRadioUpdate.AdvertisingRequested
        "advertise_stop" -> VenueRadioUpdate.Stopped
        // "advertise_failed" arrives as an Error too. That one counts, so one failure stays one update.
        else -> null
    }
    is BarnardEvent.Constraint -> when (event.constraint.code) {
        "bluetooth_unavailable", "bluetooth_off", "advertise_unsupported" -> VenueRadioFailure.BLUETOOTH_UNAVAILABLE
        "permission_denied" -> VenueRadioFailure.PERMISSION_DENIED
        else -> null
    }?.let(VenueRadioUpdate::Failed)
    is BarnardEvent.Error -> when (event.error.code) {
        "advertise_failed" -> VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED)
        else -> null
    }
    else -> null
}
