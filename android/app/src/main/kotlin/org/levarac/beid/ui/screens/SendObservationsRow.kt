package org.levarac.beid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import org.levarac.beid.R
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The Account switch for sending observations: iOS `ObservationSendingRow`.
 *
 * The switch shows [allowed] and nothing else. Turning it on opens the notice,
 * and only its "Allow sending" calls [onAllow]. "Not now" there calls nothing:
 * the permission was off before and stays off.
 */
@Composable
fun SendObservationsRow(
    allowed: Boolean,
    onAllow: () -> Unit,
    onWithdraw: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
    modifier: Modifier = Modifier,
    holdsEarlierObservations: Boolean = false,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val colors = BeidTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(SendObservationsTestTags.SWITCH)
            .toggleable(value = allowed, role = Role.Switch) { on -> if (on) asking = true else onWithdraw() }
            .heightIn(min = BeidSpacing.xxl),
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.send_observations_switch),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = allowed,
            // The whole row is the control.
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.actionPrimary,
                checkedThumbColor = colors.labelOnActionPrimary,
                uncheckedTrackColor = colors.surfaceTile,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedBorderColor = colors.textSecondary,
            ),
        )
    }
    if (asking) {
        SendObservationsDialog(
            joining = false,
            onAllow = {
                asking = false
                onAllow()
            },
            onNotNow = { asking = false },
            onOpenPrivacyPolicy = onOpenPrivacyPolicy,
            holdsEarlierObservations = holdsEarlierObservations,
        )
    }
}
