package org.levarac.beid.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import org.levarac.beid.R
import org.levarac.beid.sensing.BluetoothUnavailableReason
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.ui.designsystem.BeidTextControl
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Why a join was refused (iOS `SensingCantJoinView`). The heading is
 * [eventName], the verified name of the event, or "Can't join" without one;
 * a code is never shown. The code entry stands at the bottom of the page, or
 * below the text where that is longer. It is missing where another code would
 * not help: a missing permission and Bluetooth that is off offer their Settings
 * instead, and a phone that cannot take part has nothing to press.
 */
@Composable
internal fun CantJoinScreen(
    sessionState: EventJoinUiState,
    eventName: String?,
    onOpenSettings: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenEventCodeEntry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = sessionState.refusalTitle() ?: return
    val openSettings = when (sessionState) {
        EventJoinUiState.PermissionDenied -> onOpenSettings
        EventJoinUiState.BluetoothUnavailable(BluetoothUnavailableReason.TURNED_OFF) -> onOpenBluetoothSettings
        else -> null
    }
    val colors = BeidTheme.colors
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .fillMaxWidth()
                .heightIn(min = maxHeight)
                .padding(horizontal = BeidSpacing.pageMargin)
                .padding(top = BeidSpacing.s, bottom = BeidSpacing.l),
        ) {
            Column {
                NowStyledText(
                    text = eventName ?: stringResource(R.string.sensing_details_cannot_join_title),
                    style = BeidFont.Library.display46,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                NowStyledText(
                    text = stringResource(R.string.sensing_details_cannot_join_why),
                    style = BeidFont.Library.labelMono10,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = BeidSpacing.l),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
                    modifier = Modifier
                        .padding(top = BeidSpacing.s)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                ) {
                    NowStyledText(stringResource(title), BeidFont.Library.title19, colors.textPrimary)
                    NowStyledText(eventJoinStatusText(sessionState).orEmpty(), BeidFont.Library.body15, colors.textSecondary)
                }
                if (openSettings != null) OpenSettingsButton(openSettings, Modifier.padding(top = BeidSpacing.l))
            }
            if (sessionState is EventJoinUiState.JoinFailed || sessionState is EventJoinUiState.OwnerKeyUnavailable) {
                BeidTextControl(
                    text = stringResource(R.string.sensing_details_cannot_join_enter_code),
                    onClick = onOpenEventCodeEntry,
                    modifier = Modifier.padding(top = BeidSpacing.xl).fillMaxWidth(),
                )
            }
        }
    }
}

/** At rest because the last join was refused, and not because there was none. */
internal fun EventJoinUiState.isRefusedJoin(): Boolean = refusalTitle() != null

/** Null in every state that is not a refusal. */
@StringRes
private fun EventJoinUiState.refusalTitle(): Int? = when (this) {
    EventJoinUiState.Idle, EventJoinUiState.RequestingPermission, EventJoinUiState.VerifyingRegistry,
    is EventJoinUiState.Sensing,
    -> null
    EventJoinUiState.PermissionDenied -> R.string.bluetooth_denied_title
    is EventJoinUiState.BluetoothUnavailable -> when (reason) {
        BluetoothUnavailableReason.TURNED_OFF -> R.string.bluetooth_off_title
        BluetoothUnavailableReason.NOT_SUPPORTED -> R.string.event_join_phone_unsuitable_title
    }
    is EventJoinUiState.OwnerKeyUnavailable -> R.string.sensing_details_cannot_join_key_title
    is EventJoinUiState.JoinFailed -> when (reason) {
        EventJoinFailureReason.NETWORK_REQUIRED -> R.string.sensing_details_cannot_join_network_title
        EventJoinFailureReason.EVENT_NOT_FOUND -> R.string.sensing_details_cannot_join_not_found_title
        EventJoinFailureReason.CODE_MISMATCH -> R.string.sensing_details_cannot_join_mismatch_title
        EventJoinFailureReason.EVENT_NOT_ACTIVE -> R.string.sensing_details_cannot_join_not_active_title
        EventJoinFailureReason.VERIFICATION_FAILED, EventJoinFailureReason.UNKNOWN ->
            R.string.sensing_details_cannot_join_unverified_title
    }
}
