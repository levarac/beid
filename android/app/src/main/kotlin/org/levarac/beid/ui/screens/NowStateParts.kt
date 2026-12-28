package org.levarac.beid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt
import org.levarac.beid.R
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.NowStateCardStyle
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The vertical rhythm every Now state view shares, and ink as the color of its
 * page text whatever surrounds the view. A card inside sets its own foreground.
 */
@Composable
internal fun NowStateColumn(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    CompositionLocalProvider(LocalContentColor provides BeidTheme.colors.textPrimary) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
            content = content,
        )
    }

/** iOS `stateHeading`: what Now is doing, as an accessibility heading. */
@Composable
internal fun NowStateHeadline(kind: NowStateKind) = Text(
    text = stringResource(nowHeadline(kind)),
    style = BeidFont.Library.display46.textStyle,
    color = BeidTheme.colors.textPrimary,
    modifier = Modifier.semantics { heading() },
)

/**
 * A `Title/19` line in the color of what it sits on: the card's foreground, or
 * ink on the page. [isHeading] marks the few that iOS makes headings.
 */
@Composable
internal fun NowStateTitle(text: String, isHeading: Boolean = false) = Text(
    text = text,
    style = BeidFont.Library.title19.textStyle,
    modifier = if (isHeading) Modifier.semantics { heading() } else Modifier,
)

/** iOS `instructionTile`: what to do now, as plain text with no fill or border. */
@Composable
internal fun NowStateInstruction(title: String, body: String) = Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
) {
    NowStateTitle(title)
    Text(body, style = BeidFont.Library.body13.textStyle, color = BeidTheme.colors.textSecondary)
}

@Composable
internal fun NowStatePrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = BeidPrimaryButton(
    text = text,
    modifier = modifier,
    containerColor = BeidTheme.colors.actionPrimary,
    contentColor = BeidTheme.colors.labelOnActionPrimary,
    onClick = onClick,
)

/** iOS `detailsButton`: a full-width row in the card's foreground color, with a silent chevron. */
@Composable
internal fun NowStateDetailsButton(onClick: () -> Unit) = Row(
    modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = BeidSpacing.xxl)
        .clickable(role = Role.Button, onClick = onClick),
    horizontalArrangement = Arrangement.spacedBy(BeidSpacing.m),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(
        text = stringResource(R.string.now_state_open_details),
        style = BeidFont.Library.title16.textStyle,
        modifier = Modifier.weight(1f),
    )
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        modifier = Modifier.size(symbolSize()),
    )
}

/**
 * The status symbols of the Now state card, DESIGN.md's narrow exception to §12's
 * no-icons rule. Each only repeats the words beside it, so all are silent.
 */
internal enum class NowStateSymbol { Listening, Search, Circle, Diamond, Warning, Check }

/** SF Symbols beside text take the 17 pt body size and grow with it; so does this. */
@Composable
private fun symbolSize(): Dp = with(LocalDensity.current) { BeidFont.Library.title17.sizeSp.sp.toDp() }

@Composable
internal fun NowStateSymbolMark(symbol: NowStateSymbol, tint: Color = LocalContentColor.current) {
    val size = symbolSize()
    val icon = when (symbol) {
        NowStateSymbol.Listening -> Icons.Filled.Sensors
        NowStateSymbol.Search -> Icons.Filled.Search
        NowStateSymbol.Warning -> Icons.Filled.Warning
        NowStateSymbol.Check -> Icons.Filled.CheckCircle
        NowStateSymbol.Circle -> return Box(Modifier.size(size).background(tint, CircleShape))
        // A square on its corner, sized so that its diagonal is the symbol's width.
        NowStateSymbol.Diamond -> return Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Box(Modifier.size(size / sqrt(2f)).rotate(45f).background(tint, RectangleShape))
        }
    }
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(size))
}

/** A card's status line: a silent symbol, when the state has one, and the words that name the state. */
@Composable
internal fun NowStateStatusLabel(
    text: String,
    symbol: NowStateSymbol?,
    style: NowStateCardStyle,
    /** iOS dims the symbol, never the words, while sensing is paused. */
    dimsSymbol: Boolean = false,
) {
    val colors = BeidTheme.colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) {
            NowStateSymbolMark(symbol, if (dimsSymbol) style.secondary(colors) else style.foreground(colors))
        }
        NowStyledText(text = text, style = BeidFont.Library.labelMono11, color = style.foreground(colors))
    }
}

/**
 * iOS `listeningStrip`'s `ViewThatFits`: the status and the time share a row
 * while both fit on one line; otherwise the status wraps beside the symbol and
 * the time goes below it. Each slot draws one element.
 */
