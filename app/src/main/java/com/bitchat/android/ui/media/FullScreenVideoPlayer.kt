package com.bitchat.android.ui.media

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSlider
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.media.capture.PictureScrim
import com.bitchat.android.ui.media.capture.ViewerButton
import com.bitchat.android.ui.media.capture.ViewerContent
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/** Where the video is, and whether the controls over it are showing. */
@Stable
private class FullScreenPlayback {
    private var player by mutableStateOf<MediaPlayer?>(null)
    var prepared by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var completed by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var aspect by mutableFloatStateOf(0f)
        private set
    /** Where the finger holds the slider, from 0 to 1. */
    var scrubbing by mutableStateOf<Float?>(null)
        private set
    var controlsVisible by mutableStateOf(true)
    /** Changes whenever the user touches a control, which keeps the controls up a little longer. */
    var interaction by mutableIntStateOf(0)

    fun open(path: String): MediaPlayer {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        mediaPlayer.setOnPreparedListener {
            prepared = true
            durationMs = it.duration.toLong().coerceAtLeast(0L)
            it.start()
            playing = true
        }
        mediaPlayer.setOnVideoSizeChangedListener { _, width, height ->
            if (width > 0 && height > 0) aspect = width.toFloat() / height
        }
        mediaPlayer.setOnCompletionListener {
            playing = false
            completed = true
            controlsVisible = true
            positionMs = durationMs
        }
        mediaPlayer.setOnErrorListener { _, _, _ ->
            failed = true
            true
        }
        runCatching {
            mediaPlayer.setDataSource(path)
            mediaPlayer.prepareAsync()
        }.onFailure { failed = true }
        return mediaPlayer
    }

    fun close(mediaPlayer: MediaPlayer) {
        runCatching { mediaPlayer.stop() }
        mediaPlayer.release()
        player = null
    }

    fun setSurface(surface: Surface?) {
        player?.setSurface(surface)
    }

    suspend fun followPosition() {
        while (playing) {
            player?.let { if (scrubbing == null) positionMs = it.currentPosition.toLong() }
            delay(200)
        }
    }

    suspend fun hideControlsWhenIdle() {
        if (controlsVisible && playing) {
            delay(2_500)
            controlsVisible = false
        }
    }

    fun togglePlay() {
        val mediaPlayer = player ?: return
        if (!prepared) return
        if (playing) {
            mediaPlayer.pause()
            playing = false
        } else {
            if (completed) {
                mediaPlayer.seekTo(0)
                completed = false
            }
            mediaPlayer.start()
            playing = true
        }
        interaction++
    }

    fun scrub(fraction: Float) {
        scrubbing = fraction
        interaction++
    }

    fun finishScrubbing() {
        scrubbing?.let { fraction ->
            val target = (fraction * durationMs).toLong()
            player?.seekTo(target.toInt())
            positionMs = target
            completed = false
        }
        scrubbing = null
    }
}

/** Full-screen player for a finished video, with scrubbing and auto-hiding controls. */
@Composable
internal fun FullScreenVideoPlayer(path: String, caption: PhotoCaption, onClose: () -> Unit) {
    val context = LocalContext.current
    // Neither a voice note nor the video is understood when both play.
    LaunchedEffect(Unit) { VoiceNotePlayback.getInstance(context).pause() }
    val playback = remember { FullScreenPlayback() }

    DisposableEffect(path) {
        val mediaPlayer = playback.open(path)
        onDispose { playback.close(mediaPlayer) }
    }
    LaunchedEffect(playback.playing) { playback.followPosition() }
    LaunchedEffect(playback.controlsVisible, playback.playing, playback.interaction) { playback.hideControlsWhenIdle() }

    ViewerDialog(
        onClose = onClose,
        onTap = { playback.controlsVisible = !playback.controlsVisible },
        picture = { VideoPicture(playback) }
    ) {
        if (playback.failed) {
            Text(
                text = stringResource(R.string.video_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = ViewerContent.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (!playback.prepared) {
            CircularProgressIndicator(
                color = ViewerContent,
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp)
            )
        }

        PlayPauseControl(playback)

        ViewerBar(
            visible = playback.controlsVisible,
            title = caption.sender ?: stringResource(R.string.you),
            subtitle = remember(caption) { caption.sentAt(context) },
            onClose = onClose
        ) {
            if (!playback.failed) {
                ViewerButton(
                    icon = PaperIcons.Share,
                    contentDescription = stringResource(R.string.cd_share_video),
                    onClick = {
                        playback.interaction++
                        shareStoredFile(context, path)
                    }
                )
            }
            if (canSaveToDownloads && !playback.failed) {
                ViewerButton(
                    icon = PaperIcons.Download,
                    contentDescription = stringResource(R.string.cd_save_video),
                    onClick = {
                        playback.interaction++
                        saveToDownloads(context, path)
                    }
                )
            }
        }

        PositionControl(playback)
    }
}

@Composable
private fun VideoPicture(playback: FullScreenPlayback) {
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture).also { playback.setSurface(it) }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        runCatching { playback.setSurface(null) }
                        surface?.release()
                        surface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        // Largest box of the video's aspect ratio that fits the screen (letterboxed).
        modifier = if (playback.aspect > 0f) Modifier.aspectRatio(playback.aspect) else Modifier.size(1.dp)
    )
}

@Composable
private fun BoxScope.PlayPauseControl(playback: FullScreenPlayback) {
    FadingControls(
        visible = playback.controlsVisible && playback.prepared && !playback.failed,
        modifier = Modifier.align(Alignment.Center)
    ) {
        PaperIconButton(
            icon = when {
                playback.completed -> PaperIcons.RotateCcw
                playback.playing -> Icons.Filled.Pause
                else -> Icons.Filled.PlayArrow
            },
            contentDescription = stringResource(if (playback.playing) R.string.cd_pause_video else R.string.cd_play_video),
            onClick = playback::togglePlay,
            size = 68.dp,
            iconSize = 34.dp,
            elevated = false,
            tint = ViewerContent,
            container = PictureScrim
        )
    }
}

/** The times and the slider along the bottom. */
@Composable
private fun BoxScope.PositionControl(playback: FullScreenPlayback) {
    FadingControls(
        visible = playback.controlsVisible && playback.prepared && !playback.failed,
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp)
                .clip(PaperShapes.Pill)
                .background(PictureScrim)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val scrubbing = playback.scrubbing
            val durationMs = playback.durationMs
            val positionMs = playback.positionMs
            val shown = scrubbing?.let { (it * durationMs).toLong() } ?: positionMs
            Text(text = formatVideoDuration(shown), style = PaperType.monoValue, color = ViewerContent)
            PaperSlider(
                value = scrubbing ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onValueChange = playback::scrub,
                onValueChangeFinished = playback::finishScrubbing,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            )
            Text(text = formatVideoDuration(durationMs), style = PaperType.monoValue, color = ViewerContent)
        }
    }
}
