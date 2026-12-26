package org.levarac.beid.venue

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

/** The next step, as iOS's `VenueSignedServingView.PrimaryAction`. */
internal enum class VenuePrimaryAction {
    /** Scan or paste. The footer stays empty, and the paste field is open. */
    NEW_LINK,
    CHECK,
    CHECK_AGAIN,
    WAIT,

    /** Android only: a start that waits for the permission or for a new check, and can be stopped. */
    WAIT_FOR_START,
    START,
    STOP,
}

/** Null while it is unknown whether there is a saved pack. */
internal val VenueUiState.primaryAction: VenuePrimaryAction?
    get() {
        if (isStarting) return VenuePrimaryAction.WAIT_FOR_START
        return when (status) {
            VenueServingStatus.Idle, is VenueServingStatus.RadioRefused -> withSavedPack(VenuePrimaryAction.CHECK)
            VenueServingStatus.Acquiring, VenueServingStatus.Importing, VenueServingStatus.Evaluating ->
                VenuePrimaryAction.WAIT
            is VenueServingStatus.Ready -> VenuePrimaryAction.START
            is VenueServingStatus.Serving -> VenuePrimaryAction.STOP
            is VenueServingStatus.Blocked -> when (status.rejection.reason) {
                VenueServingBlock.REGISTRY_UNAVAILABLE,
                VenueServingBlock.CLOCK_UNAVAILABLE,
                VenueServingBlock.NOT_STARTED,
                -> withSavedPack(VenuePrimaryAction.CHECK_AGAIN)
                VenueServingBlock.EXPIRED,
                VenueServingBlock.NO_CURRENT_ENVELOPE,
                VenueServingBlock.ENVELOPE_REJECTED,
                VenueServingBlock.STALE_DEFINITION,
                -> VenuePrimaryAction.NEW_LINK
            }
            is VenueServingStatus.ImportRejected ->
                if (status.failure == VenueImportFailure.REGISTRY_UNAVAILABLE) {
                    withSavedPack(VenuePrimaryAction.CHECK_AGAIN)
                } else {
                    VenuePrimaryAction.NEW_LINK
                }
            VenueServingStatus.AcquisitionFailed -> VenuePrimaryAction.NEW_LINK
        }
    }

private fun VenueUiState.withSavedPack(action: VenuePrimaryAction): VenuePrimaryAction? = when {
    savedPack == null -> null
    savedPack.hasPack -> action
    else -> VenuePrimaryAction.NEW_LINK
}

/** The checked pack and the outcome of a start come before the ways to replace the pack. */
internal val VenueUiState.showsStatusFirst: Boolean
    get() = isStarting || status is VenueServingStatus.Ready || status is VenueServingStatus.Serving ||
        status is VenueServingStatus.RadioRefused

/** The permit that Start uses or that was given to the radio. */
internal val VenueUiState.permit: VenueServePermit?
    get() = when (status) {
        is VenueServingStatus.Ready -> status.permit
        is VenueServingStatus.Serving -> status.permit
        else -> null
    }

/** What the radio was last asked for or reported. */
internal val VenueUiState.radio: VenueRadioUpdate
    get() = when {
        status is VenueServingStatus.Serving -> VenueRadioUpdate.AdvertisingRequested
        status is VenueServingStatus.RadioRefused -> VenueRadioUpdate.Failed(status.failure)
        // A start leaves Ready only when the permission request has been answered.
        isStarting && status is VenueServingStatus.Ready -> VenueRadioUpdate.WaitingForBluetooth
        else -> VenueRadioUpdate.Stopped
    }

@StringRes
internal fun VenueUiState.label(): Int = if (isStarting) R.string.venue_status_starting else when (status) {
    VenueServingStatus.Idle ->
        if (savedPack?.hasPack == true) R.string.venue_status_unchecked else R.string.venue_status_idle
    VenueServingStatus.Acquiring -> R.string.venue_status_getting
    VenueServingStatus.Importing -> R.string.venue_status_checking
    VenueServingStatus.Evaluating -> R.string.venue_status_evaluating
    is VenueServingStatus.Ready -> R.string.venue_status_ready
    is VenueServingStatus.Serving -> R.string.venue_bluetooth_asked
    is VenueServingStatus.Blocked -> status.rejection.reason.title()
    is VenueServingStatus.ImportRejected -> status.failure.title()
    VenueServingStatus.AcquisitionFailed -> R.string.venue_fetch_failed_title
    is VenueServingStatus.RadioRefused -> R.string.venue_status_radio_stopped
}

internal class VenueProblem(@param:StringRes val title: Int, val message: String)

