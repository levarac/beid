package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import org.levarac.beid.ui.theme.BeidSpacing

/**
 * The composed "icon → title → body → optional accessory → footer CTA"
 * pattern shared by state screens — ports iOS's `BeidStatusLayout`
 * (`ios/Beid/DesignSystem.swift`), used by Bluetooth denied. Built from
 * [BeidScreen] + [BeidHeroHeader]
 * plus an accessory slot and a footer slot.
 *
 * `icon` is nullable (beid#338 illustration correction) — a caller passing
 * `contentSlot` (e.g. [WelcomeMarkGlyph]) needs no
 * fallback icon; see [BeidGlyph]'s kdoc for why this differs from iOS's
 * always-required `systemImage`. iOS's state header has no glyph; pass
 * neither to match it.
 */
@Composable
fun BeidStateScreen(
    icon: ImageVector? = null,
    title: String,
    message: String,
    tint: Color,
    modifier: Modifier = Modifier,
    contentSlot: (@Composable () -> Unit)? = null,
    accessory: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    BeidScreen(modifier = modifier, footer = footer) {
        // iOS f6ac88be (`BeidScreen`): the content scrolls above the pinned
        // footer, centred while it fits, so large text or a short window never
        // pushes the action out of the window.
        BoxWithConstraints(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            val viewportHeight = maxHeight
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BeidSpacing.l, Alignment.CenterVertically),
                    modifier = Modifier
                        .heightIn(min = viewportHeight)
                        .widthIn(max = STATE_CONTENT_MAX_WIDTH)
                        .fillMaxWidth()
                        .padding(vertical = BeidSpacing.l),
                ) {
                    BeidHeroHeader(
                        icon = icon,
                        title = title,
                        subtitle = message,
                        tint = tint,
                        contentSlot = contentSlot,
                    )
                    accessory?.invoke()
                }
            }
        }
    }
}

/** iOS `DS.Layout.stateContentMaxWidth`: the readable column of state screens. */
internal val STATE_CONTENT_MAX_WIDTH = 600.dp
