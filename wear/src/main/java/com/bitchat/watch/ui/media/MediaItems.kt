package com.bitchat.watch.ui.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.features.voice.VoiceWaveformCache
import com.bitchat.android.features.voice.resampleWave
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.roundFitSize
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.wearTween
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val DEFAULT_WATCH_IMAGE_ASPECT = 4f / 3f
private const val MIN_WATCH_IMAGE_ASPECT = 0.6f
private const val MAX_WATCH_IMAGE_ASPECT = 1.8f
private val WATCH_THUMBNAIL_MAX_WIDTH = 120.dp

internal fun clampWatchImageAspect(width: Int, height: Int): Float =
    if (width > 0 && height > 0) {
        (width.toFloat() / height.toFloat()).coerceIn(MIN_WATCH_IMAGE_ASPECT, MAX_WATCH_IMAGE_ASPECT)
    } else {
        DEFAULT_WATCH_IMAGE_ASPECT
    }

/**
 * Computes a power-of-two [BitmapFactory.Options.inSampleSize] that never undersamples either
 * drawn dimension of the thumbnail.
 */
internal fun computeWatchSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    reqWidthPx: Int,
    reqHeightPx: Int
): Int {
    if (srcWidth <= 0 || srcHeight <= 0) return 1
    val targetW = reqWidthPx.coerceAtLeast(1)
    val targetH = reqHeightPx.coerceAtLeast(1)
    var sampleSize = 1
    while (srcWidth / (sampleSize * 2) >= targetW && srcHeight / (sampleSize * 2) >= targetH) {
        sampleSize *= 2
    }
    return sampleSize
}

private sealed interface WatchImageState {
    data class Loading(val aspect: Float) : WatchImageState
    data class Loaded(val bitmap: Bitmap, val aspect: Float) : WatchImageState
    data class Failed(val fileName: String, val sizeBytes: Long) : WatchImageState
}

internal object WatchImageCache {
    // Cap thumbnail cache at 2 MiB so Wear scroll-back stays instant without memory pressure.
    private val bitmaps = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
    private val aspects = LruCache<String, Float>(256)

    fun clearForTesting() {
        bitmaps.evictAll()
        aspects.evictAll()
    }

    fun cacheKey(path: String): String {
        val file = File(path)
        return "$path|${file.lastModified()}|${file.length()}"
    }

    fun getBitmap(key: String): Bitmap? = bitmaps.get(key)

    /**
     * Header-only bounds read (`inJustDecodeBounds = true`, zero pixel allocation) so the very
     * first Compose layout reserves the photo's exact final aspect ratio and height.
     */
    fun readAspect(path: String, key: String): Float? {
        aspects.get(key)?.let { return it }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        val aspect = clampWatchImageAspect(opts.outWidth, opts.outHeight)
        aspects.put(key, aspect)
        return aspect
    }

