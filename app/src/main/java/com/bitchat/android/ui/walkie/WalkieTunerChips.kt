package com.bitchat.android.ui.walkie

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private val ChipHeight = 28.dp
private val ChipGap = 10.dp
private val ChipPadStart = 9.dp
private val ChipPadEnd = 12.dp
private val SignalSlot = 9.dp
private val SignalGap = 6.dp
private val LockSlot = 11.dp
private val LabelMaxWidth = 116.dp
private val GhostWidth = 42.dp

/** Empty slots drawn on each side while no one else is around. */
private const val GHOST_SLOTS = 2

/** The rail laid out: each chip's measured name and width, and where it rests. */
internal class TunerLayout(
    val layouts: List<TextLayoutResult>,
    val widths: FloatArray,
    val stops: FloatArray
)

@Composable
internal fun rememberTunerLayout(stations: List<TunerStation>, colors: WalkieDeckColors): TunerLayout {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember(colors.nameFont) {
        // The sans sets narrower than the mono, so it can stand a size larger.
        TextStyle(
            fontFamily = colors.nameFont,
            fontWeight = if (colors.isFlat) FontWeight.Medium else FontWeight.SemiBold,
            fontSize = if (colors.isFlat) 13.sp else 12.sp
        )
    }

    // Chips are as wide as their names, so the rail is laid out before it is drawn.
    val labels = stations.map { it.label }
    val layouts: List<TextLayoutResult> = remember(labels, labelStyle, density) {
        val maxWidth = with(density) { LabelMaxWidth.roundToPx() }
        labels.map { label ->
            textMeasurer.measure(
                text = label,
                style = labelStyle,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                maxLines = 1,
                constraints = Constraints(maxWidth = maxWidth)
            )
        }
    }
    val privacy = stations.map { it.isPrivate }
    val widths = remember(layouts, privacy, density) {
        with(density) {
            FloatArray(layouts.size) { i ->
                ChipPadStart.toPx() + SignalSlot.toPx() + SignalGap.toPx() + layouts[i].size.width +
                    (if (privacy[i]) LockSlot.toPx() else 0f) + ChipPadEnd.toPx()
            }
        }
    }
    val stops = remember(widths, density) { TunerStops.centers(widths, with(density) { ChipGap.toPx() }) }
    return remember(layouts, widths, stops) { TunerLayout(layouts, widths, stops) }
}

