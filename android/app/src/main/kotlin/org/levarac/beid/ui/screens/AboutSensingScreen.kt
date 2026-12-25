package org.levarac.beid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.levarac.beid.R
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.shared.report.SendingChoice
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

object AboutSensingScreenTestTags {
    const val SCROLL = "about_sensing_scroll"
    const val TITLE = "about_sensing_title"
    const val HOW_IT_WORKS = "about_sensing_how_it_works"
    const val SENDING_STATUS = "about_sensing_sending_status"

    /** Steps are tagged `about_sensing_step_01` … `_03`, as iOS numbers them. */
    fun step(number: String): String = "about_sensing_step_$number"
}

/**
 * Screen 15: About sensing — mirrors iOS's `AboutSensingView`
 * (`ios/Beid/Views/AboutSensingView.swift`, release/1.1.0 d1ef71a9): the
 * HOW IT WORKS section with steps 01–03, then the SENDING STATUS section.
 * Opened from Welcome ("How it works →"), Account and Now ("HOW SENSING
 * WORKS →").
 *
 * The sending line follows [ReportSending], as iOS's follows
 * `SensingCoordinator.reportSendingState` (main ca243bd6, PM decision
 * 2026-12-25): see [AboutSensingSendingState] and [aboutSensingSendingState].
 *
 * Deliberate differences from iOS:
 * - Presentation. iOS presents this as a sheet from Welcome (with a Done
 *   button) and pushes it inside the Account sheet and Now's stack.
 *   Android's nav graph has no sheets — Account itself is a route — so every
 *   entry point pushes the `about_sensing` route, and system Back returns to
 *   the caller.
 * - Title. iOS draws the large title "About sensing" in the system
 *   navigation bar (DESIGN.md §11). Android's pushed screens have no top
 *   bar, so the title is the first line of the content, styled like
 *   Account's title (PM decision Q4c).
 * - No "What we send →" row (screen 16) for now (PM decision Q4b). Its place
 *   is marked in [AboutSensingContent].
 */
@Composable
fun AboutSensingScreen(sendingState: AboutSensingSendingState, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxSize()
            .background(BeidTheme.colors.surfaceCanvas)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // iOS BeidLargeTitleContent: DS.Space.m margins, m + xs and a 600pt
        // readable cap in regular width.
        val regular = maxWidth >= ABOUT_SENSING_REGULAR_WIDTH
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag(AboutSensingScreenTestTags.SCROLL),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AboutSensingContent(
                sendingState = sendingState,
                modifier = Modifier
                    .then(if (regular) Modifier.widthIn(max = ABOUT_SENSING_MAX_WIDTH) else Modifier)
                    .fillMaxWidth()
                    .padding(horizontal = if (regular) BeidSpacing.m + BeidSpacing.xs else BeidSpacing.m)
                    .padding(bottom = BeidSpacing.xxl),
            )
        }
    }
}

@Composable
private fun AboutSensingContent(sendingState: AboutSensingSendingState, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.about_sensing_title),
            style = MaterialTheme.typography.headlineLarge,
            color = BeidTheme.colors.textPrimary,
            modifier = Modifier
                .padding(top = BeidSpacing.l)
                .semantics { heading() }
                .testTag(AboutSensingScreenTestTags.TITLE),
        )

        SectionLabel(
            text = stringResource(R.string.about_sensing_how_it_works),
            modifier = Modifier.padding(top = BeidSpacing.l).testTag(AboutSensingScreenTestTags.HOW_IT_WORKS),
        )
        Rule()
        Step(
            number = "01",
            title = stringResource(R.string.about_sensing_choose_event_title),
            detail = stringResource(R.string.about_sensing_choose_event_detail),
        )
        Rule()
        Step(
            number = "02",
            title = stringResource(R.string.about_sensing_event_ids_title),
            detail = stringResource(R.string.about_sensing_event_ids_detail),
        )
        Rule()
        Step(
            number = "03",
            title = stringResource(R.string.about_sensing_keep_open_title),
            detail = stringResource(R.string.about_sensing_keep_open_detail),
        )
        Rule()

        // iOS's "What we send →" row and its rule go here (screen 16), once
        // the PM decides to port that screen (Q4b).

        SectionLabel(
            text = stringResource(R.string.about_sensing_sending_status),
            modifier = Modifier.padding(top = BeidSpacing.xl),
        )
        Rule()
        SendingStatus(sendingState)
        Rule()
    }
}

/** iOS `SensingExplainerSectionLabel`: `Label/Mono 10`, secondary, a header. */
@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    val style = BeidFont.Library.labelMono10
    Text(
        text = style.cased(text),
        style = style.textStyle,
        color = BeidTheme.colors.textSecondary,
        modifier = modifier
            .padding(bottom = BeidSpacing.s + BeidSpacing.xs)
            .semantics { heading() },
    )
}

