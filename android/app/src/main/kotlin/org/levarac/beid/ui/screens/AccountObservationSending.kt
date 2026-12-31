package org.levarac.beid.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.levarac.beid.R
import org.levarac.beid.sensing.ReportSending

/**
 * The Account rows for sending observations, and the dialog for a withdrawal
 * that the phone could not store. A build that cannot send has none of them.
 */
@Composable
internal fun AccountObservationSending(sending: ReportSending) {
    if (!sending.isEnabled) return
    val context = LocalContext.current
    val isAllowed = sending.choice.collectAsStateWithLifecycle().value.isAllowed
    val holdsEarlierObservations by sending.holdsEarlierObservations.collectAsStateWithLifecycle()
    var withdrawalFailed by rememberSaveable { mutableStateOf(false) }

    SendObservationsRow(
        allowed = isAllowed,
        onAllow = { sending.answer(allows = true) },
        onWithdraw = { withdrawalFailed = !sending.withdraw() },
        onOpenPrivacyPolicy = { openPrivacyPolicy(context) },
        holdsEarlierObservations = holdsEarlierObservations,
    )
    SendEarlierObservationsRow(
        sendingAllowed = isAllowed,
        holdsEarlierObservations = holdsEarlierObservations,
        onAgree = sending::allowEarlierObservations,
    )

    // Saved state also comes back after Android has ended the process. Sending
    // is then on again, and a dialog that says it is off would be wrong.
    LaunchedEffect(isAllowed) { if (isAllowed) withdrawalFailed = false }
    if (withdrawalFailed && !isAllowed) {
        WithdrawalFailedDialog(
            onTryAgain = { withdrawalFailed = !sending.withdraw() },
            onClose = { withdrawalFailed = false },
        )
    }
}

@Composable
private fun WithdrawalFailedDialog(onTryAgain: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.send_withdrawal_failed_title)) },
        text = { Text(stringResource(R.string.send_withdrawal_failed_message)) },
        confirmButton = {
            TextButton(onClick = onTryAgain) { Text(stringResource(R.string.send_withdrawal_failed_try_again)) }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.send_withdrawal_failed_close)) }
        },
    )
}