internal fun DrawScope.drawChip(
    station: TunerStation,
    layout: TextLayoutResult,
    left: Float,
    width: Float,
    centerY: Float,
    tuned: Float,
    /** From the dot of a silent channel, 0, to the bars of one where someone talks, 1. */
    live: Float,
    alpha: Float,
    time: Float,
    colors: WalkieDeckColors
) {
    val height = ChipHeight.toPx()
    val top = centerY - height / 2f
    val radius = CornerRadius(height / 2f)
    // On the solid chip the dot is mixed toward the label, so any station's colour shows up.
    val tint = if (colors.chipTuned != null) {
        lerp(station.color, lerp(station.color, colors.chipTextTuned, 0.45f), tuned)
    } else {
        station.color
    }
    val dark = colors.isDark

    // Light spilling out of the tuned chip.
    if (tuned > 0.01f && !colors.isFlat) {
        for (ring in 1..3) {
            val spread = ring * 3.dp.toPx()
            drawRoundRect(
                color = tint.copy(alpha = (if (dark) 0.11f else 0.08f) * tuned * alpha / ring),
                topLeft = Offset(left - spread, top - spread),
                size = Size(width + spread * 2f, height + spread * 2f),
                cornerRadius = CornerRadius(radius.x + spread)
            )
        }
    }

    // A capsule at rest; when tuned it is solid, or glass filled with the station's colour.
    val fillTop = lerp(colors.chipFill, colors.chipTuned ?: tint.copy(alpha = if (dark) 0.36f else 0.24f), tuned)
    val fillBottom = lerp(colors.chipFill, colors.chipTuned ?: tint.copy(alpha = if (dark) 0.14f else 0.10f), tuned)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(fillTop.multiplyAlpha(alpha), fillBottom.multiplyAlpha(alpha)),
            startY = top,
            endY = top + height
        ),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = radius
    )
    drawRoundRect(
        color = lerp(colors.chipBorder, colors.chipTuned ?: tint.copy(alpha = 0.72f), tuned).multiplyAlpha(alpha),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = radius,
        style = Stroke(width = 1.dp.toPx())
    )
    if (tuned > 0.01f && !colors.isFlat) {
        // A glint along the top edge, as on curved glass.
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = (if (dark) 0.28f else 0.7f) * tuned * alpha),
                0.35f to Color.Transparent,
                startY = top,
                endY = top + height
            ),
            topLeft = Offset(left + 1.dp.toPx(), top + 1.dp.toPx()),
            size = Size(width - 2.dp.toPx(), height - 2.dp.toPx()),
            cornerRadius = CornerRadius(radius.x - 1.dp.toPx()),
            style = Stroke(width = 1.dp.toPx())
        )
    }

    // The signal: a lit dot, or dancing bars while someone is talking.
    val slotCenter = Offset(left + ChipPadStart.toPx() + SignalSlot.toPx() / 2f, centerY)
    if (live > 0f) {
        val barWidth = 1.8.dp.toPx()
        for (bar in 0..2) {
            val wave = abs(sin((time * 6f + bar * 0.37f) * PI.toFloat()))
            val barHeight = 3.dp.toPx() + 7.dp.toPx() * wave * live
            val x = slotCenter.x + (bar - 1) * 3.2.dp.toPx()
            drawLine(
                color = tint.copy(alpha = alpha * live),
                start = Offset(x, centerY - barHeight / 2f),
                end = Offset(x, centerY + barHeight / 2f),
                strokeWidth = barWidth,
                cap = StrokeCap.Round
            )
        }
    }
    if (live < 1f) {
        val dot = alpha * (1f - live)
        if (!colors.isFlat) drawCircle(tint.copy(alpha = 0.3f * dot), radius = 5.dp.toPx(), center = slotCenter)
        drawCircle(tint.copy(alpha = dot), radius = 3.dp.toPx(), center = slotCenter)
    }

    val textLeft = left + ChipPadStart.toPx() + SignalSlot.toPx() + SignalGap.toPx()
    val textColor = lerp(colors.chipText, colors.chipTextTuned, tuned)
    drawText(
        textLayoutResult = layout,
        color = textColor.copy(alpha = alpha),
        topLeft = Offset(textLeft, centerY - layout.size.height / 2f)
    )

    if (station.isPrivate) {
        drawLock(
            color = textColor.copy(alpha = 0.75f * alpha),
            left = textLeft + layout.size.width + 4.dp.toPx(),
            centerY = centerY
        )
    }
}

/** A small padlock: a shackle over a solid body. */
internal fun DrawScope.drawLock(color: Color, left: Float, centerY: Float) {
    val bodyWidth = 7.dp.toPx()
    val bodyHeight = 5.dp.toPx()
    val bodyTop = centerY - 0.5.dp.toPx()
    val shackle = 2.3.dp.toPx()
    drawArc(
        color = color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(left + bodyWidth / 2f - shackle, bodyTop - shackle * 1.3f + 0.5.dp.toPx()),
        size = Size(shackle * 2f, shackle * 2.6f),
        style = Stroke(width = 1.2.dp.toPx())
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(left, bodyTop),
        size = Size(bodyWidth, bodyHeight),
        cornerRadius = CornerRadius(1.dp.toPx())
    )
}

/** Dashed, softly pulsing slots on both sides of the only station: room for people to arrive. */
internal fun DrawScope.drawGhostSlots(
    colors: WalkieDeckColors,
    stationX: Float,
    stationWidth: Float,
    centerY: Float,
    time: Float,
    shown: Float
) {
    val width = GhostWidth.toPx()
    val height = ChipHeight.toPx() - 2.dp.toPx()
    val gap = ChipGap.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
    for (side in intArrayOf(-1, 1)) {
        for (slot in 0 until GHOST_SLOTS) {
            val distance = stationWidth / 2f + gap + width / 2f + slot * (width + gap)
            val x = stationX + side * distance
            val pulse = 0.5f + 0.5f * sin(((time - slot * 0.12f) * 2f * PI).toFloat())
            val alpha = (0.3f + 0.5f * pulse) * shown
            drawRoundRect(
                color = colors.ghost.copy(alpha = alpha),
                topLeft = Offset(x - width / 2f, centerY - height / 2f),
                size = Size(width, height),
                cornerRadius = CornerRadius(height / 2f),
                style = Stroke(width = 1.dp.toPx(), pathEffect = dash)
            )
            for (dot in -1..1) {
                drawCircle(
                    color = colors.ghost.copy(alpha = alpha),
                    radius = 1.2.dp.toPx(),
                    center = Offset(x + dot * 5.dp.toPx(), centerY)
                )
            }
        }
    }
}

private fun Color.multiplyAlpha(factor: Float): Color = copy(alpha = alpha * factor)
