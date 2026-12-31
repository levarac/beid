package org.levarac.beid.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The Account row below [SendObservationsRow] for observations that an earlier
 * version of the app saved under the promise to keep them on this device
 * (beid#1229). "Allow sending" leaves them out, so they have a question of
 * their own.
 *
 * It takes no space unless sending is allowed and there are such observations.
 * If one of the two ends while the question is open, the question closes too.
 * Only the button in the question calls [onAgree]. Every other way out calls
 * nothing, and the row stays until the caller says that nothing is left.
 */
@Composable
fun SendEarlierObservationsRow(
    sendingAllowed: Boolean,
    holdsEarlierObservations: Boolean,
    onAgree: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!sendingAllowed || !holdsEarlierObservations) return
    var asking by rememberSaveable { mutableStateOf(false) }
    BeidSecondaryButton(
        text = stringResource(R.string.send_earlier_observations_row),
        contentColor = BeidTheme.colors.textPrimary,
        borderColor = BeidTheme.colors.strokeHairline,
        onClick = { asking = true },
        modifier = modifier.heightIn(min = BeidSpacing.xxl).testTag(SendObservationsTestTags.EARLIER_ROW),
    )
    if (asking) {
        QuestionDialog {
            SendEarlierObservationsQuestion(
                onAgree = {
                    asking = false
                    onAgree()
                },
                onKeep = { asking = false },
            )
        }
    }
}

/** The question itself, for any container that fills the screen. It gives one answer, and Back is [onKeep]. */
@Composable
internal fun SendEarlierObservationsQuestion(onAgree: () -> Unit, onKeep: () -> Unit) {
    val answer = remember { SingleAnswer() }
    BackHandler { answer.give(onKeep) }
    QuestionPage(
        title = R.string.send_earlier_observations_title,
        accept = R.string.send_earlier_observations_agree,
        decline = R.string.send_earlier_observations_keep,
        onAccept = { answer.give(onAgree) },
        onDecline = { answer.give(onKeep) },
    ) {
        Paragraph(stringResource(R.string.send_earlier_observations_what))
        Paragraph(stringResource(R.string.send_earlier_observations_effect))
        Paragraph(stringResource(R.string.send_earlier_observations_acceptance))
    }
}
