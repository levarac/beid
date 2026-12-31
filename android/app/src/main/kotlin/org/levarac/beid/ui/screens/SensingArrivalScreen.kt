package org.levarac.beid.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.UUID
import kotlin.math.cos
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.levarac.beid.R
import org.levarac.beid.sensing.SensingOpening
import org.levarac.beid.shared.sensing.ArrivalDot
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.shared.sensing.ArrivalStage
import org.levarac.beid.shared.sensing.arrivalRadius
import org.levarac.beid.ui.designsystem.STATE_CONTENT_MAX_WIDTH
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

@Composable
internal fun SensingArrivalScreen(
    opening: SensingOpening,
    stage: ArrivalStage,
    eventName: String?,
    modifier: Modifier = Modifier,
) {
    val (title, body) = when (stage) {
        ArrivalStage.LOOKING -> R.string.sensing_arrival_looking_title to R.string.now_state_stay_nearby
        ArrivalStage.NOBODY_YET -> R.string.sensing_arrival_nobody_title to R.string.sensing_arrival_nobody_body
        ArrivalStage.CREATED -> R.string.sensing_arrival_created_title to R.string.sensing_arrival_created_body
        ArrivalStage.FINISHED -> R.string.sensing_saved_title to R.string.sensing_arrival_finished_body
    }
    val finished = stage == ArrivalStage.FINISHED
    val colors = BeidTheme.colors
    val ink = if (finished) colors.textPrimary else colors.labelOnActionPrimary
    val secondary = if (finished) colors.textSecondary else colors.textSecondaryOnInk
    val haptics = LocalHapticFeedback.current
    var previous by remember(opening) { mutableStateOf(stage) }
    LaunchedEffect(stage) {
        if (stage == ArrivalStage.CREATED && previous != stage) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        previous = stage
    }
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val fieldSize = minOf(392.dp, maxHeight * 0.55f, maxWidth - BeidSpacing.pageMargin * 2).coerceAtLeast(0.dp)
        Column(
            Modifier.widthIn(max = STATE_CONTENT_MAX_WIDTH).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.m),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
        ) {
            if (eventName != null) Text(eventName, style = BeidFont.Library.body15.textStyle, color = secondary)
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(stringResource(title), Modifier.semantics { heading() }, color = ink,
                    style = BeidFont.Library.display46.textStyle)
                Text(stringResource(body), color = secondary, style = BeidFont.Library.body15.textStyle)
            }
            val field = Modifier.align(Alignment.CenterHorizontally).size(fieldSize)
            if (finished) {
                opening.frame()?.let { RingsCanvas(it, ink, stored = true, modifier = field.pictureLabel()) }
            } else {
                MovingRings(opening, ink, stage == ArrivalStage.CREATED, field)
            }
        }
    }
}

/** Frames are sampled from the session clock, never counted or replayed in the view. */
@Composable
private fun MovingRings(opening: SensingOpening, ink: Color, stored: Boolean, modifier: Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var frame by remember(opening) { mutableStateOf(opening.frame()) }
    LaunchedEffect(opening, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                frame = opening.frame()
                delay(if (frame?.motion == 0.0) 1_000L else 33L)
            }
        }
    }
    frame?.let { RingsCanvas(it, ink, stored, modifier) }
}

/** Key both the pending read and its value by Record, including while navigating between Records. */
@Composable
internal fun firstMomentsFor(opening: SensingOpening?, id: UUID?): ArrivalFrame? {
    if (opening == null || id == null) return null
    val latest by opening.picture.collectAsState()
    latest?.takeIf { it.first == id }?.let { return it.second }
    return key(opening, id) {
        produceState<ArrivalFrame?>(null) { value = opening.load(id) }.value
    }
}

@Composable
internal fun FirstMoments(picture: ArrivalFrame, onInk: Boolean = false) {
    val ink = if (onInk) BeidTheme.colors.labelOnActionPrimary else BeidTheme.colors.textPrimary
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val label = stringResource(R.string.record_opening_title)
        val mono = BeidFont.Library.labelMono11
        Text(mono.cased(label), Modifier.semantics {
            heading()
            contentDescription = label
        }, style = mono.textStyle, color = ink)
        RingsCanvas(picture, ink, stored = true, modifier = Modifier.size(180.dp).pictureLabel(), fit = true)
    }
}

@Composable
private fun Modifier.pictureLabel(): Modifier {
    val label = stringResource(R.string.record_opening_title)
    return testTag("firstRings.picture").semantics {
        contentDescription = label
        role = Role.Image
    }
}

@Composable
private fun RingsCanvas(frame: ArrivalFrame, ink: Color, stored: Boolean, modifier: Modifier, fit: Boolean = false) {
    val green = BeidTheme.colors.statusOn
    val ground = if (ink == BeidTheme.colors.textPrimary) BeidTheme.colors.surfaceCanvas else BeidTheme.colors.actionPrimary
    Canvas(modifier) {
        val extent = if (fit) arrivalRadius(frame.rings.lastIndex).toFloat() + 0.055f else 1f
        val radius = size.minDimension / 2 / extent
        val unit = radius / 196
        fun point(dot: ArrivalDot) = center + Offset(dot.x.toFloat(), dot.y.toFloat()) * radius
        frame.rings.forEachIndexed { index, opacity ->
            drawCircle(ink, radius * arrivalRadius(index).toFloat(), alpha = opacity.toFloat(),
                style = Stroke(if (opacity > 0.4) 1.5.dp.toPx() else 0.75.dp.toPx()))
        }
        for (dot in frame.dots) {
            val inner = frame.dots[dot.previous ?: continue]
            // Fade a moving chord before it can pass through this device.
            val visibility = if (frame.motion == 0.0) 1.0 else
                ((cos(dot.angle - inner.angle) + 0.8) / 0.3).coerceIn(0.0, 1.0)
            drawLine(ink, point(inner), point(dot), 0.75.dp.toPx(), alpha = (0.35 * dot.appearance * visibility).toFloat())
        }
        if (frame.motion > 0) {
            repeat(2) {
                val progress = ((frame.waveSeconds / 2.4 + it * 0.5) % 1).toFloat()
                drawCircle(if (stored) green else ink, (13 + 62 * progress) * unit,
                    alpha = 0.7f * (1 - progress) * (1 - progress), style = Stroke(1.2f * unit))
            }
        } else if (stored) drawCircle(green, 18 * unit, style = Stroke(1.5f * unit))
        for (dot in frame.dots + frame.drifters) {
            if (dot.hollow) {
                drawCircle(ink, 3.5f * unit, point(dot), alpha = 0.65f, style = Stroke(1.2f * unit))
            } else {
                if (frame.motion > 0) {
                    for (i in 1..8) {
                        val tail = dot.copy(angle = dot.angle - i * 0.035 * frame.motion)
                        drawCircle(ink, 1.8f * unit, point(tail), alpha = (9 - i) * 0.025f)
                    }
                }
                drawCircle(ink, (3 + 2 * dot.appearance.toFloat()) * unit, point(dot))
            }
        }
        drawCircle(ink, 21 * unit, alpha = 0.05f)
        drawCircle(ink, 13 * unit)
        drawCircle(ground, 2 * unit)
    }
}
