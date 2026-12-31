package org.levarac.beid.ui.screens

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import org.levarac.beid.R
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.shared.nowstate.NowCardRole
import org.levarac.beid.shared.nowstate.NowState
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.designsystem.BeidLiveSessionPanel
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.NowStateCard
import org.levarac.beid.ui.designsystem.NowStateCardStyle
import org.levarac.beid.ui.designsystem.NowStateCardSurface
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidRadius
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/*
 * The Now state views: the Compose form of iOS `NowHomeView`'s state summaries
 * (`ios/Beid/Views/CollectionHomeView.swift`, DESIGN.md "Now guidance
 * exception"). Each view draws one group of shared [NowStateKind]s from its
 * parameters alone: it reads no session, radio, store or clock. Which state Now
 * is in, and what that state shows, is shared's decision ([NowState]).
 *
 * A view is a plain column. Scrolling, page margins and the clock, unsent and
 * demo notices belong to the screen. The `bluetoothWarning` slot is where the
 * Bluetooth-off card goes; it is drawn only when the state asks for it.
 *
 * The standby views are in NowStateStandbyContent.kt and the shared pieces in
 * NowStateParts.kt.
 */

/** Compose test tags for the Now state views; not user-facing copy. */
object NowStateTestTags {
    const val STATUS = "now_state_status"
    const val ELAPSED = "now_state_elapsed"
    const val RECORD_CREATED = "now_state_record_created"

    /** [name] is `recent`, `total` or `elapsed`. */
    fun metric(name: String): String = "now_state_metric_$name"
}

/** The one headline of each state. Exhaustive, so a state added in shared needs its copy here. */
@StringRes
internal fun nowHeadline(kind: NowStateKind): Int = when (kind) {
    NowStateKind.LISTENING -> R.string.now_state_headline_listening
    NowStateKind.LISTENING_PAUSED -> R.string.now_state_headline_listening_paused
    NowStateKind.EVENT_NEARBY -> R.string.now_state_headline_event_nearby
    NowStateKind.NOT_FOUND_YET -> R.string.now_state_headline_not_found_yet
    NowStateKind.JOINING, NowStateKind.EVENT_FOUND -> R.string.now_state_headline_joining
    NowStateKind.RECORDING, NowStateKind.SENSING_CONTINUES -> R.string.now_state_headline_sensing
    NowStateKind.RECORDING_PAUSED, NowStateKind.SENSING_CONTINUES_PAUSED ->
        R.string.now_state_headline_sensing_paused
    NowStateKind.SIGNAL_LOST -> R.string.now_state_headline_signal_lost
    NowStateKind.STOPPED -> R.string.now_state_headline_stopped
    NowStateKind.SAVED -> R.string.now_state_headline_saved
}

/** The card treatment of each role shared gives a state. */
internal fun NowCardRole.toNowStateCard(): NowStateCard = when (this) {
    NowCardRole.LISTENING -> NowStateCard.Listening
    NowCardRole.FOUND_OR_JOINING -> NowStateCard.FoundOrJoining
    NowCardRole.SENSING -> NowStateCard.Sensing
    NowCardRole.SIGNAL_LOST -> NowStateCard.SignalLost
    NowCardRole.NOT_FOUND_YET -> NowStateCard.NotFoundYet
    NowCardRole.SAVED -> NowStateCard.Sealed
}

/**
 * [NowStateKind.JOINING] and [NowStateKind.EVENT_FOUND] (iOS `joiningSummary`
 * and `activeSummary`'s joining card). [eventName] is null while no event is
 * joined yet and no verified name is known; the card then says that an event is
 * being joined instead of naming one.
 */
@Composable
internal fun NowStateJoiningContent(
    state: NowState,
    eventName: String?,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
    bluetoothWarning: @Composable () -> Unit = {},
) {
    val found = state.kind == NowStateKind.EVENT_FOUND
    NowStateColumn(modifier) {
        NowStateHeadline(state.kind)
        if (state.showsBluetoothWarning) bluetoothWarning()
        NowStateCardSurface(
            NowStateCard.FoundOrJoining,
            Modifier.fillMaxWidth().semantics { isTraversalGroup = true },
        ) {
            Column(Modifier.padding(BeidSpacing.l), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                val style = NowStateCard.FoundOrJoining.style
                if (eventName != null) {
                    NowStateStatusLabel(
                        text = stringResource(R.string.now_state_joining),
                        symbol = if (found) NowStateSymbol.Diamond else null,
                        style = style,
                    )
                    NowStateTitle(eventName)
                } else {
                    NowStateTitle(stringResource(R.string.now_state_joining_event))
                }
                NowStateDetailsButton(onOpenDetails)
            }
        }
        NowStateInstruction(
            title = stringResource(
                if (found) R.string.now_state_stay_where_you_are else R.string.now_state_keep_open,
            ),
            body = stringResource(R.string.now_state_joining_body),
        )
    }
}

