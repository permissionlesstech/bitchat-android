package com.bitchat.android.ui.media

import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.tween
import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.ImageBitmap
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.media.decodeSampledFile
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import android.view.WindowManager
import android.graphics.Bitmap
import java.io.InputStream
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.PaperType
import java.io.File

/** Who sent a photo or video, null for ourselves, and when. */
internal data class PhotoCaption(val sender: String?, val sentAtMs: Long) {
    fun sentAt(context: Context): String = DateUtils.formatDateTime(
        context,
        sentAtMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME
    )
}

internal const val VIEWER_MAX_INPUT_SIDE = 16_384
internal const val VIEWER_MAX_DECODED_SIDE = 4_096
internal const val VIEWER_MAX_BYTES = 48L * 1024L * 1024L

/** A photo for the [FullScreenPhotoViewer], from wherever it is kept. */
internal class ViewerPhoto(
    /** What it is called once saved. */
    val name: String,
    val caption: PhotoCaption?,
    val decode: () -> Bitmap?,
    val open: () -> InputStream,
    /** Where it is on this phone; null for one that is only in memory. */
    val file: File? = null
) {
    constructor(path: String, caption: PhotoCaption? = null) : this(
        name = File(path).name,
        caption = caption,
        decode = {
            decodeSampledFile(
                path = path,
                maxInputSide = VIEWER_MAX_INPUT_SIDE,
                maxDecodedSide = VIEWER_MAX_DECODED_SIDE,
                maxBytes = VIEWER_MAX_BYTES,
                targetMaxSide = 2_560,
            )
        },
        open = { File(path).inputStream() },
        file = File(path)
    )
}

/** The photos of a chat at [paths], with who sent each of them. */
internal fun viewerPhotosOf(
    messages: List<BitchatMessage>,
    paths: List<String>,
    isOwn: (BitchatMessage) -> Boolean
): List<ViewerPhoto> {
    val byPath = messages.filter { it.type == BitchatMessageType.Image }.associateBy { it.content.trim() }
    return paths.map { path -> ViewerPhoto(path, byPath[path]?.photoCaption(isOwn)) }
}

internal fun BitchatMessage.photoCaption(isOwn: (BitchatMessage) -> Boolean) = PhotoCaption(
    sender = if (isOwn(this)) null else splitSuffix(sender).first,
    sentAtMs = timestamp.time
)

/**
 * Full-screen photos: swiped sideways from one to the next, pulled up or down to close, and
 * zoomed with two fingers or a double tap.
 */
