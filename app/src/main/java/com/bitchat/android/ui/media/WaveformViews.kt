package com.bitchat.android.ui.media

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
    WaveformCanvas(
        modifier = modifier,
        samples = samples,
        fillProgress = 1f,
        baseColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
        fillColor = MaterialTheme.colorScheme.primary,
        normalize = false,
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
    baseColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
    playedColor: Color = MaterialTheme.colorScheme.primary,
    onLoaded: ((FloatArray) -> Unit)? = null,
    onSeek: ((Float) -> Unit)? = null
) {
    val cached = remember(path) { VoiceWaveformCache.get(path) }
    val stateSamples = remember { mutableStateListOf<Float>() }
    val progress = (sendProgress ?: playbackProgress)?.coerceIn(0f, 1f) ?: 0f
    LaunchedEffect(cached) {
        if (cached != null) {
            val normalized = if (cached.size != 120) resampleWave(cached, 120) else cached
            stateSamples.clear(); stateSamples.addAll(normalized.toList())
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
        fillColor = playedColor,
        onSeek = onSeek
    )
}

/**
 * Rounded bars, 3 dp wide with 2 dp gaps, as many as fit the width. Samples are max-pooled into
 * the bars so peaks survive, and by default scaled so the loudest bar fills the height: a quiet
 * recording still shows its shape instead of a flat line.
 */
@Composable
private fun WaveformCanvas(
    modifier: Modifier,
    samples: List<Float>,
    fillProgress: Float,
    baseColor: Color,
    fillColor: Color,
    normalize: Boolean = true,
    onSeek: ((Float) -> Unit)? = null
) {
    val seekModifier = if (onSeek != null) {
        modifier.pointerInput(onSeek) {
            detectTapGestures { offset ->
                onSeek((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
            }
        }
    } else {
        modifier
    }

    Canvas(modifier = seekModifier.fillMaxWidth()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val n = samples.size
        if (n <= 0) return@Canvas
        val barW = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val bars = ((w + gap) / (barW + gap)).toInt().coerceAtLeast(1)
        val pooled = FloatArray(bars) { b ->
            val from = (b.toLong() * n / bars).toInt()
            val to = (((b + 1).toLong() * n / bars).toInt()).coerceAtLeast(from + 1).coerceAtMost(n)
            var peak = 0f
            for (i in from until to) peak = maxOf(peak, samples[i].coerceIn(0f, 1f))
            peak
        }
        val scale = if (normalize) 1f / (pooled.maxOrNull()?.takeIf { it > 0.05f } ?: 1f) else 1f
        val minH = barW
        val midY = h / 2f
        val filledUntil = bars * fillProgress
        val radius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f)
        for (b in 0 until bars) {
            val barH = (pooled[b] * scale * h).coerceIn(minH, h)
            drawRoundRect(
                color = if (b < filledUntil) fillColor else baseColor,
                topLeft = Offset(b * (barW + gap), midY - barH / 2f),
                size = androidx.compose.ui.geometry.Size(barW, barH),
                cornerRadius = radius,
            )
        }
    }
}
