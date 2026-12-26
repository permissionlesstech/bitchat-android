package com.bitchat.android.ui.media.capture

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.flow.collectLatest

/**
 * The player behind [ClipReview]. Seeking takes a moment, and a finger on the timeline asks for more
 * pictures than can be found meanwhile, so only the latest wish waits for the one under way.
 */
private class ClipPlayer(val media: MediaPlayer) {
    /** Where it was last sent or seen to be. */
    var atMs = -1L
        private set
    private var seeking = false
    private var next: Long? = null
    private var completed = false

    init {
        media.setOnSeekCompleteListener {
            seeking = false
            next?.let { wish ->
                next = null
                seek(wish)
            }
        }
        media.setOnCompletionListener { completed = true }
    }

    fun seek(ms: Long) {
        atMs = ms
        if (seeking) {
            next = ms
            return
        }
        seeking = true
        completed = false
        runCatching { media.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }.onFailure { seeking = false }
    }

    fun start() {
        runCatching { media.start() }
    }

    fun pause() {
        runCatching { if (media.isPlaying) media.pause() }
    }

    /** Where the playback has got to, or null while it is on its way to another place. */
    fun playedToMs(): Long? = when {
        seeking -> null
        completed -> Long.MAX_VALUE
        else -> runCatching { media.currentPosition.toLong() }.getOrNull()?.also { atMs = it }
    }
}

/**
 * A clip that was just recorded, in the camera's frame. It rests on its first picture until a tap plays
 * it, then goes round within the part that [trim] keeps. Dragging on the timeline shows the picture there.
 */
@Composable
internal fun ClipReview(path: String, trim: ClipTrim, poster: ImageBitmap?, modifier: Modifier = Modifier) {
    var player by remember { mutableStateOf<ClipPlayer?>(null) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var failed by remember { mutableStateOf(false) }

    LifecycleResumeEffect(path) {
        val mediaPlayer = MediaPlayer()
        var prepared = false
        mediaPlayer.setOnPreparedListener {
            prepared = true
            player = ClipPlayer(it)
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
            trim.pause()
            player = null
            if (prepared) runCatching { mediaPlayer.stop() }
            mediaPlayer.release()
        }
    }

    // Without a surface there would be no picture to see after a seek.
    LaunchedEffect(player, surface, trim) {
        val current = player ?: return@LaunchedEffect
        runCatching { current.media.setSurface(surface) }
        if (surface == null) return@LaunchedEffect
        current.seek(trim.positionMs)
        // A screen reader moves things in one go, without holding them, so a move starts this over too.
        snapshotFlow { if (trim.playing && trim.held == null) trim.moves else null }.collectLatest { running ->
            if (running == null) {
                current.pause()
                snapshotFlow { trim.positionMs }.collect { if (it != current.atMs) current.seek(it) }
            } else {
                if (trim.positionMs != current.atMs) current.seek(trim.positionMs)
                current.start()
                while (true) {
                    withFrameNanos { }
                    val at = current.playedToMs() ?: continue
                    if (!trim.playedTo(at)) {
                        current.seek(trim.startMs)
                        current.start()
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier.clickable(
            enabled = !failed,
            interactionSource = null,
            indication = null,
            onClickLabel = stringResource(if (trim.playing) R.string.cd_pause_video else R.string.cd_play_video),
            onClick = trim::togglePlaying
        )
    ) {
        // Stands in until the player has its first picture, or the live viewfinder would show through.
        if (poster != null) {
            Image(poster, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        ClipPicture(player?.media, onSurface = { surface = it })
        if (failed) {
            Text(
                text = stringResource(R.string.video_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = ViewerContent,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        AnimatedVisibility(
            visible = !trim.playing && trim.held == null && !failed,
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
        // Makes way for the exact time above an end that is being dragged.
        AnimatedVisibility(
            visible = trim.held == null || trim.held == ClipGrip.PLAYHEAD,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
        ) {
            val text by remember(trim) {
                derivedStateOf {
                    formatVideoDuration(trim.positionMs - trim.startMs) + " / " + formatVideoDuration(trim.lengthMs)
                }
            }
            PicturePill { Text(text, style = PaperType.monoValue, color = ViewerContent) }
        }
    }
}

/** Fills the frame as the viewfinder did, so nothing jumps between recording and looking at it. */
@Composable
private fun ClipPicture(player: MediaPlayer?, onSurface: (Surface?) -> Unit) {
    var surface by remember { mutableStateOf<Surface?>(null) }
    val latestOnSurface by rememberUpdatedState(onSurface)
    var videoWidth by remember { mutableStateOf(0) }
    var videoHeight by remember { mutableStateOf(0) }
    DisposableEffect(player) {
        if (player != null) {
            videoWidth = player.videoWidth
            videoHeight = player.videoHeight
            player.setOnVideoSizeChangedListener { _, width, height ->
                videoWidth = width
                videoHeight = height
            }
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
                        surface = Surface(texture).also { latestOnSurface(it) }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        latestOnSurface(null)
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
