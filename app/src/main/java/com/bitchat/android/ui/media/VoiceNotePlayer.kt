package com.bitchat.android.ui.media

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import android.media.MediaMetadataRetriever
import androidx.compose.ui.platform.LocalContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun VoiceNotePlayer(
    path: String,
    modifier: Modifier = Modifier,
    /** How much of the note has gone out while it is being sent; it cannot be played meanwhile. */
    sendProgress: Float? = null,
    /** While the note is being sent, the play button is the one that stops the send. */
    onCancelSend: (() -> Unit)? = null,
    /** Holding the button or the waveform; both take their own taps from the card around them. */
    onLongPress: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val playback = remember(context) { VoiceNotePlayback.getInstance(context) }
    val isPlaying = playback.playing == path
    val progress = playback.position(path)
    // Known at once for a note seen before, so its length does not pop in after the row.
    var durationMs by remember(path) { mutableIntStateOf(KnownDurations[path] ?: 0) }
    var isMissing by remember(path) { mutableStateOf(false) }
    val isError = isMissing || playback.isUnplayable(path)

    LaunchedEffect(path) {
        if (durationMs > 0) return@LaunchedEffect
        val length = withContext(Dispatchers.IO) { readDurationMs(path) }
        isMissing = length == null
        if (length != null && length > 0) {
            durationMs = length
            KnownDurations.put(path, length)
        }
    }

    val paper = LocalPaperBubbleStyle.current
    val palette = LocalPaperPalette.current
    val content = paper?.content ?: palette.ink
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Playback is disabled while the note is still going out.
        val canPlay = !isError && sendProgress == null
        val icon = when {
            onCancelSend != null -> PaperIcons.Close
            isPlaying -> Icons.Filled.Pause
            else -> Icons.Filled.PlayArrow
        }
        val label = stringResource(
            when {
                onCancelSend != null -> R.string.cd_cancel
                isPlaying -> R.string.cd_pause_voice
                else -> R.string.cd_play_voice
            }
        )
        val isEnabled = canPlay || onCancelSend != null
        val strength by animateFloatAsState(
            if (isEnabled) 1f else 0.35f, tween(BitchatMotion.STANDARD_MS), label = "playStrength"
        )
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .drawBehind { drawRect(content, alpha = strength) }
                .combinedClickable(
                    enabled = isEnabled,
                    role = Role.Button,
                    onClickLabel = label,
                    onLongClick = onLongPress,
                ) { if (onCancelSend != null) onCancelSend() else playback.toggle(path) }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(icon, animationSpec = tween(BitchatMotion.QUICK_MS), label = "playIcon") { shown ->
                Icon(
                    imageVector = shown,
                    contentDescription = null,
                    tint = paper?.container ?: palette.paper,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        WaveformPreview(
            modifier = Modifier
                .height(28.dp)
                .weight(1f),
            path = path,
            sendProgress = sendProgress,
            playbackProgress = if (sendProgress == null) progress else 0f,
            onSeek = { if (canPlay && durationMs > 0) playback.seek(path, it) },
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

/** Null when there is no such file; 0 when its length cannot be told, as while it still arrives. */
private fun readDurationMs(path: String): Int? {
    if (!File(path).isFile) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
    } catch (_: Exception) {
        0
    } finally {
        runCatching { retriever.release() }
    }
}
