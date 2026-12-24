package com.bitchat.android.ui.media

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.RequiresApi
import androidx.annotation.ChecksSdkIntAtLeast
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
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
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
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

/** A photo for the [FullScreenImageViewer], from wherever it is kept. */
internal class ViewerPhoto(
    /** What it is called once saved. */
    val name: String,
    val decode: () -> Bitmap?,
    val open: () -> InputStream
) {
    constructor(path: String) : this(
        name = File(path).name,
        decode = { BitmapFactory.decodeFile(path) },
        open = { File(path).inputStream() }
    )
}

/**
 * Full-screen photos, swiped sideways from one to the next and pulled up or down to close.
 *
 * @param imagePaths the files of all photos of the chat
 */
@Composable
fun FullScreenImageViewer(imagePaths: List<String>, initialIndex: Int = 0, onClose: () -> Unit) {
    FullScreenPhotoViewer(remember(imagePaths) { imagePaths.map(::ViewerPhoto) }, initialIndex, onClose)
}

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
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        .draggable(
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
                    val decoded = rememberDecoded(photo) ?: return@HorizontalPager
                    val bmp = decoded.getOrNull()

                    bmp?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = stringResource(R.string.cd_image_index_of, page + 1, photos.size),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } ?: ImageUnavailable()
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
                    if (canSaveImageToDownloads) {
                        PaperIconButton(
                            icon = PaperIcons.Download,
                            contentDescription = stringResource(R.string.cd_save_current_image),
                            onClick = {
                                photos.getOrNull(pagerState.currentPage)
                                    ?.let { savePhotoToDownloads(context, it) }
                            },
                            size = ViewerButtonSize,
                            iconSize = 21.dp,
                            elevated = false,
                            tint = ViewerContent,
                            container = ViewerControl
                        )
                    }
                    PaperIconButton(
                        icon = PaperIcons.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        onClick = onClose,
                        size = ViewerButtonSize,
                        iconSize = 21.dp,
                        elevated = false,
                        tint = ViewerContent,
                        container = ViewerControl
                    )
                }
            }
        }
    }
}

/** The picture of [photo], decoded off the main thread; null until that is done. */
@Composable
private fun rememberDecoded(photo: ViewerPhoto): Result<Bitmap?>? {
    var decoded by remember(photo) { mutableStateOf<Result<Bitmap?>?>(null) }
    LaunchedEffect(photo) { decoded = withContext(Dispatchers.IO) { runCatching(photo.decode) } }
    return decoded
}

/** Shown in place of a picture that can no longer be decoded. */
@Composable
private fun ImageUnavailable() {
    Column(
        modifier = Modifier.fillMaxSize(),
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

/** Before Android 10 there is no Downloads collection that an app can add to by itself. */
internal val canSaveImageToDownloads: Boolean
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

/** Copies the photo at [path] into the phone's Downloads and says how it went. */
internal fun saveImageToDownloads(context: Context, path: String) =
    savePhotoToDownloads(context, ViewerPhoto(path))

private fun savePhotoToDownloads(context: Context, photo: ViewerPhoto) {
    val app = context.applicationContext
    // Outlives the screen it was started from: leaving the viewer must not cut the copy short.
    CoroutineScope(Dispatchers.IO).launch {
        val saved = canSaveImageToDownloads &&
            runCatching { copyToDownloads(app, photo) }.getOrDefault(false)
        withContext(Dispatchers.Main) {
            Toast.makeText(
                app,
                if (saved) R.string.toast_image_saved else R.string.toast_failed_to_save_image,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun copyToDownloads(context: Context, photo: ViewerPhoto): Boolean {
    val name = photo.name
    val mime = when {
        name.endsWith(".png", true) -> "image/png"
        name.endsWith(".webp", true) -> "image/webp"
        else -> "image/jpeg"
    }
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
    try {
        resolver.openOutputStream(uri).use { out ->
            photo.open().use { it.copyTo(checkNotNull(out)) }
        }
        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
    } catch (error: Exception) {
        // Otherwise an empty or half a photo stays behind in Downloads.
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
    return true
}
