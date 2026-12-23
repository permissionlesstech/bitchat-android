package com.bitchat.android.ui.media

import androidx.compose.foundation.combinedClickable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import com.bitchat.android.R
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun VoiceNotePlayer(
    path: String,
    modifier: Modifier = Modifier,
    progressOverride: Float? = null,
    progressColor: Color? = null,
    /** Holding the button or the waveform; both take their own taps from the card around them. */
    onLongPress: (() -> Unit)? = null
) {
    var isPlaying by remember { mutableStateOf(false) }
    var isPrepared by remember { mutableStateOf(false) }
    var isError by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    // Known at once for a note seen before, so its length does not pop in after the row.
    var durationMs by remember(path) { mutableStateOf(KnownDurations[path] ?: 0) }
    // Made and pointed at its file off the main thread: both are calls into the media server,
    // and every voice note that scrolls into view would otherwise make them during the scroll.
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    // Seek function - position is a fraction from 0.0 to 1.0
    val seekTo: (Float) -> Unit = { position ->
        if (isPrepared && durationMs > 0) {
            val seekMs = (position * durationMs).toInt().coerceIn(0, durationMs)
            try {
                player?.seekTo(seekMs)
                progress = position  // Update progress immediately for UI responsiveness
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(path) {
        isPrepared = false
        isError = false
        progress = 0f
        isPlaying = false
        player?.let { previous ->
            player = null
            try { previous.release() } catch (_: Exception) {}
        }
        // Held outside the IO block: when this effect is cancelled, withContext throws instead of
        // returning the player, which would leak it together with its file descriptor.
        var created: MediaPlayer? = null
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                created = runCatching {
                    MediaPlayer().apply {
                        try {
                            setDataSource(path)
                        } catch (error: Exception) {
                            release()
                            throw error
                        }
                    }
                }.getOrNull()
            }
            coroutineContext.ensureActive()
            val mediaPlayer = created
            if (mediaPlayer == null) {
                isError = true
                return@LaunchedEffect
            }
            // Made off a looper thread, the player reports back on the main one.
            mediaPlayer.setOnPreparedListener {
                isPrepared = true
                durationMs = try { mediaPlayer.duration } catch (_: Exception) { 0 }
                if (durationMs > 0) KnownDurations.put(path, durationMs)
            }
            mediaPlayer.setOnCompletionListener {
                isPlaying = false
                progress = 1f
            }
            mediaPlayer.setOnErrorListener { _, _, _ ->
                isError = true
                isPlaying = false
                true
            }
            mediaPlayer.prepareAsync()
            player = mediaPlayer
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            isError = true
        } finally {
            if (player !== created) try { created?.release() } catch (_: Exception) {}
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
        try {
            val current = player
            if (current != null && isPrepared) {
                if (isPlaying) current.start() else if (current.isPlaying) current.pause()
            }
        } catch (_: Exception) {}
    }
    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            val current = player ?: break
            progress = try { current.currentPosition.toFloat() / (current.duration.toFloat().coerceAtLeast(1f)) } catch (_: Exception) { 0f }
            kotlinx.coroutines.delay(100)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val current = player
            player = null
            try { current?.release() } catch (_: Exception) {}
        }
    }

    val paper = LocalPaperBubbleStyle.current
    val palette = LocalPaperPalette.current
    val content = paper?.content ?: palette.ink
    val buttonFill = content
    val buttonIcon = paper?.container ?: palette.paper
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Playback is disabled while the note is still going out.
        val controlsEnabled = isPrepared && !isError && progressOverride == null
        val playLabel = stringResource(if (isPlaying) R.string.cd_pause_voice else R.string.cd_play_voice)
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                // Preparing takes a moment and is no reason to flash grey.
                .background(buttonFill.copy(alpha = if (isError || progressOverride != null) 0.35f else 1f))
                .combinedClickable(
                    enabled = controlsEnabled,
                    role = Role.Button,
                    onClickLabel = playLabel,
                    onLongClick = onLongPress,
                ) { isPlaying = !isPlaying }
                .semantics { contentDescription = playLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = buttonIcon,
                modifier = Modifier.size(20.dp),
            )
        }
        com.bitchat.android.ui.media.WaveformPreview(
            modifier = Modifier
                .height(28.dp)
                .weight(1f),
            path = path,
            sendProgress = progressOverride,
            playbackProgress = if (progressOverride == null) progress else null,
            sendingColor = progressColor ?: paper?.content ?: palette.action,
            onSeek = seekTo,
            onLongPress = onLongPress
        )
        val shownMs = if (isPlaying || progress in 0.001f..0.999f) (durationMs * progress).toInt() else durationMs
        val shownSecs = shownMs / 1000
        val mins = shownSecs / 60
        val remSecs = shownSecs % 60
        val durText = if (durationMs > 0) "$mins:${if (remSecs < 10) "0" else ""}$remSecs" else "–:––"
        Text(text = durText, style = PaperType.monoValue, color = paper?.muted ?: palette.inkMuted)
    }
}

/** Lengths of the voice notes shown lately, by path. */
private val KnownDurations = android.util.LruCache<String, Int>(128)