/**
 * The live panel's figures. A null count is not known, and its metric is left
 * out; a zero that was counted is shown.
 */
data class NowStateMetrics(
    /** Identified devices heard in the last five minutes. Shown only while recording. */
    val recentDevices: Int?,
    val totalDevices: Int?,
    /** Always shown. The caller passes 0 before the first sighting. */
    val elapsedSeconds: Long,
)

/**
 * [NowStateKind.RECORDING], [NowStateKind.RECORDING_PAUSED] and
 * [NowStateKind.SIGNAL_LOST] (iOS `activeSummary`). [recordCreated] states that
 * this session's Record is stored on the device; it says nothing about how much
 * the Record holds.
 */
@Composable
internal fun NowStateLiveContent(
    state: NowState,
    eventName: String,
    recordCreated: Boolean,
    recordFinished: Boolean = false,
    onStop: () -> Unit = {},
    metrics: NowStateMetrics,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
    bluetoothWarning: @Composable () -> Unit = {},
) {
    val signalLost = state.kind == NowStateKind.SIGNAL_LOST
    val paused = state.kind == NowStateKind.RECORDING_PAUSED
    val card = state.card?.toNowStateCard() ?: NowStateCard.Sensing
    val style = card.style
    NowStateColumn(modifier) {
        NowStateHeadline(state.kind)
        if (state.showsBluetoothWarning) bluetoothWarning()
        BeidLiveSessionPanel(state = card) {
            Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                NowStateStatusLabel(
                    text = stringResource(
                        when {
                            paused -> R.string.now_state_sensing_paused
                            signalLost -> R.string.now_state_signal_lost
                            else -> R.string.now_state_sensing
                        },
                    ),
                    symbol = if (signalLost) NowStateSymbol.Warning else NowStateSymbol.Circle,
                    style = style,
                    dimsSymbol = paused,
                )
                NowStateTitle(eventName, isHeading = true)
                RecordCreatedRow(recordCreated, style, recordFinished, paused)
                NowStateMetricGroup(
                    metrics = if (state.kind == NowStateKind.RECORDING) metrics else metrics.copy(recentDevices = null),
                    style = style,
                )
                if (!signalLost) NowStateDetailsButton(onOpenDetails)
            }
        }
        when {
            signalLost -> {
                NowStateTitle(stringResource(R.string.now_state_signal_lost_instruction))
                NowStatePrimaryButton(stringResource(R.string.now_state_signal_lost_action), onOpenDetails)
            }
            !paused -> NowStateInstruction(
                title = stringResource(
                    if (recordCreated) R.string.now_state_stop_or_keep else R.string.now_state_stay_nearby,
                ),
                body = stringResource(R.string.now_state_live_body),
            )
        }
        if (recordFinished && !paused && !signalLost) {
            val stop = stringResource(R.string.sensing_stop_action)
            NowTextControl(label = stop, accessibilityLabel = stop, onClick = onStop)
        }
    }
}

/**
 * iOS `recordCreatedMark`: the Record of this session exists. TalkBack reads
 * the row as one sentence.
 *
 * It arrives with one opacity fade and nothing else moves. With the system's
 * animations off, Compose's `MotionDurationScale` is 0 and the row is simply
 * there. A row that is already due when the view first appears does not fade.
 */
@Composable
private fun RecordCreatedRow(visible: Boolean, style: NowStateCardStyle, finished: Boolean, paused: Boolean) {
    // iOS `DS.Motion.standard`: a 0.35 s critically damped spring; this is the nearest named stiffness.
    val fade = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    AnimatedVisibility(visible = visible, enter = fadeIn(fade), exit = fadeOut(fade)) {
        val spoken = stringResource(when {
            !finished -> R.string.now_state_record_created_accessibility
            paused -> R.string.sensing_saved_title
            else -> R.string.home_record_saved_accessibility
        })
        Column(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = spoken
                testTag = NowStateTestTags.RECORD_CREATED
            },
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
        ) {
            NowStateStatusLabel(
                text = stringResource(if (finished) R.string.now_state_record_saved else R.string.now_state_record_created),
                symbol = NowStateSymbol.Check,
                style = style,
            )
            if (!finished || !paused) NowStyledText(
                text = stringResource(if (finished) R.string.home_record_saved_body else R.string.now_state_record_created_body),
                style = BeidFont.Library.body13,
                color = style.secondary(BeidTheme.colors),
            )
        }
    }
}

/**
 * [NowStateKind.SENSING_CONTINUES] and its paused form (iOS
 * `continuingSummary`): no session is active, but the device still advertises.
 */