/** iOS `SensingExplainerRule`: a `strokeHairline` rule, hidden from accessibility services. */
@Composable
private fun Rule() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(BeidSize.hairline)
            .background(BeidTheme.colors.strokeHairline),
    )
}

/**
 * iOS `SensingExplainerStep`: the number (`Label/Mono 11`, [BeidSpacing.m]
 * wide) [BeidSpacing.xl] before a `Title/15` title over a `Body/13` detail,
 * read as one element.
 */
@Composable
private fun Step(number: String, title: String, detail: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xl),
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = BeidSpacing.s + BeidSpacing.xs, bottom = BeidSpacing.xs)
            .semantics(mergeDescendants = true) {}
            .testTag(AboutSensingScreenTestTags.step(number)),
    ) {
        val numberStyle = BeidFont.Library.labelMono11
        Text(
            text = numberStyle.cased(number),
            style = numberStyle.textStyle,
            color = BeidTheme.colors.textPrimary,
            modifier = Modifier.width(BeidSpacing.m),
            softWrap = false,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
            modifier = Modifier.weight(1f),
        ) {
            Text(text = title, style = BeidFont.Library.title15.textStyle, color = BeidTheme.colors.textPrimary)
            Text(text = detail, style = BeidFont.Library.body13.textStyle, color = BeidTheme.colors.textSecondary)
        }
    }
}

/** iOS's SENDING block: the `Label/Mono 10` label, the status and the details note, read as one element. */
@Composable
private fun SendingStatus(state: AboutSensingSendingState) {
    val label = BeidFont.Library.labelMono10
    Column(
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = BeidSpacing.m)
            .semantics(mergeDescendants = true) {}
            .testTag(AboutSensingScreenTestTags.SENDING_STATUS),
    ) {
        Text(
            text = label.cased(stringResource(R.string.about_sensing_sending)),
            style = label.textStyle,
            color = BeidTheme.colors.textSecondary,
        )
        Text(
            text = stringResource(
                when (state) {
                    AboutSensingSendingState.Allowed -> R.string.about_sensing_sending_on
                    AboutSensingSendingState.NotAllowed -> R.string.about_sensing_sending_not_allowed
                    AboutSensingSendingState.Unavailable -> R.string.about_sensing_sending_disabled_for_build
                },
            ),
            style = BeidFont.Library.body13.textStyle,
            color = BeidTheme.colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.about_sensing_details_unavailable),
            style = BeidFont.Library.body13.textStyle,
            color = BeidTheme.colors.textSecondary,
        )
    }
}

/** iOS `SensingCoordinator.ReportSendingState`, the three lines About sensing can show. */
enum class AboutSensingSendingState {
    /** "Sending is on.": this build can send and the person allowed it. */
    Allowed,

    /** "Sending is off. You can turn it on in Account.": this build can send, not allowed yet. */
    NotAllowed,

    /** "Sending is off in this version.": this build cannot send, or there is no sender. */
    Unavailable,
}

/**
 * The line About sensing shows for [reportSending] and its current [choice].
 * No sender, or a build that cannot send, is [AboutSensingSendingState.Unavailable]
 * whatever the stored grant says; otherwise the choice decides.
 */
internal fun aboutSensingSendingState(reportSending: ReportSending?, choice: SendingChoice?): AboutSensingSendingState =
    when {
        reportSending == null || !reportSending.isEnabled -> AboutSensingSendingState.Unavailable
        choice?.isAllowed == true -> AboutSensingSendingState.Allowed
        else -> AboutSensingSendingState.NotAllowed
    }

/**
 * The `about_sensing` destination. [ReportSending.choice] is collected, so an
 * open screen follows a change of the choice, as iOS observes it.
 */
@Composable
fun AboutSensingRoute(reportSending: ReportSending?) {
    val choice = reportSending?.choice?.collectAsStateWithLifecycle()?.value
    AboutSensingScreen(sendingState = aboutSensingSendingState(reportSending, choice))
}

/** Where Android's window size classes leave compact width (iOS regular size class). */
private val ABOUT_SENSING_REGULAR_WIDTH = 600.dp

/** iOS `DS.Layout.stateContentMaxWidth`, `BeidLargeTitleContent`'s default cap. */
private val ABOUT_SENSING_MAX_WIDTH = 600.dp

@Preview(showBackground = true)
@Composable
private fun AboutSensingScreenPreview() {
    BeidAppTheme { AboutSensingScreen(sendingState = AboutSensingSendingState.Unavailable) }
}
