package com.bitchat.android.ui.media.capture

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.R
import com.bitchat.android.ui.media.PicturePill
import com.bitchat.android.ui.media.PictureScrim
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.media.applyVideoTransform
import com.bitchat.android.ui.media.formatVideoDuration
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperType

/**
 * A clip that was just recorded, playing over and over in the camera's frame so that it can be
 * judged. A tap pauses it and lets it go on.
 */
@Composable
internal fun ClipReview(path: String, modifier: Modifier = Modifier) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var paused by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(0L) }

    LifecycleResumeEffect(path) {
        val mediaPlayer = MediaPlayer()
        var prepared = false
        // Coming back, there is no picture until it plays.
        paused = false
        mediaPlayer.isLooping = true
        mediaPlayer.setOnPreparedListener {
            prepared = true
            durationMs = it.duration.toLong().coerceAtLeast(0L)
            if (!paused) it.start()
            player = it
        }
        mediaPlayer.setOnErrorListener { _, _, _ ->
            failed = true
            true
        }
        runCatching {
            mediaPlayer.setDataSource(path)
            mediaPlayer.prepareAsync()
        }.onFailure { failed = true }
        // It has sound, which must not go on behind another app.
        onPauseOrDispose {
            player = null
            if (prepared) runCatching { mediaPlayer.stop() }
            mediaPlayer.release()
        }
    }

    Box(
        modifier = modifier.clickable(
            enabled = !failed,
            interactionSource = null,
            indication = null,
            onClickLabel = stringResource(if (paused) R.string.cd_play_video else R.string.cd_pause_video)
        ) {
            paused = !paused
            player?.let { runCatching { if (paused) it.pause() else it.start() } }
        }
    ) {
        ClipPicture(player)
        if (failed) {
            Text(
                text = stringResource(R.string.video_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = ViewerContent,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        AnimatedVisibility(
            visible = paused,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .background(PictureScrim, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ViewerContent, modifier = Modifier.size(34.dp))
            }
        }
        if (durationMs > 0) {
            PicturePill(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                Text(formatVideoDuration(durationMs), style = PaperType.monoValue, color = ViewerContent)
            }
        }
    }
}

/** Fills the frame as the viewfinder did, so nothing jumps between recording and looking at it. */
@Composable
private fun ClipPicture(player: MediaPlayer?) {
    var surface by remember { mutableStateOf<Surface?>(null) }
    var videoWidth by remember { mutableStateOf(0) }
    var videoHeight by remember { mutableStateOf(0) }
    DisposableEffect(player, surface) {
        if (player != null) {
            videoWidth = player.videoWidth
            videoHeight = player.videoHeight
            player.setOnVideoSizeChangedListener { _, width, height ->
                videoWidth = width
                videoHeight = height
            }
            runCatching { player.setSurface(surface) }
        }
        onDispose {}
    }
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                // See-through until the first frame, so the viewfinder shows instead of black.
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture)
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        surface?.release()
                        surface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        update = { view ->
            applyVideoTransform(view, view.width, view.height, videoWidth, videoHeight, ContentScale.Crop)
        },
        modifier = Modifier.fillMaxSize()
    )
}
