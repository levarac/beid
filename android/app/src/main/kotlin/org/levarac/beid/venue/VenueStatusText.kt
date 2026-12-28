package org.levarac.beid.venue

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.levarac.beid.R
import org.levarac.parallax.venue.VenuePackSaveRule

/** What stands below the content, above Stop if there is something to [stop][canStop]. */
internal enum class VenueMainAction {
    /** Scan or paste. Nothing stands below the content, and the link field is open. */
    NEW_LINK,
    WAIT,
    CHECK_SAVED,
    CHECK_SAVED_AGAIN,
    START,

    /** Does now what the next planned check of an interrupted broadcast would do. */
    CHECK_INTERRUPTED,

    /** Also after the broadcast has ended for good while the new pack was waiting. */
    USE_NEW_PACK,
    ONLY_STOP,
}

/** Null while it is unknown whether there is a saved pack. */
internal val VenueUiState.mainAction: VenueMainAction?
    get() = when {
        isStarting || (isImporting && !isOnAir) -> VenueMainAction.WAIT
        pendingPack != null -> VenueMainAction.USE_NEW_PACK
        isInterrupted -> VenueMainAction.CHECK_INTERRUPTED
        isBroadcasting -> VenueMainAction.ONLY_STOP
        pack != null && refusal == null -> VenueMainAction.START
        savedPack?.hasPack == true ->
            if (canCheckSavedPackAgain) VenueMainAction.CHECK_SAVED_AGAIN else VenueMainAction.CHECK_SAVED
        pack != null -> VenueMainAction.START
        savedPack == null -> null
        else -> VenueMainAction.NEW_LINK
    }

/** A Start or a broadcast is under way, also an interrupted one. */
internal val VenueUiState.canStop: Boolean get() = isStarting || isOnAir

/** The last check of the saved pack did not finish, or its event has not started yet. */
private val VenueUiState.canCheckSavedPackAgain: Boolean
    get() {
        val rule = refusalOfSavedPack?.outcome?.saveRule(broadcastWasStarted = false)
        return rule != null && rule != VenuePackSaveRule.NEVER
    }

/** A link that brought no pack was not a check of the saved one, also if both have the same link. */
internal val VenueUiState.refusalOfSavedPack: VenueRefusal?
    get() = refusal?.takeIf { it.link == savedPackLink && it.outcome != VenueImportOutcome.FetchFailed }

internal val VenueUiState.isOnAir: Boolean get() = isBroadcasting || isInterrupted

/** An answer to a link is on its way, and it does not concern the pack that is loaded or on the air. */
internal val VenueUiState.isLoadingAPack: Boolean get() = isImporting && !isStarting

/** The loaded pack may be broadcast in the second [now], as far as its last check can tell. */
internal fun VenueUiState.hasPermit(now: Long): Boolean =
    (isChecked || isBroadcasting) && pack?.coversSecond(now) == true

/** The state in a few words, or null where a problem or the Bluetooth row says it already. */
@StringRes
internal fun VenueUiState.label(hasPermit: Boolean): Int? = when {
    isBroadcasting -> null
    isStarting && !(isInterrupted && isImporting) -> R.string.venue_status_starting
    // Shown only for the first check after a permit. Later the reason of the interruption stays.
    isInterrupted -> R.string.venue_status_checking.takeIf { isStarting && refusal == null }
    isImporting -> importStage.label()
    radioProblem != null -> R.string.venue_status_radio_stopped
    refusal != null && !refusal.outcome.isAboutTheLink -> null
    pack != null -> if (hasPermit) R.string.venue_status_ready else R.string.venue_status_idle
    savedPack?.hasPack == true -> R.string.venue_status_unchecked
    else -> R.string.venue_status_idle
}

/** What the progress below the content says. */
@StringRes
internal fun VenueUiState.progressLabel(): Int = when {
    !isStarting -> importStage.label()
    isInterrupted && isImporting -> R.string.venue_status_checking
    else -> R.string.venue_status_starting
}

@StringRes
internal fun VenueImportStage.label(): Int = when (this) {
    VenueImportStage.GETTING -> R.string.venue_status_getting
    VenueImportStage.CHECKING -> R.string.venue_status_checking
}

internal class VenueProblem(@param:StringRes val title: Int, val message: String)

