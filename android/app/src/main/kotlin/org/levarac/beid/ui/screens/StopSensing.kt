package org.levarac.beid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.STATE_CONTENT_MAX_WIDTH
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/** Test tags of the Stop button, its question and the two screens after it, equal to the iOS identifiers where iOS has one. */
internal object StopSensingTestTags {
    const val BUTTON = "scan.stop-sensing"
    const val QUESTION = "scan.stop-confirm"
    const val QUESTION_STOP = "scan.stop-confirm.stop"
    const val QUESTION_CANCEL = "scan.stop-confirm.cancel"
    const val SAVED = "scan.sealed"
    const val SAVED_EXPLAINER = "scan.sealed.explainer"
    const val SAVED_DONE = "scan.sealed.done"
    const val NOT_SAVED_MESSAGE = "stop.outcome.message"
    const val NOT_SAVED_ACTION = "stop.outcome.action"
}

/**
 * The Stop button below the scrolling content (iOS `ScanFlowView.stopFooter`).
 * It is the bottom bar of a `Scaffold`, so it stays in view at every text size
 * and keeps clear of the system bars itself.
 */
@Composable
internal fun StopSensingBar(onStop: () -> Unit, dark: Boolean = false, onKeep: (() -> Unit)? = null) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(if (dark) BeidTheme.colors.actionPrimary else BeidTheme.colors.surfaceCanvas)
            .windowInsetsPadding(
                ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
        contentAlignment = Alignment.Center,
    ) {
        BeidPrimaryButton(
            text = stringResource(if (onKeep == null) R.string.sensing_stop_action else R.string.sensing_arrival_done),
            containerColor = if (dark) BeidTheme.colors.actionInverse else BeidTheme.colors.actionPrimary,
            contentColor = if (dark) BeidTheme.colors.labelOnActionInverse else BeidTheme.colors.labelOnActionPrimary,
            onClick = onKeep ?: onStop,
            modifier = Modifier
                .widthIn(max = STATE_CONTENT_MAX_WIDTH)
                .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.s)
                .testTag(if (onKeep == null) StopSensingTestTags.BUTTON else "scan.arrival.done"),
        )
    }
}

/**
 * "Stop sensing?" over the unchanged page. Back and a tap outside mean Cancel.
 * There is one way to stop, because the app cannot discard a Record.
 */
@Composable
internal fun StopSensingQuestion(confirmation: ScanStopConfirmation, onStop: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag(StopSensingTestTags.QUESTION),
        title = { Text(stringResource(R.string.sensing_stop_title)) },
        text = {
            Text(
                stringResource(
                    if (confirmation.hasRecord) {
                        R.string.sensing_stop_message_record
                    } else {
                        R.string.sensing_stop_message_no_record
                    },
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onStop, modifier = Modifier.testTag(StopSensingTestTags.QUESTION_STOP)) {
                Text(stringResource(R.string.sensing_stop_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag(StopSensingTestTags.QUESTION_CANCEL)) {
                Text(stringResource(R.string.sensing_stop_cancel))
            }
        },
    )
}
