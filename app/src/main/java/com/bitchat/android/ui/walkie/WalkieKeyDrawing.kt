package com.bitchat.android.ui.walkie

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

private val WellRadius = 34.dp
private val DiscDiameter = 104.dp

/** The hairline time ring around the disc. */
private val RingGap = 11.dp
private val RingThickness = 2.dp

/** How far the glow reaches past the disc at full voice. */
private val GlowReach = 30.dp
private val FlatHaloReach = 22.dp

/** The disc sits a little above centre to leave room for the hint underneath. */
internal val DiscLift = 9.dp

/** How much the disc gives under the thumb: a flat key presses in, it does not sink. */
private const val PRESS_SCALE = 0.05f

internal fun DrawScope.drawKey(
    colors: WalkieDeckColors,
    accent: Color,
    travel: Float,
    lit: Float,
    cancel: Float,
    level: Float,
    progress: Float,
    ring: Float,
    breath: Float,
    climb: Float,
    sent: Float,
    shake: Float
) {
    val wellRadius = CornerRadius(WellRadius.toPx())
    val center = Offset(size.width / 2f, size.height / 2f - DiscLift.toPx())
    val radius = DiscDiameter.toPx() / 2f
    val tint = lerp(accent, colors.cancel, cancel)

    // The panel: flat, with a hairline rim. Nothing about it pretends to be deep.
    drawRoundRect(color = colors.well, cornerRadius = wellRadius)
    val wellPath = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, wellRadius)) }
    clipPath(wellPath) {
        // Sent: a ring leaves the disc and fades, like a ripple off a dropped stone.
        if (sent < 1f) {
            drawCircle(
                color = accent.copy(alpha = 0.5f * (1f - sent)),
                radius = radius + 60.dp.toPx() * sent,
                center = center,
                style = Stroke(width = 2.dp.toPx() * (1f - sent * 0.5f))
            )
        }
    }
    drawRoundRect(color = colors.wellRim, cornerRadius = wellRadius, style = Stroke(width = 1.dp.toPx()))

    translate(left = shake) {
        // Behind the disc, light (or a plain halo in Paper) swells with the voice. It is the level meter.
        val glow = lit * (0.45f + 0.55f * level.coerceIn(0f, 1f)) + cancel * 0.6f
        if (glow > 0.01f && colors.isFlat) {
            drawCircle(
                color = tint.copy(alpha = 0.14f * maxOf(lit, cancel).coerceIn(0f, 1f)),
                radius = radius + RingGap.toPx() + FlatHaloReach.toPx() * level.coerceIn(0f, 1f) * lit,
                center = center
            )
        } else if (glow > 0.01f) {
            val reach = radius + GlowReach.toPx() * (0.55f + 0.45f * level.coerceIn(0f, 1f) * lit + 0.2f * cancel)
            drawCircle(
                brush = Brush.radialGradient(
                    0f to tint.copy(alpha = (if (colors.isDark) 0.5f else 0.35f) * glow),
                    (radius / reach) to tint.copy(alpha = (if (colors.isDark) 0.38f else 0.26f) * glow),
                    1f to Color.Transparent,
                    center = center,
                    radius = reach
                ),
                radius = reach,
                center = center
            )
        }

        // Time ring: always there as a hairline; on air the remaining part lights and drains clockwise.
        val ringRadius = radius + RingGap.toPx()
        val ringTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
        val ringSize = Size(ringRadius * 2f, ringRadius * 2f)
        drawCircle(
            color = lerp(colors.ring, colors.cancel.copy(alpha = 0.35f), cancel),
            radius = ringRadius,
            center = center,
            style = Stroke(width = RingThickness.toPx())
        )
        val remaining = 360f * (1f - progress) * (1f - cancel)
        if (remaining > 0.5f && ring > 0f) {
            drawArc(
                color = accent.copy(alpha = accent.alpha * ring),
                startAngle = -90f + 360f * progress,
                sweepAngle = remaining,
                useCenter = false,
                topLeft = ringTopLeft,
                size = ringSize,
                style = Stroke(width = RingThickness.toPx() + 0.4.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // The disc: one flat colour. It gives a little under the thumb and springs back.
        val discRadius = radius * (1f - PRESS_SCALE * travel)
        val fill = lerp(lerp(colors.disc, accent, lit), colors.cancel, cancel)
        drawCircle(color = fill, radius = discRadius, center = center)
        val rimAlpha = (1f - lit).coerceAtLeast(0f) * (1f - cancel)
        if (rimAlpha > 0.01f) {
            drawCircle(
                color = colors.discRim.copy(alpha = colors.discRim.alpha * rimAlpha),
                radius = discRadius - 0.5.dp.toPx(),
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
        }

        // The glyph: a microphone, which gives way to climbing chevrons when a release would cancel.
        val litInk = colors.glyphLit ?: lerp(accent, Color.Black, 0.8f)
        val ink = lerp(colors.glyph.copy(alpha = if (colors.isFlat) 1f else 0.75f + 0.25f * breath), litInk, lit)
        if (cancel < 0.99f) drawMic(ink.copy(alpha = ink.alpha * (1f - cancel)), center)
        if (cancel > 0.01f) drawChevrons(colors.glyphCancel.copy(alpha = 0.9f * cancel), center, climb)
    }
}

/** A microphone outline in the manner of `PaperIcons.Mic`: a capsule in a cradle on a short stand. */
private fun DrawScope.drawMic(color: Color, center: Offset) {
    val stroke = 2.dp.toPx()
    val capsuleWidth = 10.dp.toPx()
    val capsuleHeight = 17.dp.toPx()
    val top = center.y - 14.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - capsuleWidth / 2f, top),
        size = Size(capsuleWidth, capsuleHeight),
        cornerRadius = CornerRadius(capsuleWidth / 2f),
        style = Stroke(width = stroke)
    )
    val cradle = 8.5.dp.toPx()
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(center.x - cradle, top + capsuleHeight - cradle * 1.25f),
        size = Size(cradle * 2f, cradle * 2f),
        style = Stroke(width = stroke, cap = StrokeCap.Round)
    )
    val stemTop = top + capsuleHeight + cradle * 0.75f
    val stemBottom = stemTop + 4.dp.toPx()
    drawLine(color, Offset(center.x, stemTop), Offset(center.x, stemBottom), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(
        color,
        Offset(center.x - 5.dp.toPx(), stemBottom),
        Offset(center.x + 5.dp.toPx(), stemBottom),
        strokeWidth = stroke,
        cap = StrokeCap.Round
    )
}

/** Two chevrons pointing up, brightening one after the other: the way out is up. */
private fun DrawScope.drawChevrons(color: Color, center: Offset, climb: Float) {
    val halfWidth = 10.dp.toPx()
    val rise = 7.dp.toPx()
    for (index in 0..1) {
        val y = center.y + 8.dp.toPx() - index * 12.dp.toPx()
        val pulse = 0.35f + 0.65f * (0.5f + 0.5f * sin(((climb - index * 0.25f) * 2f * PI).toFloat()))
        val path = Path().apply {
            moveTo(center.x - halfWidth, y)
            lineTo(center.x, y - rise)
            lineTo(center.x + halfWidth, y)
        }
        drawPath(
            path = path,
            color = color.copy(alpha = color.alpha * pulse),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