/** Why the loaded pack, or the saved one, is not on the air. A new link's problem is [linkProblem]. */
@Composable
internal fun VenueUiState.problem(): VenueProblem? = when {
    radioProblem != null -> VenueProblem(
        if (radioProblem.wasBroadcasting) R.string.venue_interrupted_title else R.string.venue_start_failed_title,
        stringResource(radioProblem.failure.message()),
    )
    isInterrupted -> when {
        refusal != null -> VenueProblem(R.string.venue_interrupted_title, interruption(refusal.outcome))
        isStarting -> null
        // Another link cut the check off.
        else -> VenueProblem(R.string.venue_interrupted_title, stringResource(R.string.venue_interrupted))
    }
    isBroadcasting || isImporting || isStarting || refusal == null || refusal.outcome.isAboutTheLink -> null
    else -> VenueProblem(
        refusal.outcome.title(),
        (if (refusal.endedBroadcast) refusal.outcome.endedMessage() else null)?.let { stringResource(it) }
            ?: refusal.outcome.message(),
    )
}

/**
 * Why the link that was entered last brought no new pack. While another pack is loaded or on the air,
 * the title says that this is about the new one: "Lease ended" would read like the end of the broadcast.
 */
@Composable
internal fun VenueUiState.linkProblem(): VenueProblem? {
    val outcome = newPackRefusal?.outcome ?: refusal?.outcome?.takeIf { it.isAboutTheLink } ?: return null
    if (isLoadingAPack) return null
    return VenueProblem(
        if (outcome.isAboutTheLink) outcome.title() else R.string.venue_new_pack_refused_title, outcome.message(),
    )
}

/** Nothing was fetched, because the link itself cannot be used. */
internal val VenueImportOutcome.isAboutTheLink: Boolean
    get() = this == VenueImportOutcome.LinkUnreadable || this == VenueImportOutcome.BundleAddressMissing ||
        this == VenueImportOutcome.BundleAddressUnsupported

@Composable
private fun interruption(outcome: VenueImportOutcome): String {
    val recheckAt = (outcome as? VenueImportOutcome.NotReady)?.takeIf { it.reason == "notStarted" }?.recheckAtUnixSeconds
    return when {
        recheckAt != null -> stringResource(R.string.venue_interrupted_until, venueTime(recheckAt))
        (outcome as? VenueImportOutcome.NotReady)?.reason == "registryUnavailable" ||
            outcome == VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE) ->
            stringResource(R.string.venue_interrupted_registry)
        else -> stringResource(R.string.venue_interrupted_reason, outcome.message())
    }
}

@StringRes
private fun VenueImportOutcome.title(): Int = when (this) {
    VenueImportOutcome.LinkUnreadable -> R.string.venue_link_unreadable_title
    VenueImportOutcome.BundleAddressMissing -> R.string.venue_address_missing_title
    VenueImportOutcome.BundleAddressUnsupported -> R.string.venue_address_unsupported_title
    VenueImportOutcome.FetchFailed -> R.string.venue_fetch_failed_title
    VenueImportOutcome.LinkPackMismatch -> R.string.venue_rejected_title
    is VenueImportOutcome.VerificationFailed ->
        if (saveRule(broadcastWasStarted = false) == VenuePackSaveRule.NEVER) {
            R.string.venue_rejected_title
        } else {
            R.string.venue_not_checked_title
        }
    is VenueImportOutcome.NotReady -> when (reason) {
        "expired" -> R.string.venue_expired_title
        "noCurrentEnvelope" -> R.string.venue_no_envelope_title
        "envelopeRejected" -> R.string.venue_envelope_rejected_title
        else -> R.string.venue_blocked_title
    }
    is VenueImportOutcome.Ready -> R.string.venue_status_ready
}

@Composable
private fun VenueImportOutcome.message(): String {
    val recheckAt = (this as? VenueImportOutcome.NotReady)?.takeIf { it.reason == "notStarted" }?.recheckAtUnixSeconds
    return if (recheckAt == null) stringResource(reasonText()) else stringResource(R.string.venue_starts_at, venueTime(recheckAt))
}

