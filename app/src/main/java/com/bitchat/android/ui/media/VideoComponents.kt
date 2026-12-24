package com.bitchat.android.ui.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.view.WindowManager
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.video.LiveVideoStreamInfo
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.ui.media.capture.Darkroom
import com.bitchat.android.ui.media.capture.ViewerBackdrop
import com.bitchat.android.ui.media.capture.ViewerContent
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Conversation-scoped video actions the composer needs; built by the chat view model. */
class VideoComposerActions(
    /** False where only photos can be sent, such as a group or a contact who left the mesh. */
    val canSendVideo: (peer: String?, channel: String?) -> Boolean,
    /** Null when the conversation cannot carry a live stream right now. */
    val createLiveTarget: (peer: String?, channel: String?) -> LiveVideoTarget?
)

fun formatVideoDuration(ms: Long): String {
    val totalSeconds = (ms / 1_000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

/** Red "● LIVE 0:42" pill with a breathing dot. */
@Composable
fun LiveBadge(startedAtMs: Long?, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "liveDot")
    val dotAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "liveDotAlpha"
    )
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs) {
        while (startedAtMs != null) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    // It lies on the picture, so it has the picture's red whatever the theme.
    Darkroom {
        val palette = LocalPaperPalette.current
        Row(
            modifier = modifier
                .clip(PaperShapes.Pill)
                .background(palette.accentRed)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            PaperDot(color = palette.onAccentRed, size = 6.dp, modifier = Modifier.graphicsLayer { alpha = dotAlpha })
            Text(text = stringResource(R.string.video_live_badge), style = PaperType.monoLabel, color = palette.onAccentRed)
            if (startedAtMs != null) {
                Text(text = formatVideoDuration(now - startedAtMs), style = PaperType.monoLabel, color = palette.onAccentRed)
            }
        }
    }
}

/**
 * Four-bar signal meter from recent pre-FEC packet loss, drawn on the picture. Loss is only
 * measured on packets around it, so a stream gone silent shows the lowest level instead.
 */
@Composable
fun SignalBars(stream: LiveVideoStreamInfo?, modifier: Modifier = Modifier) {
    val loss = if (stream?.reconnecting == true) 1.0 else stream?.loss ?: 0.0
    // The picture is dark whatever the theme, so the warnings take their night colours.
    Darkroom {
        val palette = LocalPaperPalette.current
        val level = when {
            loss < 0.05 -> 4
            loss < 0.15 -> 3
            loss < 0.30 -> 2
            else -> 1
        }
        val color = when (level) {
            4, 3 -> ViewerContent
            2 -> palette.accentOrange
            else -> palette.accentRed
        }
        Canvas(modifier = modifier.size(width = 16.dp, height = 12.dp)) {
            val barWidth = size.width / 5.5f
            for (bar in 0 until 4) {
                val barHeight = size.height * (bar + 1) / 4f
                drawRoundRect(
                    color = if (bar < level) color else ViewerContent.copy(alpha = 0.3f),
                    topLeft = Offset(bar * barWidth * 1.5f, size.height - barHeight),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(1.5f, 1.5f)
                )
            }
        }
    }
}

/** Draws the live stream via a zero-copy hardware TextureView Surface, or a joining placeholder. */
@Composable
fun LiveVideoFrameView(
    messageID: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    val context = LocalContext.current
    val manager = remember(context) { LiveVideoManager.getInstance(context) }
    val live by manager.live.collectAsState()
    val info = live[messageID]
    val renderedFlow = remember(messageID, info != null) { manager.hasRenderedFrame(messageID) }
    val hasFrame = renderedFlow?.collectAsState()?.value == true
    val videoWidth = info?.width ?: 144
    val videoHeight = info?.height ?: 192
    val surfaceHolder = remember(messageID) { arrayOfNulls<android.view.Surface>(1) }

    DisposableEffect(messageID) {
        onDispose {
            surfaceHolder[0]?.let { surface ->
                manager.detachSurface(messageID, surface)
                runCatching { surface.release() }
                surfaceHolder[0] = null
            }
        }
    }

    Box(modifier = modifier.background(ViewerBackdrop), contentAlignment = Alignment.Center) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.view.TextureView(ctx).apply {
                    isOpaque = true
                    surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                            applyVideoTransform(this@apply, w, h, videoWidth, videoHeight, contentScale)
                            val surface = android.view.Surface(st)
                            surfaceHolder[0] = surface
                            manager.attachSurface(messageID, surface)
                        }

                        override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                            applyVideoTransform(this@apply, w, h, videoWidth, videoHeight, contentScale)
                        }

                        override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                            surfaceHolder[0]?.let { surface ->
                                manager.detachSurface(messageID, surface)
                                runCatching { surface.release() }
                                surfaceHolder[0] = null
                            }
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
                    }
                }
            },
            update = { view ->
                if (view.width > 0 && view.height > 0) {
                    applyVideoTransform(view, view.width, view.height, videoWidth, videoHeight, contentScale)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (!hasFrame) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = ViewerContent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.video_joining_live),
                    style = MaterialTheme.typography.labelMedium,
                    color = ViewerContent.copy(alpha = 0.85f)
                )
            }
        }
    }
}

internal fun applyVideoTransform(
    view: android.view.TextureView,
    viewWidth: Int,
    viewHeight: Int,
    videoWidth: Int,
    videoHeight: Int,
    contentScale: ContentScale
) {
    if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return
    val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
    val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
    var scaleX = 1f
    var scaleY = 1f
    val crop = contentScale == ContentScale.Crop
    if ((videoAspect > viewAspect) == crop) {
        scaleX = videoAspect / viewAspect
    } else {
        scaleY = viewAspect / videoAspect
    }
    val matrix = android.graphics.Matrix()
    matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
    view.setTransform(matrix)
}

/** First-frame thumbnail and duration of a local MP4, cached in memory. */
data class VideoPreview(val thumbnail: Bitmap?, val durationMs: Long, val width: Int, val height: Int)

object VideoPreviews {
    private val cache = LruCache<String, VideoPreview>(24)
    private val latest = LruCache<String, VideoPreview>(24)

    /** The preview last made for [path], so a row scrolled back into view has its shape at once. */
    fun cached(path: String): VideoPreview? = latest.get(path)

    suspend fun load(path: String): VideoPreview? = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.isFile || file.length() == 0L) return@withContext null
        val key = "$path:${file.lastModified()}:${file.length()}"
        cache.get(key)?.let { cached ->
            latest.put(path, cached)
            return@withContext cached
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (rotation % 180 != 0) width = height.also { height = width }
            // A frame a little in avoids black fade-ins; fall back to the first sync frame.
            val frame = retriever.getFrameAtTime(minOf(500_000L, duration * 500L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
            VideoPreview(frame, duration, width, height).also {
                cache.put(key, it)
                latest.put(path, it)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}

@Composable
fun rememberVideoPreview(path: String): VideoPreview? {
    var preview by remember(path) { mutableStateOf(VideoPreviews.cached(path)) }
    LaunchedEffect(path) { preview = VideoPreviews.load(path) }
    return preview
}

/** Hides system bars and keeps the screen awake while a full-screen video dialog is shown. */
@Composable
fun ImmersiveDialogEffect() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        window?.let {
            WindowCompat.setDecorFitsSystemWindows(it, false)
            it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowCompat.getInsetsController(it, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
