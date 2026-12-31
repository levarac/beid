package org.levarac.beid.venue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import org.levarac.beid.R
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTextStyle
import org.levarac.beid.ui.theme.BeidTheme

/** Android's minimum touch target. */
private val MinHitTarget = BeidSpacing.xxl

/** iOS stacks at its accessibility text sizes, which begin at about 1.65 times the normal size. */
private const val StackedRowFontScale = 1.65f

/** [style]'s case is only drawn. TalkBack gets [text] as it is written and does not spell capitals. */
@Composable
internal fun VenueText(
    text: String,
    style: BeidTextStyle,
    modifier: Modifier = Modifier,
    color: Color = BeidTheme.colors.textPrimary,
) {
    val spoken = if (style.isUppercase) Modifier.semantics { contentDescription = text } else Modifier
    Text(style.cased(text), modifier = modifier.then(spoken), style = style.textStyle, color = color)
}

/**
 * A label and its value, as iOS's `keyValueRow`. The label stands above the value at large font
 * sizes, and at any size if a word of it does not fit beside the value.
 *
 * TalkBack reads [spoken] for the whole row. If it is null, [value] is a control that speaks for itself.
 */
@Composable
internal fun VenueRow(
    label: String,
    tag: String,
    spoken: String?,
    announcesChanges: Boolean = false,
    value: @Composable () -> Unit,
) {
    val alwaysStacked = LocalDensity.current.fontScale >= StackedRowFontScale
    val semantics = if (spoken == null) Modifier else {
        Modifier.testTag(tag).clearAndSetSemantics {
            contentDescription = spoken
            if (announcesChanges) liveRegion = LiveRegionMode.Polite
        }
    }
    Column(semantics) {
        Layout(
            contents = listOf(
                {
                    Text(
                        BeidFont.Library.labelMono10.cased(label),
                        style = BeidFont.Library.labelMono10.textStyle,
                        color = BeidTheme.colors.textSecondary,
                        modifier = Modifier.testTag("$tag-label").then(
                            if (spoken == null) Modifier.clearAndSetSemantics {} else Modifier,
                        ),
                    )
                },
                { Box(Modifier.testTag("$tag-value")) { value() } },
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = MinHitTarget),
        ) { (labels, values), constraints ->
            val width = constraints.maxWidth
            val besideValue = width - BeidSpacing.s.roundToPx() -
                values.single().maxIntrinsicWidth(Constraints.Infinity)
            val stacked = alwaysStacked || labels.single().minIntrinsicWidth(Constraints.Infinity) > besideValue
            val placedLabel = labels.single().measure(Constraints(maxWidth = if (stacked) width else besideValue))
            val placedValue = values.single().measure(Constraints(maxWidth = width))
            val gap = if (stacked) BeidSpacing.xs.roundToPx() else 0
            val content = if (stacked) {
                placedLabel.height + gap + placedValue.height + 2 * gap
            } else {
                maxOf(placedLabel.height, placedValue.height)
            }
            val height = maxOf(content, constraints.minHeight)
            layout(width, height) {
                if (stacked) {
                    val top = (height - placedLabel.height - gap - placedValue.height) / 2
                    placedLabel.placeRelative(0, top)
                    placedValue.placeRelative(0, top + placedLabel.height + gap)
                } else {
                    placedLabel.placeRelative(0, (height - placedLabel.height) / 2)
                    placedValue.placeRelative(width - placedValue.width, (height - placedValue.height) / 2)
                }
            }
        }
        HorizontalDivider(thickness = BeidSize.hairline, color = BeidTheme.colors.strokeHairline)
    }
}

/** A row whose value is text. [spokenValue] is the whole value if [value] is a shortened one. */
@Composable
internal fun VenueTextRow(label: String, value: String, tag: String, spokenValue: String = value) {
    VenueRow(label, tag, stringResource(R.string.venue_row_spoken, label, spokenValue)) {
        VenueText(value, BeidFont.Library.labelMono11Time)
    }
}

@Composable
internal fun VenueDot(color: Color) {
    Box(Modifier.size(BeidSize.statusDot).background(color, CircleShape))
}

/** A title and a sentence that TalkBack reads together. The dot only repeats what the title says. */
@Composable
internal fun VenueOutcome(
    title: String,
    message: String,
    tag: String,
    modifier: Modifier = Modifier,
    dotColor: Color = BeidTheme.colors.statusOff,
) {
    val spoken = stringResource(R.string.venue_outcome_spoken, title, message)
    Column(
        modifier = modifier.testTag(tag).clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VenueDot(dotColor)
            VenueText(title, BeidFont.Library.labelMono10)
        }
        VenueText(message, BeidFont.Library.body13, color = BeidTheme.colors.textSecondary)
    }
}

/** A full-width row with an arrow, as iOS's `textAction`. */
@Composable
internal fun VenueActionRow(title: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) BeidTheme.colors.textPrimary else BeidTheme.colors.textSecondary
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().testTag(tag)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .heightIn(min = MinHitTarget),
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VenueText(title, BeidFont.Library.title15, Modifier.weight(1f), color)
            Arrow(color)
        }
        HorizontalDivider(thickness = BeidSize.hairline, color = BeidTheme.colors.strokeHairline)
    }
}

/** A small text control in capitals, as iOS's `BeidTextControlLabel`. */
@Composable
internal fun VenueTextControl(
    title: String,
    tag: String,
    modifier: Modifier = Modifier,
    spoken: String = title,
    color: Color = BeidTheme.colors.textPrimary,
    hasArrow: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier.testTag(tag)
            .defaultMinSize(minWidth = MinHitTarget, minHeight = MinHitTarget)
            .clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            BeidFont.Library.labelMono11.cased(title),
            style = BeidFont.Library.labelMono11.textStyle,
            color = color,
            modifier = Modifier.semantics { contentDescription = spoken },
        )
        if (hasArrow) Arrow(color)
    }
}

@Composable
private fun Arrow(color: Color) {
    Text(
        "→",
        style = BeidFont.Library.labelMono11.textStyle,
        color = color,
        modifier = Modifier.clearAndSetSemantics {},
    )
}