@Composable
internal fun NowStateStatusAndTime(
    symbol: @Composable () -> Unit,
    status: @Composable () -> Unit,
    time: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) = Layout(
    content = {
        symbol()
        status()
        time()
    },
    modifier = modifier.fillMaxWidth(),
) { (symbolItem, statusItem, timeItem), constraints ->
    val gap = BeidSpacing.s.roundToPx()
    val width = constraints.maxWidth
    val mark = symbolItem.measure(Constraints())
    val textStart = mark.width + gap
    // The trailing time keeps a gap on both sides of the flexible space before it, as in iOS's HStack.
    val oneRow = textStart + statusItem.maxIntrinsicWidth(Constraints.Infinity) + 2 * gap +
        timeItem.maxIntrinsicWidth(Constraints.Infinity)
    if (oneRow <= width) {
        val statusText = statusItem.measure(Constraints())
        val timeText = timeItem.measure(Constraints())
        val height = maxOf(mark.height, statusText.height, timeText.height)
        layout(width, height) {
            mark.placeRelative(0, (height - mark.height) / 2)
            statusText.placeRelative(textStart, (height - statusText.height) / 2)
            timeText.placeRelative(width - timeText.width, (height - timeText.height) / 2)
        }
    } else {
        val beside = Constraints(maxWidth = maxOf(0, width - textStart))
        val statusText = statusItem.measure(beside)
        val timeText = timeItem.measure(beside)
        val timeTop = statusText.height + BeidSpacing.xs.roundToPx()
        layout(width, maxOf(mark.height, timeTop + timeText.height)) {
            mark.placeRelative(0, 0)
            statusText.placeRelative(textStart, 0)
            timeText.placeRelative(textStart, timeTop)
        }
    }
}

/**
 * From this font scale the metrics always stack. iOS stacks them at its
 * accessibility text sizes, which start at 1.65 times the default; its largest
 * ordinary size, 1.35 times, keeps the row.
 */
private const val STACKED_METRICS_FONT_SCALE = 1.5f

/**
 * iOS `metricLayout`: the known figures in a row, or stacked at large text
 * sizes and wherever a row would have to break a figure or a word.
 */
@Composable
internal fun NowStateMetricGroup(metrics: NowStateMetrics, style: NowStateCardStyle) {
    val shown = listOfNotNull(
        metrics.recentDevices?.let { Triple("recent", it.toString(), R.string.now_state_metric_recent) },
        metrics.totalDevices?.let {
            Triple("total", it.toString(), if (it == 1) R.string.now_state_metric_total_one else R.string.now_state_metric_total)
        },
        Triple("elapsed", formatElapsed(metrics.elapsedSeconds), R.string.now_state_metric_elapsed),
    )
    val alwaysStacks = LocalDensity.current.fontScale >= STACKED_METRICS_FONT_SCALE
    val color = style.foreground(BeidTheme.colors)
    Layout(
        content = {
            for ((name, value, label) in shown) {
                Column(
                    modifier = Modifier.testTag(NowStateTestTags.metric(name)),
                    verticalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
                ) {
                    // A time can break at its colon, so its narrowest width is asked to be its full width.
                    NowStyledText(
                        value,
                        BeidFont.Library.displayNumber40,
                        color,
                        Modifier.width(IntrinsicSize.Max),
                    )
                    NowStyledText(stringResource(label), BeidFont.Library.labelMono10, color)
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { items, constraints ->
        val width = constraints.maxWidth
        val gap = BeidSpacing.xl.roundToPx()
        val free = width - gap * (items.size - 1)
        val narrowest = items.map { it.minIntrinsicWidth(Constraints.Infinity) }
        val widest = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        if (alwaysStacks || narrowest.sum() > free) {
            val stackGap = BeidSpacing.l.roundToPx()
            val placed = items.map { it.measure(Constraints(maxWidth = width)) }
            layout(width, placed.sumOf { it.height } + stackGap * (placed.size - 1)) {
                var y = 0
                for (item in placed) {
                    item.placeRelative(0, y)
                    y += item.height + stackGap
                }
            }
        } else {
            // Each keeps its figure and its longest word whole; what is left goes to the labels that would like more.
            val spare = free - narrowest.sum()
            val wanted = widest.sum() - narrowest.sum()
            val placed = items.mapIndexed { index, item ->
                val extra = if (wanted <= spare) {
                    widest[index] - narrowest[index]
                } else {
                    (widest[index] - narrowest[index]) * spare / wanted
                }
                item.measure(Constraints(maxWidth = narrowest[index] + extra))
            }
            layout(width, placed.maxOf { it.height }) {
                var x = 0
                for (item in placed) {
                    item.placeRelative(x, 0)
                    x += item.width + gap
                }
            }
        }
    }
}
