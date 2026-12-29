package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import org.levarac.beid.ui.theme.BeidTheme

/**
 * The welcome mark of iOS's
 * `ios/Beid/DesignSystem/Illustrations.xcassets` SVG assets, drawn with
 * [BeidTheme.colors] tokens. The iOS SVG still carries its pre-Flat 2b hex
 * color, which no longer matches a token — see the glyph's note. The other
 * iOS assets are not ported, because no Android screen would draw them.
 *
 * **Reproduction, not import.** A VectorDrawable port would have a
 * one-to-one, diffable correspondence to the iOS SVG file. This is instead
 * a from-scratch [Canvas] redraw of the same primitives: if the iOS SVG
 * changes, nothing here goes stale automatically — a human has to notice
 * and re-transcribe these constants by hand. This is a deliberate,
 * accepted cost (see the beid#338 PR description), chosen because the
 * source SVG is only circle/line primitives (no bezier paths, so no
 * arc-flag transcription risk), and redrawing with a theme token keeps
 * raw colors out of composables.
 *
 * All coordinates below are transcribed directly from the source SVG's
 * `viewBox="0 0 200 200"`. Each [Canvas] scales by `s = size.minDimension /
 * ViewBoxSize` and multiplies every transcribed coordinate/stroke-width by
 * `s`, so the drawing fills whatever box the caller's [Canvas] modifier
 * gives it. `Modifier.fillMaxSize(0.68f)` mirrors iOS's `BeidGlyph`, whose
 * `.padding(size * 0.16)` on all four sides leaves the same 68%-of-box
 * drawing area (`1 - 2 * 0.16 = 0.68`).
 */
private const val ViewBoxSize = 200f

/** A transcribed SVG `<line x1 y1 x2 y2>` in view-box units, pre-scale. */
private data class Segment(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/**
 * Ports iOS's `welcome-mark` illustration
 * (`ios/Beid/DesignSystem/Illustrations.xcassets/welcome-mark.imageset/welcome-mark.svg`
 * — a compass/dial mark. Color: [BeidTheme.colors.actionPrimary] (Library
 * `ink`, `#0B0B0F`; the iOS SVG still uses the pre-Flat 2b `#2A2E33`). Formerly WelcomeScreen's mark; Flat 2b replaced it with the
 * `welcome_figma_sample_sigil` drawable, so it has no production caller now.
 */
private object WelcomeMarkGeometry {
    const val Center = 100f
    const val OuterRingRadius = 70f
    const val OuterRingStrokeWidth = 2f
    const val InnerRingRadius = 44f
    const val InnerRingStrokeWidth = 1f
    const val InnerRingAlpha = 0.35f
    const val CardinalTickStrokeWidth = 2f
    const val MinorTickStrokeWidth = 1.5f
    const val NeedleStrokeWidth = 2.5f
    const val PivotRadius = 4f

    // Cardinal ticks (longer).
    val cardinalTicks = listOf(
        Segment(100f, 30f, 100f, 42f),
        Segment(100f, 170f, 100f, 158f),
        Segment(30f, 100f, 42f, 100f),
        Segment(170f, 100f, 158f, 100f),
    )

    // Minor ticks, every 30 degrees.
    val minorTicks = listOf(
        Segment(135f, 39.4f, 132f, 44.6f),
        Segment(160.6f, 65f, 155.4f, 68f),
        Segment(160.6f, 135f, 155.4f, 132f),
        Segment(135f, 160.6f, 132f, 155.4f),
        Segment(65f, 160.6f, 68f, 155.4f),
        Segment(39.4f, 135f, 44.6f, 132f),
        Segment(39.4f, 65f, 44.6f, 68f),
        Segment(65f, 39.4f, 68f, 44.6f),
    )

    const val NeedleEndX = 128f
    const val NeedleEndY = 51.5f
    const val TailEndX = 91f
    const val TailEndY = 115.6f
}

@Composable
fun WelcomeMarkGlyph() {
    val color = BeidTheme.colors.actionPrimary
    Canvas(modifier = Modifier.fillMaxSize(0.68f)) {
        val s = size.minDimension / ViewBoxSize
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val center = p(WelcomeMarkGeometry.Center, WelcomeMarkGeometry.Center)

        drawCircle(
            color = color,
            radius = WelcomeMarkGeometry.OuterRingRadius * s,
            center = center,
            style = Stroke(width = WelcomeMarkGeometry.OuterRingStrokeWidth * s),
        )
        drawCircle(
            color = color,
            radius = WelcomeMarkGeometry.InnerRingRadius * s,
            center = center,
            alpha = WelcomeMarkGeometry.InnerRingAlpha,
            style = Stroke(width = WelcomeMarkGeometry.InnerRingStrokeWidth * s),
        )

        WelcomeMarkGeometry.cardinalTicks.forEach { tick ->
            drawLine(
                color = color,
                start = p(tick.x1, tick.y1),
                end = p(tick.x2, tick.y2),
                strokeWidth = WelcomeMarkGeometry.CardinalTickStrokeWidth * s,
            )
        }
        WelcomeMarkGeometry.minorTicks.forEach { tick ->
            drawLine(
                color = color,
                start = p(tick.x1, tick.y1),
                end = p(tick.x2, tick.y2),
                strokeWidth = WelcomeMarkGeometry.MinorTickStrokeWidth * s,
            )
        }

        drawLine(
            color = color,
            start = center,
            end = p(WelcomeMarkGeometry.NeedleEndX, WelcomeMarkGeometry.NeedleEndY),
            strokeWidth = WelcomeMarkGeometry.NeedleStrokeWidth * s,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = center,
            end = p(WelcomeMarkGeometry.TailEndX, WelcomeMarkGeometry.TailEndY),
            strokeWidth = WelcomeMarkGeometry.NeedleStrokeWidth * s,
            cap = StrokeCap.Round,
        )

        drawCircle(color = color, radius = WelcomeMarkGeometry.PivotRadius * s, center = center)
    }
}
