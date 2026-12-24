package com.bitchat.android.ui.media.capture

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/** Breathing live color: red, or amber while the mesh is shedding frames. Read only while drawing. */
@Composable
private fun rememberLiveGlow(weak: Boolean): Pair<State<Color>, State<Float>> {
    val palette = LocalPaperPalette.current
    val color = animatePaperColorAsState(
        targetValue = if (weak) palette.accentOrange else palette.accentRed,
        animationSpec = tween(400),
        label = "glowColor"
    )
    val breathing = rememberInfiniteTransition(label = "glowBreath")
    val intensity = breathing.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glowIntensity"
    )
    return color to intensity
}

/** The live tell: a soft halo around the frame that turns amber when the mesh is congested. */
@Composable
internal fun RecordingGlow(frame: Rect, cornerPx: Float, weak: Boolean) {
    val (color, intensity) = rememberLiveGlow(weak)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val layers = 10
        val step = 2.6.dp.toPx()
        val tint = color.value
        val strength = intensity.value
        for (i in layers downTo 1) {
            val spread = i * step
            val alpha = 0.085f * strength * (1f - (i - 1f) / layers)
            drawRoundRect(
                color = tint.copy(alpha = alpha),
                topLeft = Offset(frame.left - spread, frame.top - spread),
                size = Size(frame.width + 2 * spread, frame.height + 2 * spread),
                cornerRadius = CornerRadius(cornerPx + spread)
            )
        }
    }
}

/** Crisp inner edge matching [RecordingGlow], drawn over the picture. */
@Composable
internal fun LiveBorder(weak: Boolean, corner: Dp) {
    val (color, intensity) = rememberLiveGlow(weak)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.5.dp.toPx()
        drawRoundRect(
            color = color.value.copy(alpha = 0.55f + 0.45f * intensity.value),
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(corner.toPx() - stroke / 2),
            style = Stroke(width = stroke)
        )
    }
}
