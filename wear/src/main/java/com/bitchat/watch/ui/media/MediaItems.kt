package com.bitchat.watch.ui.media

import android.graphics.BitmapFactory
import android.media.MediaPlayer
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.features.voice.VoiceWaveformCache
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.roundFitSize
import com.bitchat.watch.ui.theme.BitchatMotion
import com.bitchat.watch.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay
import java.io.File

/**
 * Frameless inline photo with rounded corners and its time in a dark pill; tap opens the
 * full-screen viewer. An undecodable file falls back to a file card.
 */
@Composable
fun ImageMessageItem(
    path: String,
    onOpen: (String) -> Unit,
    time: String? = null,
    isOwn: Boolean = false,
) {
    val bitmap = remember(path) { BitmapFactory.decodeFile(path) }
    if (bitmap == null) {
        FileMessageChip(name = File(path).name, sizeBytes = File(path).length(), isOwn = isOwn)
        return
    }
    Box(
        modifier = Modifier
            .widthIn(max = 132.dp)
            .aspectRatio(
                (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.6f, 1.8f)
            )
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClickLabel = "Open image") { onOpen(path) }
    ) {
        Image(
            painter = BitmapPainter(bitmap.asImageBitmap()),
            contentDescription = "image",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (time != null) {
            Text(
                text = time,
                style = ChatVisualTokens.TimestampStyle,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            )
        }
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
            val bitmap = remember(path) { BitmapFactory.decodeFile(path) }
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
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * Voice note inside a bubble: round play/pause + waveform (120 bins, extracted locally like
 * the phone) + mono duration/progress. [isOwn] picks colours that read on the green bubble.
 * Playback via MediaPlayer.
 */
@Composable
fun VoiceNoteItem(path: String, messageID: String? = null, isOwn: Boolean = false) {
    val palette = LocalBitchatPalette.current
    val accent = if (isOwn) palette.onBubbleOwn else MaterialTheme.colorScheme.primary
    val onAccent = if (isOwn) palette.bubbleOwn else MaterialTheme.colorScheme.onPrimary
    val muted = if (isOwn) palette.onBubbleOwn.copy(alpha = 0.6f) else palette.textTertiary
    val context = LocalContext.current
    val liveIDs by com.bitchat.android.features.voice.LiveVoiceManager
        .getInstance(context).liveMessageIDs.collectAsState()
    val isLive = messageID != null && messageID in liveIDs
    var samples by remember { mutableStateOf(VoiceWaveformCache.get(path)) }
    var playing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var durationMs by remember { mutableIntStateOf(0) }
    val player = remember { MediaPlayer() }

    LaunchedEffect(path) {
        if (samples == null) {
            AudioWaveformExtractor.extractAsync(path) { extracted ->
                if (extracted != null) {
                    VoiceWaveformCache.put(path, extracted)
                    samples = extracted
                }
            }
        }
    }

    DisposableEffect(path) {
        runCatching {
            player.reset()
            player.setDataSource(path)
            player.setOnCompletionListener {
                playing = false
                progress = 0f
            }
            player.prepare()
            durationMs = player.duration
        }
        onDispose {
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
    }

    LaunchedEffect(playing) {
        while (playing) {
            progress = if (durationMs > 0) player.currentPosition.toFloat() / durationMs else 0f
            delay(100)
        }
    }

    Row(
        modifier = Modifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLive) {
            Text(
                text = "LIVE",
                color = if (isOwn) palette.onBubbleOwn else palette.accentOrange,
                style = ChatVisualTokens.SenderStyle,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(accent)
                .clickable(role = Role.Button) {
                    if (playing) {
                        player.pause()
                        playing = false
                    } else {
                        runCatching { player.start() }
                        playing = true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (playing) "Pause" else "Play",
                tint = onAccent,
                modifier = Modifier.size(18.dp)
            )
        }
        WaveformBars(
            samples = samples,
            progress = progress,
            modifier = Modifier
                .padding(start = 6.dp)
                .weight(1f)
                .height(22.dp),
            activeColor = accent,
            inactiveColor = muted.copy(alpha = if (isOwn) 0.35f else 0.5f)
        )
        Text(
            text = formatDuration(if (playing) (durationMs * progress).toInt() else durationMs),
            style = ChatVisualTokens.TimestampStyle.copy(fontSize = 11.sp, lineHeight = 13.sp),
            color = muted,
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
    Canvas(modifier = modifier) {
        val bars = 32
        val values = samples?.let { com.bitchat.android.features.voice.resampleWave(it, bars) }
            ?: FloatArray(bars) { 0.3f }
        val barWidth = size.width / (bars * 2 - 1)
        for (i in 0 until bars) {
            val v = values.getOrElse(i) { 0f }.coerceIn(0.08f, 1f)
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
 * A file: type tile, name and mono size. Inside a bubble it is unframed and takes the
 * bubble's colours; on its own (an undecodable photo) it draws its own graphite card.
 */
@Composable
fun FileMessageChip(
    name: String,
    sizeBytes: Long,
    isOwn: Boolean = false,
    framed: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    val content = if (isOwn) palette.onBubbleOwn else MaterialTheme.colorScheme.onSurface
    val muted = if (isOwn) palette.onBubbleOwn.copy(alpha = 0.6f) else palette.textTertiary
    val frame = if (framed) {
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (isOwn) palette.bubbleOwn else palette.bubbleOther)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    } else {
        Modifier.padding(vertical = 2.dp)
    }
    Row(
        modifier = frame,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isOwn) palette.onBubbleOwn.copy(alpha = 0.14f)
                    else palette.link.copy(alpha = 0.18f)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Description,
                contentDescription = null,
                tint = if (isOwn) palette.onBubbleOwn else palette.link,
                modifier = Modifier.size(16.dp)
            )
        }
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = name,
                style = ChatVisualTokens.SystemActionStyle,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatSize(sizeBytes),
                style = ChatVisualTokens.TimestampStyle,
                color = muted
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
