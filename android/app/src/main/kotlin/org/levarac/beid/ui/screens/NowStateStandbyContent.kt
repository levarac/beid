package org.levarac.beid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.levarac.beid.R
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.shared.nowstate.NowCardRole
import org.levarac.beid.shared.nowstate.NowState
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.NowStateCard
import org.levarac.beid.ui.designsystem.NowStateCardSurface
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/** One nearby event as Now draws it. */
data class NowStateCandidate(
    /** The candidate's stable identity, and what a tap on Join reports. */
    val eventCodeHashHex: String,
    /** The announced name, or null when the event sent none. */
    val name: String?,
    val status: Status,
    /** Nearby beacons announce different names for this event, so [name] is not shown. */
    val hasNameConflict: Boolean = false,
    /** The registered period, for display only. Drawn when both ends are known. */
    val validFromEpochSeconds: Long? = null,
    val validUntilEpochSeconds: Long? = null,
) {
    /** Only [Joinable] enables Join. Every other value is a sentence that says why it is disabled. */
    enum class Status { Joinable, Checking, Retrying, NotRegistered, NoLongerAvailable }
}

/**
 * Now at rest (iOS `standbyContent`): [NowStateKind.LISTENING],
 * [NowStateKind.LISTENING_PAUSED], [NowStateKind.EVENT_NEARBY] and
 * [NowStateKind.NOT_FOUND_YET].
 *
 * [codeEntryStyle] is the shared choice of how the code entry looks. The small
 * control belongs to [NowStateKind.LISTENING] alone; the button comes with
 * [NowStateKind.NOT_FOUND_YET].
 *
 * [omitsEvents] says that the SDK dropped nearby events, never how many.
 * [howSensingWorks] is the slot for that link, which only the two listening
 * states show.
 */
@Composable
internal fun NowStateStandbyContent(
    state: NowState,
    elapsedSeconds: Long,
    codeEntryStyle: HomeStandbyCodeEntryStyle,
    candidates: List<NowStateCandidate>,
    omitsEvents: Boolean,
    onJoin: (String) -> Unit,
    onEnterCode: () -> Unit,
    modifier: Modifier = Modifier,
    bluetoothWarning: @Composable () -> Unit = {},
    howSensingWorks: @Composable () -> Unit = {},
) {
    NowStateColumn(modifier) {
        NowStateHeadline(state.kind)
        if (state.showsBluetoothWarning) bluetoothWarning()
        // The other roles are not a strip: a joinable event brings its own card below.
        if (state.card == NowCardRole.LISTENING || state.card == NowCardRole.NOT_FOUND_YET) {
            ListeningStrip(stillListening = state.card == NowCardRole.NOT_FOUND_YET, elapsedSeconds = elapsedSeconds)
        }
        when (state.kind) {
            NowStateKind.NOT_FOUND_YET -> {
                NowStateInstruction(
                    title = stringResource(R.string.now_state_enter_code_title),
                    body = stringResource(R.string.now_state_enter_code_body),
                )
                NowStatePrimaryButton(
                    text = stringResource(R.string.now_state_enter_code),
                    onClick = onEnterCode,
                    modifier = Modifier.testTag(NowScreenTestTags.ENTER_CODE),
                )
            }
            NowStateKind.EVENT_NEARBY -> NowStateTitle(stringResource(R.string.now_state_choose_event))
            NowStateKind.LISTENING_PAUSED ->
                NowStateTitle(stringResource(R.string.now_state_keep_open_head_to_venue))
            else -> {
                NowStateInstruction(
                    title = stringResource(R.string.now_state_keep_open_head_to_venue),
                    body = stringResource(R.string.now_state_listening_body),
                )
                if (codeEntryStyle == HomeStandbyCodeEntryStyle.COMPACT) {
                    val label = stringResource(R.string.now_state_enter_code)
                    NowTextControl(
                        label = label,
                        // Drawn in capitals, read as words.
                        accessibilityLabel = label,
                        onClick = onEnterCode,
                        modifier = Modifier.testTag(NowScreenTestTags.ENTER_CODE),
                    )
                }
            }
        }
        candidates.firstOrNull()?.let { CandidateCard(it, onJoin) }
        if (candidates.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                NowStyledText(
                    text = stringResource(R.string.now_state_also_nearby),
                    style = BeidFont.Library.labelMono10,
                    color = BeidTheme.colors.textSecondary,
                )
                candidates.drop(1).forEach { CandidateCard(it, onJoin) }
            }
        }
        if (omitsEvents) {
            SupportingText(
                stringResource(R.string.event_join_nearby_events_omitted),
                Modifier.testTag(EventJoinScreenTestTags.NEARBY_EVENTS_OMITTED),
            )
        }
        if (state.kind == NowStateKind.LISTENING || state.kind == NowStateKind.LISTENING_PAUSED) howSensingWorks()
    }
}

