package com.bitchat.android.ui.media

import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSlider
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Distraction-free live viewer: just the stream, with controls that fade away. Tap toggles the
 * controls, double-tap switches between fit and fill, and pulling the picture away closes it.
 */
@Composable
fun FullScreenLiveVideoViewer(
    messageID: String,
    senderNickname: String,
    ended: Boolean,
    onReplay: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val manager = remember(context) { LiveVideoManager.getInstance(context) }
    val live by manager.live.collectAsState()
    val muted by manager.mutedStreams.collectAsState()
    val info = live[messageID]
    var controlsVisible by remember { mutableStateOf(true) }
    var fill by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    LaunchedEffect(controlsVisible, interaction, ended) {
        if (controlsVisible && !ended) {
            delay(3_500)
            controlsVisible = false
        }
    }

    ViewerDialog(
        onClose = onClose,
        onTap = { controlsVisible = !controlsVisible },
        onDoubleTap = { fill = !fill; interaction++ },
        picture = {
            LiveVideoFrameView(
                messageID = messageID,
                contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    ) {
        if ((info?.frozen == true || info?.reconnecting == true) && !ended) {
            PicturePill(
                modifier = Modifier.align(Alignment.Center),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
            ) {
                CircularProgressIndicator(color = ViewerContent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (info.reconnecting) R.string.video_reconnecting else R.string.video_weak_signal_reconnecting
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = ViewerContent
                )
            }
        }

        if (ended) {
            LiveEndedCard(senderNickname, onReplay, Modifier.align(Alignment.Center))
        }

        ViewerBar(
            visible = controlsVisible || ended,
            title = senderNickname,
            subtitle = info?.let { stringResource(R.string.video_live_rate, it.receivedKbps) },
            onClose = onClose
        ) {
            if (!ended) {
                PicturePill(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    SignalBars(info)
                }
                LiveBadge(startedAtMs = info?.startedAtMs)
            }
        }

        FadingControls(
            visible = controlsVisible && info?.hasAudio == true && !ended,
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            val isMuted = messageID in muted
            ViewerButton(
                icon = if (isMuted) PaperIcons.VolumeOff else PaperIcons.Volume,
                contentDescription = stringResource(if (isMuted) R.string.cd_unmute else R.string.cd_mute),
                onClick = {
                    manager.setMuted(messageID, !isMuted)
                    interaction++
                },
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(PaperSpacing.Screen)
            )
        }
    }
}

/** What a viewer sees once the stream they were watching is over. */
@Composable
private fun LiveEndedCard(senderNickname: String, onReplay: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    PaperCard(
        modifier = modifier.padding(horizontal = 32.dp),
        contentPadding = PaddingValues(24.dp)
    ) {
        Text(
            text = stringResource(R.string.video_live_ended),
            style = PaperType.title,
            color = palette.ink,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.video_live_ended_by, senderNickname),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(20.dp))
        PaperButton(
            text = stringResource(R.string.video_watch_replay),
            onClick = onReplay,
            leadingIcon = PaperIcons.RotateCcw,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
    }
}

/** Full-screen player for a finished video, with scrubbing and auto-hiding controls. */
@Composable
fun FullScreenVideoPlayer(path: String, title: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var aspect by remember { mutableFloatStateOf(0f) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }

    DisposableEffect(path) {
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
        onDispose {
            runCatching { mediaPlayer.stop() }
            mediaPlayer.release()
            player = null
        }
    }

    LaunchedEffect(playing) {
        while (playing) {
            player?.let { if (scrubbing == null) positionMs = it.currentPosition.toLong() }
            delay(200)
        }
    }
    LaunchedEffect(controlsVisible, playing, interaction) {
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

    ViewerDialog(
        onClose = onClose,
        onTap = { controlsVisible = !controlsVisible },
        picture = {
            AndroidView(
                factory = { context ->
                    TextureView(context).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            private var surface: Surface? = null
                            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                                surface = Surface(texture).also { player?.setSurface(it) }
                            }
                            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                                runCatching { player?.setSurface(null) }
                                surface?.release()
                                surface = null
                                return true
                            }
                            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                        }
                    }
                },
                // Largest box of the video's aspect ratio that fits the screen (letterboxed).
                modifier = if (aspect > 0f) Modifier.aspectRatio(aspect) else Modifier.size(1.dp)
            )
        }
    ) {
        if (failed) {
            Text(
                text = stringResource(R.string.video_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = ViewerContent.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (!prepared) {
            CircularProgressIndicator(
                color = ViewerContent,
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp)
            )
        }

        FadingControls(
            visible = controlsVisible && prepared && !failed,
            modifier = Modifier.align(Alignment.Center)
        ) {
            PaperIconButton(
                icon = when {
                    completed -> PaperIcons.RotateCcw
                    playing -> Icons.Filled.Pause
                    else -> Icons.Filled.PlayArrow
                },
                contentDescription = stringResource(if (playing) R.string.cd_pause_video else R.string.cd_play_video),
                onClick = ::togglePlay,
                size = 68.dp,
                iconSize = 34.dp,
                elevated = false,
                tint = ViewerContent,
                container = PictureScrim
            )
        }

        ViewerBar(visible = controlsVisible, title = title, subtitle = null, onClose = onClose) {
            if (canSaveVideoToGallery && !failed) {
                ViewerButton(
                    icon = PaperIcons.Download,
                    contentDescription = stringResource(R.string.cd_save_video),
                    onClick = {
                        interaction++
                        saveVideo(context, path)
                    }
                )
            }
        }

        FadingControls(
            visible = controlsVisible && prepared && !failed,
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
                val shown = scrubbing?.let { (it * durationMs).toLong() } ?: positionMs
                Text(text = formatVideoDuration(shown), style = PaperType.monoValue, color = ViewerContent)
                PaperSlider(
                    value = scrubbing ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = {
                        scrubbing = it
                        interaction++
                    },
                    onValueChangeFinished = {
                        scrubbing?.let { fraction ->
                            val target = (fraction * durationMs).toLong()
                            player?.seekTo(target.toInt())
                            positionMs = target
                            completed = false
                        }
                        scrubbing = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                )
                Text(text = formatVideoDuration(durationMs), style = PaperType.monoValue, color = ViewerContent)
            }
        }
    }
}

// MARK: - Shared chrome

/** The full-screen darkroom both viewers share: the picture on black, put away by pulling it. */
@Composable
private fun ViewerDialog(
    onClose: () -> Unit,
    onTap: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    picture: @Composable () -> Unit,
    controls: @Composable BoxScope.() -> Unit
) {
    val latestTap by rememberUpdatedState(onTap)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false
        )
    ) {
        ImmersiveDialogEffect()
        val pull = rememberPullToClose()
        Darkroom {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind { drawRect(pull.backdrop) }
                    .pointerInput(onDoubleTap != null) {
                        detectTapGestures(
                            onTap = { latestTap() },
                            onDoubleTap = if (latestDoubleTap != null) ({ latestDoubleTap?.invoke() }) else null
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pullToClose(pull, onClose),
                    contentAlignment = Alignment.Center
                ) { picture() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - pull.leaving },
                    content = controls
                )
            }
        }
    }
}

