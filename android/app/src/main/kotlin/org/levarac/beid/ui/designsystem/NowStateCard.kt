package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import org.levarac.beid.ui.theme.BeidColorScheme
import org.levarac.beid.ui.theme.BeidRadius
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The six Now states whose card treatment DESIGN.md "Now guidance
 * exception" decides (beid#916). Ports iOS `NowStateCard`
 * (`ios/Beid/DesignSystem/NowStateCardStyle.swift`). Found and Joining share
 * one treatment: an event is chosen and nothing is recorded yet. iOS's seventh,
 * red state is not here: Android shows Bluetooth off without a card.
 */
enum class NowStateCard {
    Listening,
    FoundOrJoining,
    Sensing,
    SignalLost,
    NotFoundYet,
    Sealed,
    ;

    val style: NowStateCardStyle
        get() = when (this) {
            Listening -> NowStateCardStyle(NowStateCardStyle.Fill.None, NowStateCardStyle.Border.Dashed)
            FoundOrJoining -> NowStateCardStyle(NowStateCardStyle.Fill.None, NowStateCardStyle.Border.Ink)
            Sensing -> NowStateCardStyle(NowStateCardStyle.Fill.Ink, NowStateCardStyle.Border.None)
            // Amber means the person's attention is needed.
            SignalLost, NotFoundYet -> NowStateCardStyle(NowStateCardStyle.Fill.Amber, NowStateCardStyle.Border.None)
            Sealed -> NowStateCardStyle(NowStateCardStyle.Fill.Green, NowStateCardStyle.Border.None)
        }
}

/**
 * A pure description of one Now state card: what fills it, what outlines it
 * and which text colors sit on it. Composables read it and tests pin it.
 *
 * The fill is never the only signal: the state headline, the status label and
 * the status symbol name the state in every case. Text and symbols on a
 * semantic fill are always ink; `bg` and `sub` fail AA there (sub on green is
 * about 2.5:1).
 */
data class NowStateCardStyle(val fill: Fill, val border: Border) {
    enum class Fill { None, Ink, Amber, Green }

    enum class Border { None, Dashed, Ink }

    /** The card's ground, or null when the page shows through. */
    fun fillColor(colors: BeidColorScheme): Color? = when (fill) {
        Fill.None -> null
        Fill.Ink -> colors.textPrimary
        Fill.Amber -> colors.statusPending
        Fill.Green -> colors.statusOn
    }

    /** Text and symbols that carry the card's content. */
    fun foreground(colors: BeidColorScheme): Color =
        if (fill == Fill.Ink) colors.labelOnActionPrimary else colors.textPrimary

    /** Supporting text: dimmed on the page and on ink, ink on a semantic fill. */
    fun secondary(colors: BeidColorScheme): Color = when (fill) {
        Fill.None -> colors.textSecondary
        Fill.Ink -> colors.textSecondaryOnInk
        Fill.Amber, Fill.Green -> colors.textPrimary
    }
}

/**
 * A Now state card's fill, outline and default text color; the Compose form of
 * iOS's `View.nowStateCard(_:)`. The card's padding and size stay with the
 * caller, so a card grows with its content.
 *
 * It is a composable, not a `Modifier`, because the default text color travels
 * through [LocalContentColor]: a Material `Text` or `Icon` inside that names no
 * color draws in the card's foreground. A color set on the text itself or on
 * its style still wins, and foundation's `BasicText` does not read the local.
 */
@Composable
fun NowStateCardSurface(
    state: NowStateCard,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = BeidTheme.colors
    val style = state.style
    val fill = style.fillColor(colors)
    Box(
        modifier = modifier
            .then(
                if (fill != null) Modifier.background(fill, RoundedCornerShape(BeidRadius.nowCard)) else Modifier,
            )
            .nowStateCardOutline(style.border, colors),
        // A size the caller gives the card reaches its content, as if this were a modifier on it.
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalContentColor provides style.foreground(colors), content = content)
    }
}

/**
 * The outline, drawn over the content like iOS's `overlay`.
 *
 * SwiftUI's `stroke` is centered on the card's edge, so half of the 2 pt line
 * is outside the card. Here the whole line is inside, like Compose's own
 * `Modifier.border` and `Block/Empty`: a scrolling parent clips at its edge
 * and would shave the outer half, and an outlined card keeps the same outer
 * size and corner as a filled one when the state changes. The cost is an
 * outline 1 dp further in than on iOS. `Modifier.border` itself cannot dash.
 */
private fun Modifier.nowStateCardOutline(border: NowStateCardStyle.Border, colors: BeidColorScheme): Modifier {
    val color = when (border) {
        NowStateCardStyle.Border.None -> return this
        NowStateCardStyle.Border.Dashed -> colors.strokeEmptyState
        NowStateCardStyle.Border.Ink -> colors.textPrimary
    }
    return drawWithContent {
        drawContent()
        val width = BeidSize.nowCardStroke.toPx()
        // The line's center runs half its width inside the edge, so its outer side has the card's radius.
        val radius = BeidRadius.nowCard.toPx() - width / 2
        val dashes = floatArrayOf(BeidSize.nowCardDash.toPx(), BeidSize.nowCardDashGap.toPx())
        drawRoundRect(
            color = color,
            topLeft = Offset(width / 2, width / 2),
            size = Size(size.width - width, size.height - width),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(
                width = width,
                pathEffect = if (border == NowStateCardStyle.Border.Dashed) {
                    PathEffect.dashPathEffect(dashes)
                } else {
                    null
                },
            ),
        )
    }
}
