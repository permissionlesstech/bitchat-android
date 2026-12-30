package com.bitchat.watch.ui.walkie

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.min


/** How far the halo stands out from the pad, as a share of its radius: in silence, and what a full
 * voice adds. Together they end where the status line begins. */
private const val HALO_REST = 0.08f
private const val HALO_REACH = 0.12f

/**
 * Everything around the pad, drawn on one canvas across the whole display: a halo that is the
 * level of the voice, the ring that leaves with a sent message, and the time budget around the
 * bezel. At rest it draws nothing. Per-frame values are read in the draw phase only.
 */
@Composable
internal fun WalkieStage(
    mode: WalkieMode,
    accent: Color,
    micLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    playbackLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    padDiameter: androidx.compose.ui.unit.Dp,
    padCenterYFraction: Float,
    progress: () -> Float,
    sentPulse: () -> Float,
) {
    val palette = LocalPaperPalette.current
    val animatedAccent by animateColorAsState(accent, tween(BitchatMotion.STANDARD_MS), label = "walkieStageAccent")
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val mic by micLevel.collectAsState()
    val playback by playbackLevel.collectAsState()
    val rawLevel = when (mode) {
        WalkieMode.ON_AIR, WalkieMode.CANCEL_ARMED -> mic
        WalkieMode.RECEIVING -> playback
        else -> 0f
    }
    val level = remember { Animatable(0f) }
    LaunchedEffect(rawLevel) { level.animateTo(rawLevel, tween(90, easing = LinearEasing)) }

    val hasVoice = mode == WalkieMode.ON_AIR || mode == WalkieMode.RECEIVING
    val halo by animateFloatAsState(if (hasVoice) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieHalo")
    val bezel by animateFloatAsState(if (transmitting) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieBezel")
    val trackColor = palette.hairline

    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height * padCenterYFraction)
        val padRadius = padDiameter.toPx() / 2f
        // The sent ring runs to the display edge, measured from the pad's (slightly raised) centre.
        val reach = min(size.width, size.height) / 2f + (size.height / 2f - center.y)
        val currentLevel = level.value

        if (halo > 0f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.24f),
                radius = padRadius * (1f + (HALO_REST + HALO_REACH * currentLevel) * halo),
                center = center,
            )
        }
        val sent = sentPulse()
        if (sent < 1f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.55f * (1f - sent)),
                radius = padRadius + (reach - padRadius) * sent,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        // The minute budget runs around the bezel: the Wear idiom for a countdown.
        if (bezel > 0f) {
            val stroke = 4.dp.toPx()
            val inset = 3.dp.toPx() + stroke / 2f
            val diameter = min(size.width, size.height) - inset * 2f
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            drawArc(
                color = trackColor.copy(alpha = bezel),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke),
            )
            val sweep = 360f * progress()
            if (sweep > 0f) {
                drawArc(
                    color = animatedAccent.copy(alpha = bezel),
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
    }
}
