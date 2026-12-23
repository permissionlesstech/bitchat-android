package com.bitchat.android.ui.media

import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.ui.LocalPaperBubbleStyle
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
        fillProgress = 1f,
        baseColor = palette.inkFaint,
        fillColor = palette.accentRed,
        bars = 48,
    )
}

@Composable
fun WaveformPreview(
    modifier: Modifier = Modifier,
    path: String,
    sendProgress: Float?,
    playbackProgress: Float?,
    // Unplayed bars follow the surrounding text colour so they read on any bubble tint or
    // surface; the played portion uses the theme accent, which is tuned per light/dark scheme.
    baseColor: Color = (LocalPaperBubbleStyle.current?.faint ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)),
    playedColor: Color = (LocalPaperBubbleStyle.current?.content ?: MaterialTheme.colorScheme.onSurface),
    sendingColor: Color = playedColor,
    bars: Int = 36,
    onLoaded: ((FloatArray) -> Unit)? = null,
    onSeek: ((Float) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null
) {
    val cached = remember(path) { VoiceWaveformCache.get(path) }
    // Filled at once from the cache, so a note seen before never flashes empty.
    val stateSamples = remember(path) {
        mutableStateListOf<Float>().apply { cached?.let { addAll(it.atMost120().toList()) } }
    }
    val progress = (sendProgress ?: playbackProgress)?.coerceIn(0f, 1f) ?: 0f
    LaunchedEffect(cached) {
        if (cached != null) {
            val normalized = cached.atMost120().toList()
            if (stateSamples.toList() != normalized) {
                stateSamples.clear(); stateSamples.addAll(normalized)
            }
        } else {
            AudioWaveformExtractor.extractAsync(path, sampleCount = 120) { arr ->
                if (arr != null) {
                    VoiceWaveformCache.put(path, arr)
                    stateSamples.clear(); stateSamples.addAll(arr.toList())
                    onLoaded?.invoke(arr)
                }
            }
        }
    }
    WaveformCanvas(
        modifier = modifier,
        samples = stateSamples,
        fillProgress = if (stateSamples.isEmpty()) 0f else progress,
        baseColor = baseColor,
        fillColor = when {
            sendProgress != null -> sendingColor
            else -> playedColor
        },
        bars = bars,
        onSeek = onSeek,
        onLongPress = onLongPress
    )
}

private fun FloatArray.atMost120(): FloatArray = if (size != 120) resampleWave(this, 120) else this

@Composable
private fun WaveformCanvas(
    modifier: Modifier,
    samples: List<Float>,
    fillProgress: Float,
    baseColor: Color,
    fillColor: Color,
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
        if (samples.isEmpty()) return@Canvas
        val n = bars.coerceAtLeast(1)
        val bucket = samples.size.toFloat() / n
        val stepX = w / n
        val barW = (stepX * 0.55f).coerceIn(2.dp.toPx(), 3.5.dp.toPx())
        val minH = barW
        val midY = h / 2f
        val filledUntil = n * fillProgress
        for (i in 0 until n) {
            val from = (i * bucket).toInt().coerceIn(0, samples.size - 1)
            val to = ((i + 1) * bucket).toInt().coerceIn(from + 1, samples.size)
            var amp = 0f
            for (j in from until to) amp = maxOf(amp, samples[j])
            val lineH = (amp.coerceIn(0f, 1f) * h).coerceAtLeast(minH)
            val x = i * stepX + stepX / 2f
            drawLine(
                color = if (i < filledUntil) fillColor else baseColor,
                start = Offset(x, midY - lineH / 2f + barW / 2f),
                end = Offset(x, midY + lineH / 2f - barW / 2f),
                strokeWidth = barW,
                cap = StrokeCap.Round
            )
        }
    }
}
