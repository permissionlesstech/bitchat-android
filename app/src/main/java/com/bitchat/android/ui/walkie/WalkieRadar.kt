package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Faint echoes the sweep lights up as it passes: angle in degrees, distance as a share of range. */
private val Echoes = listOf(214f to 0.72f, 33f to 0.48f, 128f to 0.86f)

/** How wide the sweep's trailing light is, in degrees. */
private const val SWEEP_TAIL = 70f

/**
 * The screen while no one is in range: a slow radar sweep around you (the dot in the middle),
 * with faint echoes that flare as it passes and fade again, so an empty channel still looks like
 * it is listening. Drawn behind the waveform at [alpha]; [center] is the dot's height as a share
 * of the space. It moves up and shrinks where it would reach into the lowest [wordsHeight] pixels,
 * which large text can fill. [isFlat] draws it as ink on paper, without any glow.
 */
@Composable
internal fun WalkieRadar(
    alpha: () -> Float,
    beam: Color,
    you: Color,
    isFlat: Boolean,
    modifier: Modifier = Modifier,
    center: Float = 0.4f,
    wordsHeight: () -> Int = { 0 }
) {
    val spin = rememberInfiniteTransition(label = "walkieRadar")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3_600, easing = LinearEasing), RepeatMode.Restart),
        label = "walkieRadarAngle"
    )
    val breath by spin.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_800), RepeatMode.Reverse),
        label = "walkieRadarBreath"
    )

    Canvas(modifier) {
        val shown = alpha().coerceIn(0f, 1f)
        if (shown <= 0.01f) return@Canvas
        val room = (size.height - wordsHeight()).coerceAtLeast(0f)
        val range = minOf(size.width * 0.34f, size.height * 0.33f, room * 0.46f)
        val middle = Offset(size.width / 2f, min(size.height * center, room - range))

        // Range rings and a faint crosshair.
        for (ring in 1..3) {
            drawCircle(
                color = beam.copy(alpha = (if (ring == 3) 0.2f else 0.12f) * shown),
                radius = range * ring / 3f,
                center = middle,
                style = Stroke(width = 1.dp.toPx())
            )
        }
        drawLine(
            brush = Brush.verticalGradient(
                listOf(beam.copy(alpha = 0.12f * shown), Color.Transparent, beam.copy(alpha = 0.12f * shown)),
                startY = middle.y - range,
                endY = middle.y + range
            ),
            start = Offset(middle.x, middle.y - range),
            end = Offset(middle.x, middle.y + range),
            strokeWidth = 1.dp.toPx()
        )

        // The sweep: a wedge of light trailing the beam, turning clockwise.
        rotate(angle, middle) {
            drawCircle(
                brush = Brush.sweepGradient(
                    0f to Color.Transparent,
                    (1f - SWEEP_TAIL / 360f) to Color.Transparent,
                    0.999f to beam.copy(alpha = (if (isFlat) 0.12f else 0.34f) * shown),
                    1f to Color.Transparent,
                    center = middle
                ),
                radius = range,
                center = middle
            )
            drawLine(
                color = beam.copy(alpha = 0.55f * shown),
                start = middle,
                end = Offset(middle.x + range, middle.y),
                strokeWidth = 1.dp.toPx()
            )
        }

        // Echoes flare as the beam crosses them, then fade over the rest of the turn.
        for ((echoAngle, distance) in Echoes) {
            val since = ((angle - echoAngle) % 360f + 360f) % 360f
            val glow = (1f - since / 300f).coerceIn(0f, 1f)
            if (glow <= 0f) continue
            val radians = Math.toRadians(echoAngle.toDouble())
            val point = Offset(
                middle.x + cos(radians).toFloat() * range * distance,
                middle.y + sin(radians).toFloat() * range * distance
            )
            if (!isFlat) drawCircle(beam.copy(alpha = 0.25f * glow * shown), radius = 5.dp.toPx(), center = point)
            drawCircle(beam.copy(alpha = 0.8f * glow * shown), radius = 2.dp.toPx(), center = point)
        }

        // You, in the middle of it all.
        if (!isFlat) drawCircle(
            brush = Brush.radialGradient(
                listOf(you.copy(alpha = (0.35f + 0.2f * breath) * shown), Color.Transparent),
                center = middle,
                radius = 16.dp.toPx()
            ),
            radius = 16.dp.toPx(),
            center = middle
        )
        drawCircle(you.copy(alpha = 0.22f * shown), radius = 7.5.dp.toPx(), center = middle)
        drawCircle(you.copy(alpha = shown), radius = 4.5.dp.toPx(), center = middle)
    }
}
