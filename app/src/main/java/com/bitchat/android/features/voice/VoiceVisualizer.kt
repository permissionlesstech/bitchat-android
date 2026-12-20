package com.bitchat.android.features.voice

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val BAR_COUNT = 24

/**
 * A live level meter: rounded vertical bars, centred on the midline, that rise with [amplitude]
 * (raw recorder amplitude, 0..~32k). The bars follow a gentle arch so the meter reads as a voice
 * rather than a flat block, and fade slightly toward the edges.
 */
@Composable
fun CyberpunkVisualizer(amplitude: Int, color: Color, modifier: Modifier = Modifier) {
    val norm = min(1f, amplitude / 20_000f)
    val heightFrac by animateFloatAsState(
        targetValue = 0.1f + 0.9f * norm,
        animationSpec = tween(120, easing = LinearEasing), label = "amp"
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        val w = size.width
        val h = size.height
        val gap = 4.dp.toPx()
        val barWidth = ((w - gap * (BAR_COUNT - 1)) / BAR_COUNT).coerceAtLeast(1f)
        val minBar = barWidth
        val midY = h / 2f
        for (i in 0 until BAR_COUNT) {
            val phase = i.toFloat() / (BAR_COUNT - 1)
            // An arch across the meter, with a little ripple so neighbours differ.
            val arch = sin(phase * PI).toFloat()
            val ripple = 0.5f + 0.5f * sin(phase * PI * 6).toFloat()
            val fraction = (0.18f + heightFrac * (0.55f * arch + 0.27f * ripple)).coerceIn(0f, 1f)
            val barHeight = (fraction * h).coerceAtLeast(minBar)
            val x = i * (barWidth + gap) + barWidth / 2f
            val half = (barHeight - barWidth).coerceAtLeast(0f) / 2f
            drawLine(
                color = color.copy(alpha = 0.55f + 0.45f * arch),
                start = Offset(x, midY - half),
                end = Offset(x, midY + half),
                strokeWidth = barWidth,
                cap = StrokeCap.Round
            )
        }
    }
}