    fun decodeThumbnail(path: String, key: String, targetWidthPx: Int): Bitmap? {
        bitmaps.get(key)?.let { return it }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return null
            val aspect = clampWatchImageAspect(width, height)
            aspects.put(key, aspect)

            val reqWidthPx = targetWidthPx.coerceAtLeast(1)
            val reqHeightPx = (reqWidthPx / aspect).toInt().coerceAtLeast(1)
            val sampleSize = computeWatchSampleSize(width, height, reqWidthPx, reqHeightPx)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(path, decodeOpts)?.also { decoded ->
                bitmaps.put(key, decoded)
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

/**
 * Compact inline image thumbnail; tap opens the full-screen viewer.
 *
 * Reads header-only bounds synchronously so the first frame reserves the exact final height
 * (preventing portrait scroll cutoffs), decodes pixels off the main thread, and falls back to
 * [FileMessageChip] only when decoding fails.
 */
@Composable
fun ImageMessageItem(path: String, onOpen: (String) -> Unit) {
    val palette = LocalPaperPalette.current
    val targetWidthPx = with(LocalDensity.current) { WATCH_THUMBNAIL_MAX_WIDTH.roundToPx() }
    val cacheKey = remember(path) { WatchImageCache.cacheKey(path) }
    var state by remember(cacheKey) {
        val cachedBitmap = WatchImageCache.getBitmap(cacheKey)
        val initialAspect = WatchImageCache.readAspect(path, cacheKey)
        mutableStateOf<WatchImageState>(
            if (cachedBitmap != null) {
                WatchImageState.Loaded(
                    bitmap = cachedBitmap,
                    aspect = initialAspect ?: clampWatchImageAspect(cachedBitmap.width, cachedBitmap.height)
                )
            } else {
                WatchImageState.Loading(initialAspect ?: DEFAULT_WATCH_IMAGE_ASPECT)
            }
        )
    }

    LaunchedEffect(cacheKey, targetWidthPx) {
        if (state is WatchImageState.Loaded) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            WatchImageCache.decodeThumbnail(path, cacheKey, targetWidthPx)
        }
        state = if (decoded != null) {
            WatchImageState.Loaded(
                bitmap = decoded,
                aspect = WatchImageCache.readAspect(path, cacheKey)
                    ?: clampWatchImageAspect(decoded.width, decoded.height)
            )
        } else {
            val (name, sizeBytes) = withContext(Dispatchers.IO) {
                val file = File(path)
                file.name to file.length()
            }
            WatchImageState.Failed(name, sizeBytes)
        }
    }

    when (val current = state) {
        is WatchImageState.Loading -> Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .widthIn(max = WATCH_THUMBNAIL_MAX_WIDTH)
                .fillMaxWidth()
                .aspectRatio(current.aspect)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.card)
        )
        is WatchImageState.Loaded -> Image(
            painter = BitmapPainter(current.bitmap.asImageBitmap()),
            contentDescription = "image",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .padding(top = 2.dp)
                .widthIn(max = WATCH_THUMBNAIL_MAX_WIDTH)
                .fillMaxWidth()
                .aspectRatio(current.aspect)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpen(path) }
        )
        is WatchImageState.Failed -> FileMessageChip(name = current.fileName, sizeBytes = current.sizeBytes)
    }
}

/**
 * Full-screen image viewer (mirrors the phone's FullScreenImageViewer): black surface,
 * fit-to-screen, tap or swipe-back to dismiss.
 */
@Composable
fun FullScreenImageViewer(path: String, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        // The image grows out of its thumbnail's scale instead of popping in at full size.
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            reveal.animateTo(1f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = reveal.value }
                .background(Color.Black)
                .clickable(onClickLabel = "Close") { onClose() },
            contentAlignment = Alignment.Center
        ) {
            val cacheKey = remember(path) { WatchImageCache.cacheKey(path) }
            var decoded by remember(cacheKey) { mutableStateOf(WatchImageCache.getBitmap(cacheKey)) }
            LaunchedEffect(cacheKey) {
                decoded = withContext(Dispatchers.IO) {
                    try {
                        BitmapFactory.decodeFile(path)
                    } catch (_: OutOfMemoryError) {
                        WatchImageCache.getBitmap(cacheKey)
                    }
                }
            }
            val bitmap = decoded
            if (bitmap != null) {
                val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
                // On a round display, the largest rectangle of the image's own shape that fits
                // the circle: landscape photos use the full width instead of a centered square.
                val imageModifier = if (LocalConfiguration.current.isScreenRound) {
                    val (w, h) = roundFitSize(maxWidth.value, maxHeight.value, aspect)
                    Modifier.size(w.dp, h.dp)
                } else {
                    Modifier.fillMaxSize()
                }
                Image(
                    painter = BitmapPainter(bitmap.asImageBitmap()),
                    contentDescription = "Image",
                    contentScale = ContentScale.Fit,
                    modifier = imageModifier
                        .graphicsLayer {
                            val scale = 0.88f + 0.12f * reveal.value
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(RoundedCornerShape(8.dp))
                )
            }
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .size(18.dp)
            )
        }
    }
}

/**
 * Voice-note bubble: play/pause + waveform (120 bins, extracted locally like the phone) +
 * duration/progress. Playback via MediaPlayer.
 */