/** iOS `listeningStrip`: what the app is doing and for how long, in the listening or the amber card. */
@Composable
private fun ListeningStrip(stillListening: Boolean, elapsedSeconds: Long) {
    val card = if (stillListening) NowStateCard.NotFoundYet else NowStateCard.Listening
    val colors = BeidTheme.colors
    NowStateCardSurface(card, Modifier.fillMaxWidth()) {
        NowStateStatusAndTime(
            modifier = Modifier.padding(BeidSpacing.m),
            symbol = {
                NowStateSymbolMark(if (stillListening) NowStateSymbol.Search else NowStateSymbol.Listening)
            },
            status = {
                NowStyledText(
                    text = stringResource(
                        if (stillListening) R.string.now_state_still_listening else R.string.now_state_listening,
                    ),
                    style = BeidFont.Library.labelMono10,
                    color = card.style.foreground(colors),
                    modifier = Modifier.testTag(NowStateTestTags.STATUS),
                )
            },
            time = {
                NowStyledText(
                    text = formatElapsed(elapsedSeconds),
                    style = BeidFont.Library.labelMono10,
                    color = card.style.secondary(colors),
                    modifier = Modifier.testTag(NowStateTestTags.ELAPSED),
                )
            },
        )
    }
}

/** iOS `candidateCard`: one nearby event, joined only by its own button and never by a tap on the card. */
@Composable
private fun CandidateCard(candidate: NowStateCandidate, onJoin: (String) -> Unit) {
    val name = when {
        candidate.hasNameConflict -> stringResource(R.string.now_state_candidate_name_conflict)
        else -> candidate.name ?: stringResource(R.string.now_state_candidate_name_missing)
    }
    val period = candidate.period()
    val unavailable = candidate.status.sentence()
    val joinLabel = stringResource(R.string.now_state_join_accessibility, name)
    NowStateCardSurface(
        NowStateCard.FoundOrJoining,
        Modifier.fillMaxWidth().semantics { isTraversalGroup = true }
            .testTag(EventJoinScreenTestTags.nearbyEventCard(candidate.eventCodeHashHex)),
    ) {
        Column(Modifier.padding(BeidSpacing.l), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
            NowStateTitle(name)
            if (period != null) SupportingText(period)
            if (unavailable != null) SupportingText(unavailable)
            BeidPrimaryButton(
                text = stringResource(R.string.now_state_join),
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = { onJoin(candidate.eventCodeHashHex) },
                enabled = candidate.status == NowStateCandidate.Status.Joinable,
                modifier = Modifier
                    .semantics {
                        contentDescription = joinLabel
                        if (period != null) stateDescription = period
                    }
                    .testTag(EventJoinScreenTestTags.nearbyEventJoin(candidate.eventCodeHashHex)),
            )
        }
    }
}

@Composable
private fun SupportingText(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = BeidFont.Library.body13.textStyle, color = BeidTheme.colors.textSecondary)

/** iOS `registrationPeriod`: the start and the end, each as a date and a time in the device's zone. */
@Composable
private fun NowStateCandidate.period(): String? {
    if (validFromEpochSeconds == null || validUntilEpochSeconds == null) return null
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
    return stringResource(
        R.string.now_state_event_period,
        formatter.format(Instant.ofEpochSecond(validFromEpochSeconds)),
        formatter.format(Instant.ofEpochSecond(validUntilEpochSeconds)),
    )
}

/**
 * Why a candidate cannot be joined, or null when it can. The retrying and
 * not-registered sentences are Android's own (beid#584): iOS has no
 * counterpart, and folding them into "Checking" would make a permanent failure
 * look like a slow success again.
 */
@Composable
private fun NowStateCandidate.Status.sentence(): String? = when (this) {
    NowStateCandidate.Status.Joinable -> null
    NowStateCandidate.Status.Checking -> R.string.now_state_candidate_checking
    NowStateCandidate.Status.Retrying -> R.string.event_join_verification_retrying
    NowStateCandidate.Status.NotRegistered -> R.string.event_join_verification_not_registered
    NowStateCandidate.Status.NoLongerAvailable -> R.string.now_state_candidate_unavailable
}?.let { stringResource(it) }