@Composable
internal fun FullScreenPhotoViewer(photos: List<ViewerPhoto>, initialIndex: Int = 0, onClose: () -> Unit) {
    val context = LocalContext.current
    if (photos.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, photos.lastIndex),
        pageCount = photos::size
    )

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        BlackSystemBars()
        val scope = rememberCoroutineScope()
        val pull = rememberPullToClose()
        // Immersive by design: the photograph sits on black in both themes, and the controls are
        // translucent paper circles floating over it.
        Surface(color = pull.backdrop) {
            Box(modifier = Modifier.fillMaxSize()) {
                val zooms = remember(photos) { mutableStateMapOf<Int, PhotoZoom>() }
                val isZoomedIn = zooms[pagerState.currentPage]?.isZoomedIn == true
                // Each photo is whole again once another has taken its place.
                LaunchedEffect(pagerState.settledPage) {
                    zooms.forEach { (page, zoom) -> if (page != pagerState.settledPage) zoom.reset() }
                }
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        // Moves the photo itself while it is zoomed in.
                        .pullToClose(pull, enabled = !isZoomedIn, onClose = onClose)
                ) { page ->
                    val photo = photos[page]
                    val decoded = rememberDecoded(photo)
                    val bmp = decoded?.getOrNull()
                    val isUnavailable = decoded != null && bmp == null
                    // Comes up out of the dark, or over the small picture the chat had of it.
                    val reveal = animateFloatAsState(
                        if (decoded != null) 1f else 0f, tween(BitchatMotion.STANDARD_MS), label = "photoReveal"
                    )
                    val isRevealed by remember { derivedStateOf { reveal.value == 1f } }
                    val preview = rememberChatThumbnail(photo)
                    if (preview != null && !isRevealed) {
                        Image(
                            bitmap = preview,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = if (isUnavailable) 1f - reveal.value else 1f },
                            contentScale = ContentScale.Fit
                        )
                    }
                    if (bmp != null) {
                        val zoom = remember(bmp) { PhotoZoom(Size(bmp.width.toFloat(), bmp.height.toFloat())) }
                        DisposableEffect(zoom) {
                            zooms[page] = zoom
                            onDispose { if (zooms[page] === zoom) zooms.remove(page) }
                        }
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.cd_image_index_of, page + 1, photos.size),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = reveal.value }
                                .clipToBounds()
                                .zoomable(zoom),
                            contentScale = ContentScale.Fit
                        )
                    } else if (isUnavailable) {
                        ImageUnavailable(Modifier.graphicsLayer { alpha = reveal.value })
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .graphicsLayer { alpha = 1f - pull.leaving }
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Image counter: a mono label in a translucent pill.
                    if (photos.size > 1) {
                        Box(
                            modifier = Modifier
                                .background(ViewerControl, PaperShapes.Pill)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            MonoLabel(
                                text = stringResource(R.string.image_counter, pagerState.currentPage + 1, photos.size),
                                color = ViewerContent,
                                style = PaperType.monoSection
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    val photo = photos[pagerState.currentPage]
                    ViewerButton(PaperIcons.Share, stringResource(R.string.cd_share_photo), onClick = {
                        scope.launch { sharePhoto(context, photo) }
                    })
                    if (canSaveToDownloads) {
                        ViewerButton(PaperIcons.Download, stringResource(R.string.cd_save_current_image), onClick = {
                            saveToDownloads(context, photo.name, photo.open)
                        })
                    }
                    ViewerButton(PaperIcons.Close, stringResource(R.string.cd_close), onClick = onClose)
                }

                photos[pagerState.currentPage].caption?.let { caption ->
                    PhotoCaptionLine(
                        caption = caption,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .graphicsLayer { alpha = 1f - pull.leaving }
                    )
                }
            }
        }
    }
}

/** Who sent the photo and when, over its lower edge. */
@Composable
private fun PhotoCaptionLine(caption: PhotoCaption, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            // Readable on a bright photo too.
            .background(Brush.verticalGradient(listOf(Color.Transparent, ViewerBackdrop.copy(alpha = 0.7f))))
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
            )
            .padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, top = 40.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = caption.sender ?: stringResource(R.string.you),
            style = MaterialTheme.typography.titleMedium,
            color = ViewerContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = remember(caption) { caption.sentAt(context) },
            style = MaterialTheme.typography.bodySmall,
            color = ViewerContent.copy(alpha = 0.8f)
        )
    }
}

/** The picture of [photo], decoded off the main thread; null until that is done. */
@Composable
private fun rememberDecoded(photo: ViewerPhoto): Result<Bitmap?>? {
    var decoded by remember(photo) { mutableStateOf<Result<Bitmap?>?>(null) }
    LaunchedEffect(photo) { decoded = withContext(Dispatchers.IO) { runCatching(photo.decode) } }
    return decoded
}

/** The small picture that the chat shows of [photo], if it is still in memory. */
@Composable
private fun rememberChatThumbnail(photo: ViewerPhoto): ImageBitmap? {
    val widthPx = with(LocalDensity.current) { CHAT_IMAGE_CARD_WIDTH.roundToPx() }
    return remember(photo, widthPx) {
        photo.file?.let { ImageUtils.getCachedChatThumbnail(it.path, widthPx) }?.asImageBitmap()
    }
}

/** Shown in place of a picture that can no longer be decoded. */
@Composable
private fun ImageUnavailable(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        PaperHeroIcon(
            icon = PaperIcons.ImageOff,
            tint = ViewerContent.copy(alpha = 0.7f),
            size = PaperEmptyIconSize
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.image_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = ViewerContent.copy(alpha = 0.7f)
        )
    }
}

/** The dialog has its own window: without this its system bars keep the grey dialog scrim. */
@Composable
private fun BlackSystemBars() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
}
