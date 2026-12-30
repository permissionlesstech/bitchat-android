package com.bitchat.android.ui.media

import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.ui.message.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.features.voice.VoiceWaveformCache
import com.bitchat.android.features.voice.resampleWave

@Composable
fun ScrollingWaveformRecorder(
    modifier: Modifier = Modifier,
    currentAmplitude: Float,
    samples: SnapshotStateList<Float>,
    maxSamples: Int = 120
) {
    // Append samples at a fixed cadence while visible
    val latestAmp by rememberUpdatedState(currentAmplitude)
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { _: Long -> }
            val v = latestAmp.coerceIn(0f, 1f)
            samples.add(v)
            val overflow = samples.size - maxSamples
            if (overflow > 0) repeat(overflow) { if (samples.isNotEmpty()) samples.removeAt(0) }
            kotlinx.coroutines.delay(80)
        }
    }
    val palette = LocalPaperPalette.current
    WaveformCanvas(
        modifier = modifier,
        samples = samples,
        barColor = { palette.accentRed },
        bars = 48,
    )
}

/**
 * The waveform of the note at [path]. Until it has been worked out the bars are dots, which then
 * grow to their heights.
 */
@Composable
internal fun WaveformPreview(
    path: String,
    /** How much of the note has gone out, or null when it is not being sent. */
    sendProgress: Float?,
    playbackProgress: Float,
    modifier: Modifier = Modifier,
    onSeek: ((Float) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null
) {
    // Unplayed bars follow the surrounding text colour so they read on any bubble tint or surface.
    val paper = LocalPaperBubbleStyle.current
    val baseColor = paper?.faint ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    val filledColor = paper?.content ?: MaterialTheme.colorScheme.onSurface

    val samples = rememberWaveform(path)
    val growth = animateFloatAsState(
        if (samples.isEmpty()) 0f else 1f,
        tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "waveformGrowth"
    )
    val sending = rememberSendProgress(sendProgress)
    WaveformCanvas(
        modifier = modifier,
        samples = samples,
        growth = { growth.value },
        barColor = { position ->
            when {
                position < playbackProgress -> filledColor
                position < sending.fraction -> lerp(baseColor, filledColor, sending.presence)
                else -> baseColor
            }
        },
        onSeek = onSeek,
        onLongPress = onLongPress
    )
}

/**
 * The waveform of the note at [path], empty until it is known. A row can change files: a live note
 * moves from the file it streams into to its recording, and then to the finished note. It keeps the
 * waveform it had until that of the next file is known, so the bars do not collapse in between.
 */
@Composable
internal fun rememberWaveform(
    path: String,
    read: suspend (String) -> FloatArray? = AudioWaveformExtractor::read,
): List<Float> {
    // Filled at once from the cache, so a note seen before never flashes empty.
    var samples by remember { mutableStateOf(VoiceWaveformCache.get(path)) }
    LaunchedEffect(path) {
        (VoiceWaveformCache.get(path) ?: read(path))?.let { samples = it }
    }
    return remember(samples) { samples?.atMost120()?.asList().orEmpty() }
}

private fun FloatArray.atMost120(): FloatArray = if (size != 120) resampleWave(this, 120) else this

@Composable
private fun WaveformCanvas(
    modifier: Modifier,
    samples: List<Float>,
    /** The colour of the bar that starts at this fraction of the width. */
    barColor: (position: Float) -> Color,
    /** How far the bars have grown out of the dots they start as. */
    growth: () -> Float = { 1f },
    /** Samples are folded into this many rounded bars (peak per bucket). */
    bars: Int = 36,
    onSeek: ((Float) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null
) {
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val haptic = LocalHapticFeedback.current
    val seekModifier = if (onSeek != null) {
        modifier.pointerInput(haptic, onLongPress != null) {
            detectTapGestures(
                // Taking the taps takes the holds too, so the message's menu is opened from here.
                onLongPress = if (onLongPress != null) {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnLongPress?.invoke()
                    }
                } else {
                    null
                },
                onTap = { offset ->
                    // Calculate the seek position as a fraction (0.0 to 1.0)
                    val position = offset.x / size.width.toFloat()
                    currentOnSeek?.invoke(position.coerceIn(0f, 1f))
                }
            )
        }
    } else {
        modifier
    }

    Canvas(modifier = seekModifier.fillMaxWidth()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val n = bars.coerceAtLeast(1)
        val bucket = samples.size.toFloat() / n
        val stepX = w / n
        val barW = (stepX * 0.55f).coerceIn(2.dp.toPx(), 3.5.dp.toPx())
        val minH = barW
        val midY = h / 2f
        val grown = growth()
        for (i in 0 until n) {
            var amp = 0f
            if (samples.isNotEmpty()) {
                val from = (i * bucket).toInt().coerceIn(0, samples.size - 1)
                val to = ((i + 1) * bucket).toInt().coerceIn(from + 1, samples.size)
                for (j in from until to) amp = maxOf(amp, samples[j])
            }
            val lineH = (grown * amp.coerceIn(0f, 1f) * h).coerceAtLeast(minH)
            val x = i * stepX + stepX / 2f
            drawLine(
                color = barColor(i.toFloat() / n),
                start = Offset(x, midY - lineH / 2f + barW / 2f),
                end = Offset(x, midY + lineH / 2f - barW / 2f),
                strokeWidth = barW,
                cap = StrokeCap.Round
            )
        }
    }
}
