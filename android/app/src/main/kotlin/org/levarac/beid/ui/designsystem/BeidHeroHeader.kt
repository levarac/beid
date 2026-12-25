package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Glyph + title + optional subtitle, centered — ports iOS's `BeidHeroHeader`
 * (`ios/Beid/DesignSystem.swift`), the header of the state screens
 * (Bluetooth denied through [BeidStateScreen]; the scan flow's found,
 * recording and signal-lost states).
 *
 * `icon` is nullable (beid#338 illustration correction) — a caller passing
 * `contentSlot` (e.g. [WelcomeMarkGlyph]) needs no
 * fallback icon; see [BeidGlyph]'s kdoc for why this differs from iOS's
 * always-required `systemImage`. With neither, no glyph is drawn, as iOS's
 * header has none (Bluetooth denied).
 *
 * The title follows iOS f6ac88be: up to [HERO_TITLE_MAX_LINES] lines, then
 * it scales down (to [HERO_TITLE_MIN_SCALE] at most) rather than break inside
 * a word ("Bluetoot/h") or truncate at large font scales — see
 * [ShrinkingHeroTitle]. The screen around it scrolls.
 */
@Composable
fun BeidHeroHeader(
    icon: ImageVector? = null,
    title: String,
    tint: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    contentSlot: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.m),
    ) {
        if (icon != null || contentSlot != null) {
            BeidGlyph(icon = icon, tint = tint, contentSlot = contentSlot)
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
        ) {
            ShrinkingHeroTitle(text = title, style = MaterialTheme.typography.headlineLarge)

            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = BeidTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** iOS `BeidHeroHeader`'s `.lineLimit(3)`. */
internal const val HERO_TITLE_MAX_LINES = 3

/** iOS `BeidHeroHeader`'s `.minimumScaleFactor(0.5)`. */
internal const val HERO_TITLE_MIN_SCALE = 0.5f

private const val HERO_TITLE_SCALE_STEP = 0.05f

/**
 * Compose has no `minimumScaleFactor`, so the title measures itself and steps
 * its font size (and line height) down by [HERO_TITLE_SCALE_STEP] while it
 * overflows [HERO_TITLE_MAX_LINES] lines or a line ends inside a word,
 * stopping at [HERO_TITLE_MIN_SCALE]. It is drawn only once settled, so no
 * intermediate size flashes; its text is in the semantics tree throughout.
 * The scale restarts when the text or the available width changes.
 */
@Composable
internal fun ShrinkingHeroTitle(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        var scale by remember(text, maxWidth) { mutableFloatStateOf(1f) }
        var settled by remember(text, maxWidth) { mutableStateOf(false) }
        Text(
            text = text,
            style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale),
            color = BeidTheme.colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = HERO_TITLE_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout ->
                if (layout.needsSmallerTitle() && scale > HERO_TITLE_MIN_SCALE) {
                    scale = (scale - HERO_TITLE_SCALE_STEP).coerceAtLeast(HERO_TITLE_MIN_SCALE)
                } else {
                    settled = true
                }
            },
            modifier = Modifier.drawWithContent { if (settled) drawContent() },
        )
    }
}

private fun TextLayoutResult.needsSmallerTitle(): Boolean {
    if (hasVisualOverflow) return true
    val text = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && !text[end - 1].isWhitespace() && !text[end].isWhitespace() &&
            text[end - 1] != '-'
    }
}

