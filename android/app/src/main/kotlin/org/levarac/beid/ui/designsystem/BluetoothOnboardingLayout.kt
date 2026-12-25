package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.levarac.beid.R
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/** Test tags for [BluetoothOnboardingLayout]'s parts. */
object BluetoothOnboardingTestTags {
    const val ILLUSTRATION = "bluetooth_onboarding_illustration"
    const val STATE_MARK = "bluetooth_onboarding_state_mark"
    const val CONTENT = "bluetooth_onboarding_content"
    const val ACTIONS = "bluetooth_onboarding_actions"
}

/**
 * Shared layout of the Bluetooth permission and off screens — ports iOS's
 * `BluetoothOnboardingLayout` (`ios/Beid/Views/BluetoothPermissionView.swift`,
 * #864; DESIGN.md §10, §11 #894). The content is centred in a column at most
 * [BLUETOOTH_ONBOARDING_MAX_WIDTH] wide with page margins, and scrolls when it
 * needs more room. In a compact window the actions are pinned below the
 * scrolling content on `surfaceCanvas`, [BeidSpacing.s] above and below; in a
 * regular window they follow the content inside the same column, as on iOS.
 *
 * Android has no size classes: a window at least [REGULAR_WIDTH] wide counts
 * as regular, the width at which Material's window size classes leave
 * compact. Insets: the layout pads itself by [WindowInsets.safeDrawing].
 */
@Composable
fun BluetoothOnboardingLayout(
    actions: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(BeidTheme.colors.surfaceCanvas)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val regular = maxWidth >= REGULAR_WIDTH
        val actionColumn: @Composable (Modifier) -> Unit = { actionModifier ->
            Column(
                verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
                modifier = actionModifier.fillMaxWidth().testTag(BluetoothOnboardingTestTags.ACTIONS),
                content = actions,
            )
        }
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val viewportHeight = maxHeight
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(BeidSpacing.l, Alignment.CenterVertically),
                        modifier = Modifier
                            .heightIn(min = viewportHeight)
                            .widthIn(max = BLUETOOTH_ONBOARDING_MAX_WIDTH)
                            .fillMaxWidth()
                            .padding(horizontal = BeidSpacing.pageMargin),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth().testTag(BluetoothOnboardingTestTags.CONTENT),
                            content = content,
                        )
                        if (regular) actionColumn(Modifier)
                    }
                }
            }
            if (!regular) {
                actionColumn(
                    Modifier
                        .background(BeidTheme.colors.surfaceCanvas)
                        .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.s),
                )
            }
        }
    }
}

/**
 * The title, text and note of a Bluetooth onboarding screen, in iOS's
 * arrangement: [BluetoothNearbyIllustration], then the `Title/19` heading and
 * the `Body/15` text [BeidSpacing.s] + [BeidSpacing.xs] apart, then the
 * `Body/13` note in `textSecondary`, each group [BeidSpacing.l] apart. Text is
 * centred, and leading-aligned at accessibility font scales as on iOS.
 */
@Composable
fun BluetoothOnboardingContent(
    title: String,
    message: String,
    note: String,
    isOff: Boolean,
    modifier: Modifier = Modifier,
    messageModifier: Modifier = Modifier,
) {
    val leading = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE
    val bodyAlign = if (leading) TextAlign.Start else TextAlign.Center
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
        modifier = modifier.fillMaxWidth(),
    ) {
        BluetoothNearbyIllustration(isOff = isOff)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.s + BeidSpacing.xs),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = title,
                style = BeidFont.Library.title19.textStyle,
                color = BeidTheme.colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = message,
                style = BeidFont.Library.body15.textStyle,
                color = BeidTheme.colors.textPrimary,
                textAlign = bodyAlign,
                modifier = messageModifier.fillMaxWidth(),
            )
        }
        Text(
            text = note,
            style = BeidFont.Library.body13.textStyle,
            color = BeidTheme.colors.textSecondary,
            textAlign = bodyAlign,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Two devices with the Bluetooth state between them — iOS's
 * `BluetoothNearbyIllustration`: device, state mark, device, [BeidSpacing.m]
 * apart, decorative (hidden from accessibility services). The mark is the
 * radio-waves dot in `textPrimary`, or the crossed circle in `statusOff`
 * when [isOff]. iOS draws SF Symbols at 32pt (devices) and 28pt (mark);
 * Android uses its own vector drawables of the same shapes, sized to match.
 */
@Composable
fun BluetoothNearbyIllustration(isOff: Boolean, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.m, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            // The tag goes before `clearAndSetSemantics`, which clears what follows it.
            .testTag(BluetoothOnboardingTestTags.ILLUSTRATION)
            .clearAndSetSemantics {},
    ) {
        BluetoothDeviceMark()
        Icon(
            painter = painterResource(if (isOff) R.drawable.bluetooth_off_mark else R.drawable.bluetooth_signal),
            contentDescription = null,
            tint = if (isOff) BeidTheme.colors.statusOff else BeidTheme.colors.textPrimary,
            modifier = Modifier.testTag(BluetoothOnboardingTestTags.STATE_MARK),
        )
        BluetoothDeviceMark()
    }
}

@Composable
private fun BluetoothDeviceMark() {
    Icon(
        painter = painterResource(R.drawable.bluetooth_device),
        contentDescription = null,
        tint = BeidTheme.colors.textPrimary,
    )
}

/** iOS `BluetoothOnboardingLayout`'s `.frame(maxWidth: 440)`. */
val BLUETOOTH_ONBOARDING_MAX_WIDTH: Dp = 440.dp

/** Where Android's window size classes leave compact width. */
internal val REGULAR_WIDTH: Dp = 600.dp

/**
 * The font scale treated as iOS's accessibility text sizes, where iOS
 * leading-aligns this text: AX1 sets body text at 28pt against 17pt at the
 * default size, a scale of about 1.65.
 */
internal const val ACCESSIBILITY_FONT_SCALE: Float = 28f / 17f
