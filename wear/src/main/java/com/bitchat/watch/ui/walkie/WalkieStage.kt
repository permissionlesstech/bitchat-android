package com.bitchat.watch.ui.walkie

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlin.math.min

private const val BREATH_MS = 2_800
private const val WAVE_MS = 1_500

/**
 * Everything around the pad, drawn on one canvas across the whole display so the waves can run
 * to the physical edge: an idle breath, waves leaving the pad while talking and arriving from
 * the edge while listening, a loudness halo, the sent ring, and the time budget around the
 * bezel. Per-frame values are read in the draw phase only.
 */
@Composable
internal fun WalkieStage(
    active: Boolean,
    mode: WalkieMode,
    accent: Color,
    micLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    playbackLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    padDiameter: androidx.compose.ui.unit.Dp,
    padCenterYFraction: Float,
    progress: () -> Float,
    sentPulse: () -> Float,
) {
    val palette = LocalBitchatPalette.current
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

    val breathing by animateFloatAsState(if (mode == WalkieMode.IDLE) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieBreath")
    val outward by animateFloatAsState(if (mode == WalkieMode.ON_AIR) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieOut")
    val inward by animateFloatAsState(if (mode == WalkieMode.RECEIVING) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieIn")
    val bezel by animateFloatAsState(if (transmitting) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieBezel")
    val infinite = if (active) rememberInfiniteTransition(label = "walkieStage") else null
    val breathPhaseState = infinite?.animateFloat(0f, 1f, infiniteRepeatable(tween(BREATH_MS, easing = FastOutSlowInEasing)), label = "walkieBreathPhase")
    val wavePhaseState = infinite?.animateFloat(0f, 1f, infiniteRepeatable(tween(WAVE_MS, easing = LinearEasing)), label = "walkieWavePhase")
    val trackColor = palette.inputButton

    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height * padCenterYFraction)
        val padRadius = padDiameter.toPx() / 2f
        // Waves run to the display edge, measured from the pad's (slightly raised) centre.
        val reach = min(size.width, size.height) / 2f + (size.height / 2f - center.y)
        val currentLevel = level.value
        val breathPhase = breathPhaseState?.value ?: 0f
        val wavePhase = wavePhaseState?.value ?: 0f

        if (breathing > 0f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.24f * (1f - breathPhase) * breathing),
                radius = padRadius * (1f + 0.22f * breathPhase),
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
        if (outward > 0f) {
            for (i in 0 until 3) {
                val p = (wavePhase + i / 3f) % 1f
                drawCircle(
                    color = animatedAccent.copy(alpha = (1f - p) * 0.34f * (0.35f + 0.65f * currentLevel) * outward),
                    radius = padRadius + (reach - padRadius) * p,
                    center = center,
                    style = Stroke(width = (1.25f + 1.75f * currentLevel).dp.toPx()),
                )
            }
        }
        if (inward > 0f) {
            for (i in 0 until 3) {
                val p = (wavePhase + i / 3f) % 1f
                drawCircle(
                    color = animatedAccent.copy(alpha = p * 0.32f * (0.35f + 0.65f * currentLevel) * inward),
                    radius = reach - (reach - padRadius) * p,
                    center = center,
                    style = Stroke(width = (1f + 1.75f * currentLevel).dp.toPx()),
                )
            }
        }
        if (currentLevel > 0.001f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.18f),
                radius = padRadius * (1.04f + 0.26f * currentLevel),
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
