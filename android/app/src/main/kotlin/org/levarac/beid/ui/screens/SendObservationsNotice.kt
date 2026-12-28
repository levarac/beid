package org.levarac.beid.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidScreen
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

object SendObservationsTestTags {
    const val QUESTION = "send_observations_question"
    const val LEARN_MORE = "send_observations_learn_more"
    const val PRIVACY_POLICY = "send_observations_privacy_policy"
    const val ACCEPT = "send_observations_accept"
    const val DECLINE = "send_observations_decline"
    const val DETAILS = "send_observations_details"
    const val DETAILS_BACK = "send_observations_details_back"
    const val SWITCH = "send_observations_switch"
    const val EARLIER_ROW = "send_observations_earlier_row"
}

/**
 * From this font scale on, the buttons scroll with the text. It stands for iOS's
 * `isAccessibilitySize` and has the value that the Records grid uses for it.
 */
private const val AccessibilityFontScale = 1.65f

/** iOS `FirstUploadNoticeView`'s reading width. */
private val ReadingWidth: Dp = 600.dp

/** DESIGN.md §12's limit for a decorative symbol. */
private val SymbolSize: Dp = 32.dp

/** [SendObservationsNotice] in a full-screen dialog. */
@Composable
fun SendObservationsDialog(
    joining: Boolean,
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
    holdsEarlierObservations: Boolean = false,
) {
    QuestionDialog {
        SendObservationsNotice(
            joining = joining,
            onAllow = onAllow,
            onNotNow = onNotNow,
            onOpenPrivacyPolicy = onOpenPrivacyPolicy,
            holdsEarlierObservations = holdsEarlierObservations,
        )
    }
}

/** A full-screen dialog. Its [content] handles Back, so it cannot close without an answer. */
@Composable
internal fun QuestionDialog(content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
        content = content,
    )
}

/** Lets only the first answer of one presentation through. */
internal class SingleAnswer {
    private var isGiven = false

    fun give(report: () -> Unit) {
        if (isGiven) return
        isGiven = true
        report()
    }
}

/**
 * Asks for the permission to send observations: iOS `FirstUploadNoticeView`
 * with its details page, for any container that fills the screen.
 *
 * It calls [onAllow] or [onNotNow], and only once. Back is "Not now", except on
 * the details page, where it returns to the question. The caller then removes
 * the notice. Removing it earlier, as a rotation does, gives no answer.
 *
 * [holdsEarlierObservations] adds the sentence that "Allow sending" leaves out
 * what an earlier version of the app saved. iOS has no such observations.
 */
@Composable
fun SendObservationsNotice(
    joining: Boolean,
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
    modifier: Modifier = Modifier,
    holdsEarlierObservations: Boolean = false,
) {
    val answer = remember { SingleAnswer() }
    var showingDetails by rememberSaveable { mutableStateOf(false) }
    val noticeScroll = rememberScrollState()

    BackHandler { if (showingDetails) showingDetails = false else answer.give(onNotNow) }
    if (showingDetails) {
        SendObservationsDetails(onBack = { showingDetails = false }, modifier = modifier)
    } else {
        QuestionPage(
            title = R.string.send_observations_title,
            subtitle = R.string.send_observations_join_either_way.takeIf { joining },
            accept = R.string.send_observations_allow,
            decline = R.string.send_observations_not_now,
            onAccept = { answer.give(onAllow) },
            onDecline = { answer.give(onNotNow) },
            scroll = noticeScroll,
            modifier = modifier,
        ) {
            val scope = stringResource(R.string.send_observations_scope)
            Paragraph(
                if (holdsEarlierObservations) {
                    val exception = stringResource(R.string.send_earlier_observations_exception)
                    stringResource(R.string.send_earlier_observations_scope_and_exception, scope, exception)
                } else {
                    scope
                },
            )
            Paragraph(stringResource(R.string.send_observations_public))
            Paragraph(stringResource(R.string.send_observations_deletion))
            Links(onLearnMore = { showingDetails = true }, onOpenPrivacyPolicy = onOpenPrivacyPolicy)
            Paragraph(stringResource(R.string.send_observations_not_now_effect))
        }
    }
}

/**
 * Opens the privacy policy in the system browser. Without a browser nothing
 * happens: a crash here would lose the join that waits for the answer.
 */
fun openPrivacyPolicy(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://levarac.org/privacy")))
    } catch (error: ActivityNotFoundException) {
        Log.w("BeidPrivacyPolicy", "no app can open the privacy policy", error)
    }
}

/**
 * A question with its reasons and two answers. The buttons stay below the text,
 * and at accessibility text sizes they scroll with it.
 */
