package com.bitchat.android.ui.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.FileDownload
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.PaperType
import java.io.File

/**
 * Fullscreen image viewer with swipe navigation between multiple images
 * @param imagePaths List of all image file paths in the current chat
 * @param initialIndex Starting index of the current image in the list
 * @param onClose Callback when the viewer should be dismissed
 */
// Backward compatibility for single image (can be removed after updating all callers)
@Composable
fun FullScreenImageViewer(path: String, onClose: () -> Unit) {
    FullScreenImageViewer(listOf(path), 0, onClose)
}

/**
 * Fullscreen image viewer with swipe navigation between multiple images
 * @param imagePaths List of all image file paths in the current chat
 * @param initialIndex Starting index of the current image in the list
 * @param onClose Callback when the viewer should be dismissed
 */
@Composable
fun FullScreenImageViewer(imagePaths: List<String>, initialIndex: Int = 0, onClose: () -> Unit) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = imagePaths::size)

    if (imagePaths.isEmpty()) {
        onClose()
        return
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Immersive by design: the photograph sits on black in both themes, and the controls are
        // translucent paper circles floating over it.
        Surface(color = ViewerBackdrop) {
            Box(modifier = Modifier.fillMaxSize()) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    val currentPath = imagePaths[page]
                    val bmp = remember(currentPath) { try { android.graphics.BitmapFactory.decodeFile(currentPath) } catch (_: Exception) { null } }

                    bmp?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = stringResource(R.string.cd_image_index_of, page + 1, imagePaths.size),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } ?: ImageUnavailable()
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Image counter: a mono label in a translucent pill.
                    if (imagePaths.size > 1) {
                        Box(
                            modifier = Modifier
                                .background(ViewerControl, PaperShapes.Pill)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            MonoLabel(
                                text = stringResource(R.string.image_counter, pagerState.currentPage + 1, imagePaths.size),
                                color = ViewerContent,
                                style = PaperType.monoSection
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    PaperIconButton(
                        icon = Icons.Outlined.FileDownload,
                        contentDescription = stringResource(R.string.cd_save_current_image),
                        onClick = { saveToDownloads(context, imagePaths[pagerState.currentPage]) },
                        size = ViewerButtonSize,
                        iconSize = 21.dp,
                        elevated = false,
                        tint = ViewerContent,
                        container = ViewerControl
                    )
                    PaperIconButton(
                        icon = Icons.Filled.Close,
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

/** Shown in place of a picture that can no longer be decoded. */
@Composable
private fun ImageUnavailable() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .background(ViewerControl, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = ViewerContent.copy(alpha = 0.7f),
                modifier = Modifier.size(24.dp)
            )
        }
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

private fun saveToDownloads(context: android.content.Context, path: String) {
    runCatching {
        val name = File(path).name
        val mime = when {
            name.endsWith(".png", true) -> "image/png"
            name.endsWith(".webp", true) -> "image/webp"
            else -> "image/jpeg"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                File(path).inputStream().use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val v2 = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                context.contentResolver.update(uri, v2, null, null)
            }
            // Show toast message indicating the image has been saved
            Toast.makeText(context, context.getString(R.string.toast_image_saved), Toast.LENGTH_SHORT).show()
        }
    }.onFailure {
        // Optionally handle failure case (e.g., show error toast)
        Toast.makeText(context, context.getString(R.string.toast_failed_to_save_image), Toast.LENGTH_SHORT).show()
    }
}
