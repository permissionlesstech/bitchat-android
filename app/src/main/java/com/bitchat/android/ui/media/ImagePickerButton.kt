package com.bitchat.android.ui.media

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.ui.ComposerActionSurface
import com.bitchat.android.ui.ComposerIconSize
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-scoped IO executor for image downscaling after picker/camera return. Keeping this work
 * off the button's transient composition scope ensures typing, recording, or leaving the composer
 * mid-downscale never silently drops the selected photo or leaks raw camera JPEGs.
 */
private val ImageProcessingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Picks a photo with a tap, or takes one with a long press. [onImageReady] gets the conversation
 * the button was pressed in, whatever is on screen by the time the photo is ready.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImagePickerButton(
    peerID: String?,
    channel: String?,
    modifier: Modifier = Modifier,
    prepareImage: (Context, Uri) -> String? = { context, uri ->
        ImageUtils.downscaleAndSaveToAppFiles(context, uri)
    },
    onImageReady: (peerID: String?, channel: String?, path: String) -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    var capturedImagePath by rememberSaveable { mutableStateOf<String?>(null) }
    // Saved, because the camera or picker may outlive this activity.
    var forPeerID by rememberSaveable { mutableStateOf<String?>(null) }
    var forChannel by rememberSaveable { mutableStateOf<String?>(null) }
    fun rememberDestination() {
        forPeerID = peerID
        forChannel = channel
    }
    val latestOnImageReady by rememberUpdatedState(onImageReady)

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val callback = latestOnImageReady
            val toPeerID = forPeerID
            val toChannel = forChannel
            ImageProcessingScope.launch {
                val outPath = prepareImage(appContext, uri)
                if (!outPath.isNullOrBlank()) {
                    withContext(Dispatchers.Main) { callback(toPeerID, toChannel, outPath) }
                }
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val path = capturedImagePath
        if (success && !path.isNullOrBlank()) {
            val callback = latestOnImageReady
            val toPeerID = forPeerID
            val toChannel = forChannel
            ImageProcessingScope.launch {
                val outPath = try {
                    ImageUtils.downscalePathAndSaveToAppFiles(appContext, path)
                } finally {
                    runCatching { File(path).delete() }
                }
                if (!outPath.isNullOrBlank()) {
                    withContext(Dispatchers.Main) { callback(toPeerID, toChannel, outPath) }
                }
            }
        } else {
            // Cleanup on cancel/failure
            path?.let { runCatching { File(it).delete() } }
        }
        capturedImagePath = null
    }

    fun startCameraCapture() {
        try {
            val dir = File(context.filesDir, "images/outgoing").apply { mkdirs() }
            val file = File(dir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                file
            )
            capturedImagePath = file.absolutePath
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            android.util.Log.e("ImagePickerButton", "Camera capture failed", e)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startCameraCapture()
        }
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // Shares the composer's button treatment so camera, microphone and send read as one set.
    ComposerActionSurface(
        isActive = false,
        isPressed = isPressed,
        modifier = modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = {
                rememberDestination()
                imagePicker.launch("image/*")
            },
            onLongClick = {
                rememberDestination()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    startCameraCapture()
                } else {
                    permissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }
        )
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Camera,
            contentDescription = stringResource(com.bitchat.android.R.string.pick_image),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize)
        )
    }

    // No custom preview: native camera UI handles confirmation
}
