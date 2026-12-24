package com.bitchat.android.ui.media

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.ImageBitmap
import com.bitchat.android.features.media.ImageUtils
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.splitSuffix
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.abs
import com.bitchat.android.ui.theme.BitchatMotion
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import android.view.WindowManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.PaperType
import java.io.File

/** Who sent a photo, null for ourselves, and when. */
internal data class PhotoCaption(val sender: String?, val sentAtMs: Long)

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
        decode = { BitmapFactory.decodeFile(path) },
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
        val pull = remember { Animatable(0f) }
        val density = LocalDensity.current
        val closeDistance = with(density) { 96.dp.toPx() }
        val closeVelocity = with(density) { 900.dp.toPx() }
        // How far the picture is on its way out: 0 at rest, 1 once letting go closes the viewer.
        val leaving = (abs(pull.value) / closeDistance).coerceIn(0f, 1f)
        // Immersive by design: the photograph sits on black in both themes, and the controls are
        // translucent paper circles floating over it.
        Surface(color = ViewerBackdrop.copy(alpha = 1f - 0.45f * leaving)) {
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
                        .draggable(
                            // Moves the photo itself while it is zoomed in.
                            enabled = !isZoomedIn,
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { delta ->
                                scope.launch { pull.snapTo(pull.value + delta) }
                            },
                            onDragStopped = { velocity ->
                                if (abs(pull.value) > closeDistance || abs(velocity) > closeVelocity) {
                                    onClose()
                                } else {
                                    pull.animateTo(0f, tween(BitchatMotion.STANDARD_MS))
                                }
                            }
                        )
                        .graphicsLayer {
                            translationY = pull.value
                            scaleX = 1f - 0.08f * leaving
                            scaleY = scaleX
                        }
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
                        .graphicsLayer { alpha = 1f - leaving }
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
                    ViewerButton(PaperIcons.Share, R.string.cd_share_photo) {
                        scope.launch { sharePhoto(context, photo) }
                    }
                    if (canSaveToDownloads) {
                        ViewerButton(PaperIcons.Download, R.string.cd_save_current_image) {
                            saveToDownloads(context, photo.name, photo.open)
                        }
                    }
                    ViewerButton(PaperIcons.Close, R.string.cd_close, onClose)
                }

                photos[pagerState.currentPage].caption?.let { caption ->
                    PhotoCaptionLine(
                        caption = caption,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .graphicsLayer { alpha = 1f - leaving }
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: ImageVector, @StringRes description: Int, onClick: () -> Unit) {
    PaperIconButton(
        icon = icon,
        contentDescription = stringResource(description),
        onClick = onClick,
        size = ViewerButtonSize,
        iconSize = 21.dp,
        elevated = false,
        tint = ViewerContent,
        container = ViewerControl
    )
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
            text = remember(caption) {
                DateUtils.formatDateTime(
                    context,
                    caption.sentAtMs,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME
                )
            },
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

/*
 * The viewer is a darkroom in both themes: these are the only fixed colours, and they belong to
 * the photograph's backdrop rather than to the paper interface around it.
 */
private val ViewerBackdrop = Color.Black
private val ViewerContent = Color.White
private val ViewerControl = Color.White.copy(alpha = 0.14f)
private val ViewerButtonSize = 44.dp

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