/** Who sent the video, with its actions and the way out at the end, as in the photo viewer. */
@Composable
private fun BoxScope.ViewerBar(
    visible: Boolean,
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    FadingControls(visible = visible, modifier = Modifier.align(Alignment.TopCenter)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(PictureScrim, Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ViewerContent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = PaperType.monoLabel,
                        color = ViewerContent.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            actions()
            ViewerButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_close),
                onClick = onClose
            )
        }
    }
}

@Composable
private fun FadingControls(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
        modifier = modifier
    ) { content() }
}

// MARK: - Saving

/** Before Android 10 the gallery only takes files from apps holding the storage permission. */
internal val canSaveVideoToGallery: Boolean
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

/** Copies the video at [path] into the phone's gallery and says how it went. */
internal fun saveVideo(context: Context, path: String) {
    val app = context.applicationContext
    // Outlives the screen it was started from: leaving the player must not cut the copy short.
    CoroutineScope(Dispatchers.IO).launch {
        val saved = saveVideoToGallery(app, path)
        withContext(Dispatchers.Main) {
            Toast.makeText(
                app,
                if (saved) R.string.toast_video_saved else R.string.toast_failed_to_save_video,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

internal fun videoMimeTypeForName(name: String): String = when {
    name.endsWith(".webm", ignoreCase = true) -> "video/webm"
    name.endsWith(".mov", ignoreCase = true) -> "video/quicktime"
    name.endsWith(".mkv", ignoreCase = true) -> "video/x-matroska"
    else -> "video/mp4"
}

internal fun saveVideoToGallery(context: Context, path: String): Boolean {
    val source = File(path)
    if (!source.isFile || source.length() <= 0L) return false
    val rawName = source.name.ifBlank { "bitchat_${System.currentTimeMillis()}.mp4" }
    val displayName = if (rawName.contains('.')) rawName else "$rawName.mp4"
    val mime = videoMimeTypeForName(displayName)
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Bitchat")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
    }
    val uri = runCatching {
        resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
    }.getOrNull() ?: return false
    return try {
        val out = resolver.openOutputStream(uri) ?: error("Could not open MediaStore output stream")
        out.use { output ->
            source.inputStream().use { input -> input.copyTo(output) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
        }
        true
    } catch (_: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}