@Composable
internal fun VenueUiState.problem(): VenueProblem? = when (status) {
    VenueServingStatus.Acquiring, VenueServingStatus.Importing, VenueServingStatus.Evaluating,
    is VenueServingStatus.Ready, is VenueServingStatus.Serving,
    -> null
    VenueServingStatus.Idle ->
        if (wasInterrupted) problem(R.string.venue_interrupted_title, R.string.venue_interrupted) else null
    is VenueServingStatus.Blocked -> VenueProblem(status.rejection.reason.title(), status.rejection.message())
    is VenueServingStatus.ImportRejected -> problem(status.failure.title(), status.failure.message())
    VenueServingStatus.AcquisitionFailed -> problem(R.string.venue_fetch_failed_title, R.string.venue_fetch_failed)
    is VenueServingStatus.RadioRefused -> problem(
        if (wasInterrupted) R.string.venue_interrupted_title else R.string.venue_start_failed_title,
        status.failure.message(),
    )
}

@Composable
internal fun VenueLinkFailure.problem(): VenueProblem = when (this) {
    VenueLinkFailure.MALFORMED_LINK -> problem(R.string.venue_link_malformed_title, R.string.venue_link_malformed)
    VenueLinkFailure.MISSING_BUNDLE_URL -> problem(R.string.venue_link_no_source_title, R.string.venue_link_no_source)
    VenueLinkFailure.UNSUPPORTED_BUNDLE_URL ->
        problem(R.string.venue_link_unsupported_title, R.string.venue_link_unsupported)
}

@Composable
private fun problem(@StringRes title: Int, @StringRes message: Int) = VenueProblem(title, stringResource(message))

@StringRes
private fun VenueImportFailure.title(): Int =
    if (this == VenueImportFailure.REGISTRY_UNAVAILABLE) R.string.venue_not_checked_title else R.string.venue_rejected_title

@StringRes
private fun VenueImportFailure.message(): Int = when (this) {
    VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS -> R.string.venue_import_malformed
    VenueImportFailure.HANDOFF_MISMATCH -> R.string.venue_import_mismatch
    VenueImportFailure.UNSUPPORTED_DEPLOYMENT -> R.string.venue_import_deployment
    VenueImportFailure.REGISTRY_UNAVAILABLE -> R.string.venue_import_registry_unavailable
    VenueImportFailure.REGISTRY_SOURCE_MISMATCH -> R.string.venue_import_registry_mismatch
    VenueImportFailure.ANCHORED_RECORD_MISSING -> R.string.venue_import_unregistered
    VenueImportFailure.DEFINITION_REJECTED -> R.string.venue_import_rejected
    VenueImportFailure.GATED_EVENT_UNSUPPORTED -> R.string.venue_import_gated
}

@StringRes
private fun VenueServingBlock.title(): Int = when (this) {
    VenueServingBlock.EXPIRED -> R.string.venue_expired_title
    VenueServingBlock.NO_CURRENT_ENVELOPE -> R.string.venue_no_envelope_title
    VenueServingBlock.ENVELOPE_REJECTED -> R.string.venue_envelope_rejected_title
    VenueServingBlock.CLOCK_UNAVAILABLE,
    VenueServingBlock.NOT_STARTED,
    VenueServingBlock.STALE_DEFINITION,
    VenueServingBlock.REGISTRY_UNAVAILABLE,
    -> R.string.venue_blocked_title
}

@Composable
private fun VenueServingDecision.Blocked.message(): String = when (reason) {
    VenueServingBlock.CLOCK_UNAVAILABLE -> stringResource(R.string.venue_clock_unavailable)
    VenueServingBlock.NOT_STARTED -> recheckAtUnixSeconds
        ?.let { stringResource(R.string.venue_starts_at, venueTime(it)) }
        ?: stringResource(R.string.venue_not_started)
    VenueServingBlock.EXPIRED -> stringResource(R.string.venue_expired)
    VenueServingBlock.NO_CURRENT_ENVELOPE -> stringResource(R.string.venue_no_envelope)
    VenueServingBlock.ENVELOPE_REJECTED -> stringResource(R.string.venue_envelope_rejected)
    VenueServingBlock.STALE_DEFINITION -> stringResource(R.string.venue_stale_definition)
    VenueServingBlock.REGISTRY_UNAVAILABLE -> stringResource(R.string.venue_registry_unavailable)
}

@StringRes
private fun VenueRadioFailure.message(): Int = when (this) {
    VenueRadioFailure.CONTAINER_REJECTED -> R.string.venue_container_rejected
    VenueRadioFailure.BLUETOOTH_UNAVAILABLE -> R.string.venue_bluetooth_unavailable
    VenueRadioFailure.ADVERTISE_FAILED -> R.string.venue_advertise_failed
    VenueRadioFailure.PERMISSION_DENIED -> R.string.venue_bluetooth_permission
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
