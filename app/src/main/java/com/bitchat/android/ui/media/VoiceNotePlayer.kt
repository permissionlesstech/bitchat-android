package com.bitchat.android.ui.media

import androidx.compose.foundation.combinedClickable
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
import android.media.MediaMetadataRetriever
import androidx.compose.ui.platform.LocalContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun VoiceNotePlayer(
    path: String,
    modifier: Modifier = Modifier,
    progressOverride: Float? = null,
    progressColor: Color? = null,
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
    val buttonFill = content
    val buttonIcon = paper?.container ?: palette.paper
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Playback is disabled while the note is still going out.
        val controlsEnabled = !isError && progressOverride == null
        val playLabel = stringResource(if (isPlaying) R.string.cd_pause_voice else R.string.cd_play_voice)
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(buttonFill.copy(alpha = if (isError || progressOverride != null) 0.35f else 1f))
                .combinedClickable(
                    enabled = controlsEnabled,
                    role = Role.Button,
                    onClickLabel = playLabel,
                    onLongClick = onLongPress,
                ) { playback.toggle(path) }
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
            onSeek = { if (controlsEnabled && durationMs > 0) playback.seek(path, it) },
            onLongPress = onLongPress
        )
        val shownMs = if (isPlaying || progress in 0.001f..0.999f) (durationMs * progress).toInt() else durationMs
        val durText = if (durationMs > 0) String.format(java.util.Locale.ROOT, "%d:%02d", (shownMs / 1000) / 60, (shownMs / 1000) % 60) else "–:––"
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