@StringRes
private fun VenueImportOutcome.reasonText(): Int = when (this) {
    VenueImportOutcome.LinkUnreadable -> R.string.venue_link_unreadable
    VenueImportOutcome.BundleAddressMissing -> R.string.venue_address_missing
    VenueImportOutcome.BundleAddressUnsupported -> R.string.venue_address_unsupported
    VenueImportOutcome.FetchFailed -> R.string.venue_fetch_failed
    VenueImportOutcome.LinkPackMismatch -> R.string.venue_link_pack_mismatch
    is VenueImportOutcome.VerificationFailed -> when (failure) {
        null -> R.string.venue_verification_failed
        VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS -> R.string.venue_import_malformed
        VenueImportFailure.HANDOFF_MISMATCH -> R.string.venue_link_pack_mismatch
        VenueImportFailure.UNSUPPORTED_DEPLOYMENT -> R.string.venue_import_deployment
        VenueImportFailure.REGISTRY_UNAVAILABLE -> R.string.venue_import_registry_unavailable
        VenueImportFailure.REGISTRY_SOURCE_MISMATCH -> R.string.venue_import_registry_mismatch
        VenueImportFailure.ANCHORED_RECORD_MISSING -> R.string.venue_import_unregistered
        VenueImportFailure.DEFINITION_REJECTED -> R.string.venue_import_rejected
        VenueImportFailure.GATED_EVENT_UNSUPPORTED -> R.string.venue_import_gated
    }
    is VenueImportOutcome.NotReady -> when (reason) {
        "notStarted" -> R.string.venue_not_started
        "expired" -> R.string.venue_expired
        "noCurrentEnvelope" -> R.string.venue_no_envelope
        "envelopeRejected" -> R.string.venue_envelope_rejected
        "staleDefinition" -> R.string.venue_stale_definition
        "clockUnavailable" -> R.string.venue_clock_unavailable
        "registryUnavailable" -> R.string.venue_registry_unavailable
        else -> R.string.venue_cannot_broadcast
    }
    is VenueImportOutcome.Ready -> R.string.venue_status_ready
}

/** The words for an answer that ended a broadcast, where iOS has other ones for that. */
@StringRes
private fun VenueImportOutcome.endedMessage(): Int? = when ((this as? VenueImportOutcome.NotReady)?.reason) {
    "expired" -> R.string.venue_expired_ended
    "noCurrentEnvelope" -> R.string.venue_no_envelope_ended
    "envelopeRejected" -> R.string.venue_envelope_rejected_ended
    else -> null
}

@StringRes
private fun VenueRadioFailure.message(): Int = when (this) {
    VenueRadioFailure.CONTAINER_REJECTED -> R.string.venue_container_rejected
    VenueRadioFailure.BLUETOOTH_UNAVAILABLE -> R.string.venue_bluetooth_unavailable
    VenueRadioFailure.ADVERTISE_FAILED -> R.string.venue_advertise_failed
    VenueRadioFailure.PERMISSION_DENIED -> R.string.venue_bluetooth_permission
}

/** Such as "2 hr, 14 min left". Units that are zero are left out, as on iOS. */
@Composable
internal fun venueTimeLeft(seconds: Long): String {
    val parts = listOf(
        Measure(seconds / 3_600, MeasureUnit.HOUR), Measure(seconds / 60 % 60, MeasureUnit.MINUTE),
        Measure(seconds % 60, MeasureUnit.SECOND),
    ).filter { it.number.toLong() > 0 }
    val duration = MeasureFormat.getInstance(LocalConfiguration.current.locales[0], MeasureFormat.FormatWidth.SHORT)
        .formatMeasures(*parts.toTypedArray())
    return stringResource(R.string.venue_time_left, duration)
}

/** Weekday, date, time and time zone, because an event can be in another zone than its pack was made in. */
@Composable
internal fun venueTime(unixSeconds: Long): String = formattedTime(unixSeconds, "EEEMMdd", "z")

@Composable
internal fun venueSavedTime(epochMillis: Long): String = formattedTime(Math.floorDiv(epochMillis, 1_000L), "yMMMd", "")

/** Takes the order from the language and the 12 or 24 hours from the device's setting. */
@Composable
private fun formattedTime(unixSeconds: Long, date: String, zone: String): String {
    val locale = LocalConfiguration.current.locales[0]
    val hours = if (DateFormat.is24HourFormat(LocalContext.current)) "Hmm" else "hmm"
    val pattern = DateFormat.getBestDateTimePattern(locale, date + hours + zone)
    return DateTimeFormatter.ofPattern(pattern, locale).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochSecond(unixSeconds))
}