@Composable
fun VoiceNoteItem(path: String, messageID: String? = null) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val liveIDs by com.bitchat.android.features.voice.LiveVoiceManager
        .getInstance(context).liveMessageIDs.collectAsState()
    val isLive = messageID != null && messageID in liveIDs
    var samples by remember(path) { mutableStateOf(VoiceWaveformCache.get(path)) }
    var progress by remember(path) { mutableFloatStateOf(0f) }
    val player = remember(path) { VoiceNotePlayer(context) }
    val playing = player.isPlaying
    val durationMs = player.durationMs

    LaunchedEffect(path) {
        if (samples == null) samples = AudioWaveformExtractor.read(path)
    }

    // Outlives the path, which changes when a live note is complete: the bars it had stay until
    // the new ones are read.
    val wave = remember { EasedWave(samples) }
    val waveSpec = wearTween<Float>(BitchatMotion.STANDARD_MS)
    LaunchedEffect(samples) { samples?.let { wave.easeTo(it, waveSpec) } }

    DisposableEffect(player) {
        player.open(path)
        onDispose(player::release)
    }

    LaunchedEffect(player, playing) {
        fun position() = player.positionMs.toFloat() / player.durationMs.coerceAtLeast(1)
        while (playing) {
            progress = position()
            delay(100)
        }
        progress = position()
    }

    Row(
        modifier = Modifier
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.card)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        WearReveal(isLive, style = PaperRevealStyle.Inline) {
            Text(
                text = "LIVE",
                color = palette.accentOrange,
                style = ChatVisualTokens.TimestampStyle,
                modifier = Modifier.padding(end = 6.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .clickable(onClick = player::toggle),
            contentAlignment = Alignment.Center
        ) {
            WearSwap(playing) {
                Icon(
                    imageVector = if (it) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (it) "Pause" else "Play",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        WaveformCanvas(
            bar = wave::bar,
            progress = progress,
            modifier = Modifier
                .padding(start = 6.dp)
                .weight(1f)
                .height(22.dp),
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = palette.inkFaint.copy(alpha = 0.5f)
        )
        Text(
            text = formatDuration(if (playing) (durationMs * progress).toInt() else durationMs),
            style = ChatVisualTokens.MonoValueStyle,
            color = palette.inkFaint,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
fun WaveformBars(
    samples: FloatArray?,
    progress: Float,
    modifier: Modifier = Modifier,
    activeColor: Color,
    inactiveColor: Color
) {
    val values = remember(samples) { waveBars(samples) }
    WaveformCanvas({ values[it] }, progress, modifier, activeColor, inactiveColor)
}

private const val WAVE_BARS = 32

/** As many bars as are drawn; all alike until there are [samples]. */
private fun waveBars(samples: FloatArray?): FloatArray =
    samples?.let { resampleWave(it, WAVE_BARS) } ?: FloatArray(WAVE_BARS) { 0.3f }

/** A voice note's bars, easing from what they show to what was read from the file. */
internal class EasedWave(samples: FloatArray?) {
    private var from = waveBars(samples)
    private var to = from
    private val progress = Animatable(1f)

    /** Read while drawing only, so that easing recomposes nothing. */
    fun bar(index: Int): Float = lerp(from[index], to[index], progress.value)

    suspend fun easeTo(samples: FloatArray, spec: FiniteAnimationSpec<Float>) {
        val next = waveBars(samples)
        if (next.contentEquals(to)) return
        val shown = FloatArray(WAVE_BARS, ::bar)
        progress.snapTo(0f)
        from = shown
        to = next
        progress.animateTo(1f, spec)
    }
}

@Composable
private fun WaveformCanvas(
    bar: (Int) -> Float,
    progress: Float,
    modifier: Modifier,
    activeColor: Color,
    inactiveColor: Color
) {
    Canvas(modifier = modifier) {
        val bars = WAVE_BARS
        val barWidth = size.width / (bars * 2 - 1)
        for (i in 0 until bars) {
            val v = bar(i).coerceIn(0.08f, 1f)
            val barHeight = size.height * v
            val x = i * barWidth * 2
            drawRoundRect(
                // A bar lights once playback passes its middle, so nothing is lit at rest.
                color = if ((i + 0.5f) / bars < progress) activeColor else inactiveColor,
                topLeft = Offset(x, (size.height - barHeight) / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f)
            )
        }
    }
}

/**
 * Compact chip for non-media files.
 */
@Composable
fun FileMessageChip(name: String, sizeBytes: Long) = FileMessageChip(name, formatSize(sizeBytes))

@Composable
fun FileMessageChip(name: String, detail: String) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.card)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = name,
                style = ChatVisualTokens.SystemActionStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = detail,
                style = ChatVisualTokens.TimestampStyle,
                color = palette.inkFaint
            )
        }
    }
}

private fun formatDuration(ms: Int): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576f)
    bytes >= 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "$bytes B"
}