@Composable
internal fun NowStateSensingContinuesContent(
    state: NowState,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
    bluetoothWarning: @Composable () -> Unit = {},
) {
    val paused = state.kind == NowStateKind.SENSING_CONTINUES_PAUSED
    NowStateColumn(modifier) {
        NowStateHeadline(state.kind)
        if (state.showsBluetoothWarning) bluetoothWarning()
        BeidLiveSessionPanel {
            Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                if (paused) {
                    NowStateStatusLabel(
                        text = stringResource(R.string.now_state_sensing_paused),
                        symbol = NowStateSymbol.Circle,
                        style = NowStateCard.Sensing.style,
                        dimsSymbol = true,
                    )
                } else {
                    NowStateTitle(stringResource(R.string.now_state_sensing_continues), isHeading = true)
                }
                NowStateDetailsButton(onOpenDetails)
            }
        }
        if (!paused) {
            NowStateInstruction(
                title = stringResource(R.string.now_state_keep_open),
                body = stringResource(R.string.now_state_sensing_continues_body),
            )
        }
    }
}

/**
 * [NowStateKind.STOPPED] (iOS `stoppedWithoutRecordSummary`): the quiet end of
 * a session that left no saved and signed Record. [onViewRecord] is null when
 * the session left no Record at all; a stored but unsigned one can be opened.
 */
@Composable
internal fun NowStateStoppedContent(
    onViewRecord: (() -> Unit)?,
    onWhatWeSend: (() -> Unit)?,
    onLookForEvents: () -> Unit,
    modifier: Modifier = Modifier,
    picture: ArrivalFrame? = null,
) {
    NowStateColumn(modifier) {
        NowStateHeadline(NowStateKind.STOPPED)
        if (picture != null) FirstMoments(picture)
        Text(
            text = stringResource(
                if (onViewRecord != null) {
                    R.string.now_state_stopped_record_body
                } else {
                    R.string.now_state_stopped_no_record_body
                },
            ),
            style = BeidFont.Library.body15.textStyle,
            color = BeidTheme.colors.textSecondary,
        )
        if (onViewRecord != null) {
            NowTextControl(
                label = stringResource(R.string.now_state_view_record_link),
                accessibilityLabel = stringResource(R.string.now_state_view_record),
                trailingArrow = true,
                onClick = onViewRecord,
            )
        }
        if (onWhatWeSend != null) WhatWeSendControl(onWhatWeSend)
        NowStatePrimaryButton(stringResource(R.string.now_state_look_for_events), onLookForEvents)
    }
}

/** [NowStateKind.SAVED] (iOS `savedSummary`): the last Stop left a saved and signed Record. */
@Composable
internal fun NowStateSavedContent(
    eventName: String,
    onViewRecord: () -> Unit,
    onLookForEvents: () -> Unit,
    onWhatWeSend: (() -> Unit)?,
    modifier: Modifier = Modifier,
    picture: ArrivalFrame? = null,
) {
    NowStateColumn(modifier) {
        NowStateHeadline(NowStateKind.SAVED)
        NowStateCardSurface(NowStateCard.Sealed, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(BeidSpacing.l), verticalArrangement = Arrangement.spacedBy(BeidSpacing.m)) {
                val style = NowStateCard.Sealed.style
                NowStateStatusLabel(
                    text = stringResource(R.string.now_state_record_saved),
                    symbol = NowStateSymbol.Check,
                    style = style,
                )
                NowStateTitle(eventName)
                NowStyledText(
                    text = stringResource(R.string.now_state_headline_stopped),
                    style = BeidFont.Library.labelMono11,
                    color = style.foreground(BeidTheme.colors),
                )
            }
        }
        if (picture != null) FirstMoments(picture)
        NowStateTitle(stringResource(R.string.now_state_can_close))
        NowStatePrimaryButton(stringResource(R.string.now_state_view_record), onViewRecord)
        // The inverse tone is made for ink grounds; on the page it needs an outline to be seen.
        BeidPrimaryButton(
            text = stringResource(R.string.now_state_look_for_events),
            containerColor = BeidTheme.colors.actionInverse,
            contentColor = BeidTheme.colors.labelOnActionInverse,
            onClick = onLookForEvents,
            modifier = Modifier.border(
                BeidSize.hairline,
                BeidTheme.colors.textPrimary,
                RoundedCornerShape(BeidRadius.control),
            ),
        )
        if (onWhatWeSend != null) WhatWeSendControl(onWhatWeSend)
    }
}

@Composable
private fun WhatWeSendControl(onClick: () -> Unit) = NowTextControl(
    label = stringResource(R.string.now_state_what_we_send_link),
    accessibilityLabel = stringResource(R.string.now_state_what_we_send_accessibility),
    trailingArrow = true,
    onClick = onClick,
)
