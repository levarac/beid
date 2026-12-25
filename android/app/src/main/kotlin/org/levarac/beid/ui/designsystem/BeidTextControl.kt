package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The glyph of a glyph-bearing [BeidTextControl] — iOS's
 * `BeidTextControlGlyph` (`ios/Beid/DesignSystem/BeidTextControl.swift`).
 * [accessibilityLabel] is what accessibility services announce for the
 * **whole** control, glyph included, so the raw glyph ("→") is never read
 * out (DESIGN.md §12).
 */
class BeidTextControlGlyph private constructor(
    val placement: Placement,
    val character: String,
    val accessibilityLabel: String,
) {
    enum class Placement { Leading, Trailing }

    companion object {
        /** A glyph before the title, e.g. `leading("←", announcing = "Back to Events")`. */
        fun leading(character: String, announcing: String): BeidTextControlGlyph =
            BeidTextControlGlyph(Placement.Leading, character, announcing)

        /** A glyph after the title, e.g. `trailing("→", announcing = "How it works")`. */
        fun trailing(character: String, announcing: String): BeidTextControlGlyph =
            BeidTextControlGlyph(Placement.Trailing, character, announcing)
    }
}

/**
 * A Flat 2b text control — ports iOS's `BeidTextControl`
 * (`ios/Beid/DesignSystem/BeidTextControl.swift`, DESIGN.md §12): `Label/Mono 11`
 * text, uppercased by the style, with no button chrome.
 *
 * The hit region is at least [BeidSize.minHitTarget] on both axes, which an
 * 11sp label cannot reach on its own (iOS frames its label the same way with
 * `DS.Size.minHitTarget`). Accessibility services read [text] in its source
 * case rather than the uppercased rendering.
 */
@Composable
fun BeidTextControl(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelColor: Color = BeidTheme.colors.textPrimary,
) {
    BeidTextControlFrame(onClick = onClick, modifier = modifier) {
        BeidTextControlLabel(title = text, glyph = null, labelColor = labelColor)
    }
}

/**
 * The glyph-bearing variant, e.g. Welcome's `HOW IT WORKS →`. As on iOS the
 * glyph sits [BeidSpacing.xs] from the title in the same style, and the
 * glyph's label replaces the visible text for accessibility services, so
 * there is no separate label to forget.
 */
@Composable
fun BeidTextControl(
    text: String,
    glyph: BeidTextControlGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelColor: Color = BeidTheme.colors.textPrimary,
) {
    BeidTextControlFrame(onClick = onClick, modifier = modifier) {
        BeidTextControlLabel(title = text, glyph = glyph, labelColor = labelColor)
    }
}

@Composable
private fun BeidTextControlFrame(
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = BeidSize.minHitTarget, minHeight = BeidSize.minHitTarget)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        content()
    }
}

@Composable
private fun BeidTextControlLabel(title: String, glyph: BeidTextControlGlyph?, labelColor: Color) {
    val style = BeidFont.Library.labelMono11
    // One element for accessibility: either the source-case title or the
    // glyph's label, never the uppercased rendering or the bare glyph.
    val announced = glyph?.accessibilityLabel ?: title
    Row(
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clearAndSetSemantics { contentDescription = announced },
    ) {
        if (glyph?.placement == BeidTextControlGlyph.Placement.Leading) {
            Text(text = glyph.character, style = style.textStyle, color = labelColor)
        }
        Text(text = style.cased(title), style = style.textStyle, color = labelColor)
        if (glyph?.placement == BeidTextControlGlyph.Placement.Trailing) {
            Text(text = glyph.character, style = style.textStyle, color = labelColor)
        }
    }
}
