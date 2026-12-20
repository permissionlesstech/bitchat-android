package com.bitchat.android.ui.media

import com.bitchat.android.ui.theme.BitchatFontFamily
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun VoiceNotePlayer(
    path: String,
    modifier: Modifier = Modifier,
    progressOverride: Float? = null,
    progressColor: Color? = null
) {
    var isPlaying by remember { mutableStateOf(false) }
    var isPrepared by remember { mutableStateOf(false) }
    var isError by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var durationMs by remember { mutableStateOf(0) }
    val player = remember { MediaPlayer() }

    // Seek function - position is a fraction from 0.0 to 1.0
    val seekTo: (Float) -> Unit = { position ->
        if (isPrepared && durationMs > 0) {
            val seekMs = (position * durationMs).toInt().coerceIn(0, durationMs)
            try {
                player.seekTo(seekMs)
                progress = position  // Update progress immediately for UI responsiveness
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(path) {
        isPrepared = false
        isError = false
        progress = 0f
        durationMs = 0
        isPlaying = false
        try {
            player.reset()
            player.setOnPreparedListener {
                isPrepared = true
                durationMs = try { player.duration } catch (_: Exception) { 0 }
            }
            player.setOnCompletionListener {
                isPlaying = false
                progress = 1f
            }
            player.setOnErrorListener { _, _, _ ->
                isError = true
                isPlaying = false
                true
            }
            player.setDataSource(path)
            player.prepareAsync()
        } catch (_: Exception) {
            isError = true
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
        try {
            if (isPlaying && isPrepared) player.start() else if (isPrepared && player.isPlaying) player.pause()
        } catch (_: Exception) {}
    }
    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            progress = try { player.currentPosition.toFloat() / (player.duration.toFloat().coerceAtLeast(1f)) } catch (_: Exception) { 0f }
            kotlinx.coroutines.delay(100)
        }
    }
    DisposableEffect(Unit) { onDispose { try { player.release() } catch (_: Exception) {} } }

    // Inside a bubble the player takes the bubble's colours; on a green own bubble the button
    // inverts to a dark disc so it still reads as the primary control.
    val bubble = com.bitchat.android.ui.LocalBubbleContent.current
    val colors = MaterialTheme.colorScheme
    val palette = com.bitchat.android.ui.theme.LocalBitchatPalette.current
    val ownBubble = bubble != null && bubble.container == palette.bubbleOwn
    val buttonContainer = if (ownBubble) bubble!!.content else colors.primary
    val buttonContent = if (ownBubble) bubble!!.container else colors.onPrimary
    val textColor = bubble?.content ?: colors.onSurface
    val mutedColor = bubble?.muted ?: colors.onSurfaceVariant
    val buttonSize = if (bubble != null) 36.dp else 30.dp

    Row(
        modifier = modifier.widthIn(min = 200.dp, max = 260.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Play is disabled while the note is still being sent.
        val controlsEnabled = isPrepared && !isError && progressOverride == null
        val playLabel = androidx.compose.ui.res.stringResource(
            if (isPlaying) com.bitchat.android.R.string.cd_pause_voice else com.bitchat.android.R.string.cd_play_voice
        )
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(buttonContainer.copy(alpha = if (controlsEnabled) 1f else 0.45f))
                .clickable(
                    enabled = controlsEnabled,
                    role = androidx.compose.ui.semantics.Role.Button,
                    onClickLabel = playLabel,
                ) { isPlaying = !isPlaying },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = playLabel,
                tint = buttonContent,
                modifier = Modifier.size(if (bubble != null) 22.dp else 18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            com.bitchat.android.ui.media.WaveformPreview(
                modifier = Modifier.height(26.dp).fillMaxWidth(),
                path = path,
                sendProgress = progressOverride,
                playbackProgress = if (progressOverride == null) progress else null,
                baseColor = textColor.copy(alpha = if (ownBubble) 0.32f else 0.28f),
                playedColor = if (ownBubble) textColor else (progressColor ?: colors.primary),
                onSeek = seekTo
            )
            // Elapsed time while playing, the full length otherwise.
            val shownMs = if (isPlaying || progress in 0.001f..0.999f) (progress * durationMs).toInt() else durationMs
            val durText = if (durationMs > 0) {
                String.format(java.util.Locale.ROOT, "%d:%02d", (shownMs / 1000) / 60, (shownMs / 1000) % 60)
            } else {
                "-:--"
            }
            Text(
                text = durText,
                style = com.bitchat.android.ui.theme.ChatVisualTokens.MetaStyle,
                color = mutedColor,
            )
        }
    }
}