@Composable
internal fun QuestionPage(
    @StringRes title: Int,
    @StringRes accept: Int,
    @StringRes decline: Int,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
    @StringRes subtitle: Int? = null,
    scroll: ScrollState = rememberScrollState(),
    reasons: @Composable () -> Unit,
) {
    val answers: @Composable (Modifier) -> Unit = { Answers(accept, decline, onAccept, onDecline, it) }
    val buttonsScroll = LocalDensity.current.fontScale >= AccessibilityFontScale
    val pinnedButtons: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            answers(Modifier.widthIn(max = ReadingWidth).padding(bottom = BeidSpacing.s))
        }
    }
    BeidScreen(modifier = modifier, footer = pinnedButtons.takeUnless { buttonsScroll }) {
        Column(
            modifier = Modifier
                .weight(1f)
                .align(Alignment.CenterHorizontally)
                .widthIn(max = ReadingWidth)
                .fillMaxWidth()
                .testTag(SendObservationsTestTags.QUESTION)
                .verticalScroll(scroll)
                .padding(vertical = BeidSpacing.m),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.m),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            ) {
                Icon(
                    imageVector = Icons.Filled.PhonelinkRing,
                    contentDescription = null,
                    tint = BeidTheme.colors.textSecondary,
                    modifier = Modifier.size(SymbolSize),
                )
                Title(title, TextAlign.Center)
                if (subtitle != null) Paragraph(stringResource(subtitle), TextAlign.Center)
            }
            reasons()
            if (buttonsScroll) answers(Modifier)
        }
    }
}

/** Side by side, or one above the other when the width is too small for both. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Links(onLearnMore: () -> Unit, onOpenPrivacyPolicy: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(BeidSpacing.l)) {
        val learnMore = stringResource(R.string.send_observations_learn_more)
        NowTextControl(
            label = learnMore,
            onClick = onLearnMore,
            accessibilityLabel = learnMore,
            modifier = Modifier.testTag(SendObservationsTestTags.LEARN_MORE),
        )
        val privacyPolicy = stringResource(R.string.account_privacy_policy_button)
        NowTextControl(
            label = privacyPolicy,
            onClick = onOpenPrivacyPolicy,
            accessibilityLabel = privacyPolicy,
            trailingArrow = true,
            modifier = Modifier.testTag(SendObservationsTestTags.PRIVACY_POLICY),
        )
    }
}

@Composable
private fun Answers(
    @StringRes accept: Int,
    @StringRes decline: Int,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
        BeidPrimaryButton(
            text = stringResource(accept),
            containerColor = BeidTheme.colors.actionPrimary,
            contentColor = BeidTheme.colors.labelOnActionPrimary,
            onClick = onAccept,
            modifier = Modifier.testTag(SendObservationsTestTags.ACCEPT),
        )
        BeidSecondaryButton(
            text = stringResource(decline),
            contentColor = BeidTheme.colors.textPrimary,
            borderColor = BeidTheme.colors.strokeHairline,
            onClick = onDecline,
            modifier = Modifier.heightIn(min = BeidSpacing.xxl).testTag(SendObservationsTestTags.DECLINE),
        )
    }
}

/** iOS `FirstUploadDetails`. The title is in the page, because a top bar cuts it off at large text sizes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SendObservationsDetails(onBack: () -> Unit, modifier: Modifier) {
    Scaffold(
        modifier = modifier,
        containerColor = BeidTheme.colors.surfaceCanvas,
        topBar = {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BeidTheme.colors.surfaceCanvas,
                    navigationIconContentColor = BeidTheme.colors.textPrimary,
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(BeidSpacing.xxl).testTag(SendObservationsTestTags.DETAILS_BACK),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.event_join_back_action),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = ReadingWidth)
                    .fillMaxWidth()
                    .testTag(SendObservationsTestTags.DETAILS)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.m),
                verticalArrangement = Arrangement.spacedBy(BeidSpacing.m),
            ) {
                Title(R.string.send_observations_details_title)
                Paragraph(stringResource(R.string.send_observations_details_publication))
                Paragraph(stringResource(R.string.send_observations_details_counts))
                Paragraph(stringResource(R.string.send_observations_details_on_device))
                Paragraph(stringResource(R.string.send_observations_details_retention))
                Paragraph(stringResource(R.string.send_observations_details_requests))
                Paragraph(stringResource(R.string.send_observations_details_withdrawal))
            }
        }
    }
}

@Composable
private fun Title(@StringRes text: Int, textAlign: TextAlign = TextAlign.Start) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.headlineSmall,
        color = BeidTheme.colors.textPrimary,
        textAlign = textAlign,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun Paragraph(text: String, textAlign: TextAlign = TextAlign.Start) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = BeidTheme.colors.textPrimary,
        textAlign = textAlign,
    )
}
