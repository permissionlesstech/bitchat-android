package com.bitchat.android.ui.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.ui.AttachmentKind
import com.bitchat.android.ui.ComposerAttachment
import com.bitchat.android.ui.ComposerProblem
import com.bitchat.android.ui.placefeed.findActivity
import com.bitchat.android.util.AppConstants
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AttachmentPicker"

/**
 * Outlives the composer, so leaving the chat while a photo is scaled down neither loses the photo
 * nor leaves the camera's original behind.
 */
private val PreparationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** The app's copy of what was chosen, or why there is none. Exactly one of them is set. */
internal data class PreparedAttachment(
    val path: String? = null,
    val problem: ComposerProblem? = null
)

/** Opens the camera, the photos or the files. What was chosen comes back through its callbacks. */
@Stable
class AttachmentPicker internal constructor(
    val takePhoto: () -> Unit,
    val pickPhoto: () -> Unit,
    val pickFile: () -> Unit
) {
    internal var preparations by mutableIntStateOf(0)

    /** Something was chosen and is being copied or scaled down. */
    val isPreparing: Boolean get() = preparations > 0
}

/**
 * The picker for the chat with [peerID], or else the public [channel] or `#mesh`. [onReady] gets
 * the chat the picker was opened in, whatever is on screen by the time the attachment is ready.
 */
@Composable
internal fun rememberAttachmentPicker(
    peerID: String?,
    channel: String?,
    preparePhoto: (Context, Uri) -> PreparedAttachment = ::preparePickedPhoto,
    onProblem: (ComposerProblem) -> Unit,
    onReady: (peerID: String?, channel: String?, ComposerAttachment) -> Unit
): AttachmentPicker {
    val context = LocalContext.current
    val appContext = context.applicationContext
    // Saved, because the camera or picker may outlive this activity.
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var forPeerID by rememberSaveable { mutableStateOf<String?>(null) }
    var forChannel by rememberSaveable { mutableStateOf<String?>(null) }
    val latestPeerID by rememberUpdatedState(peerID)
    val latestChannel by rememberUpdatedState(channel)
    val latestOnReady by rememberUpdatedState(onReady)
    val latestOnProblem by rememberUpdatedState(onProblem)
    val pickerRef = remember { arrayOfNulls<AttachmentPicker>(1) }

    fun prepare(kind: AttachmentKind, work: () -> PreparedAttachment) {
        val picker = pickerRef[0]
        val ready = latestOnReady
        val toPeerID = forPeerID
        val toChannel = forChannel
        if (picker != null) picker.preparations++
        PreparationScope.launch {
            val prepared = work()
            withContext(Dispatchers.Main) {
                if (picker != null) picker.preparations--
                prepared.path?.let { ready(toPeerID, toChannel, ComposerAttachment(it, kind)) }
                prepared.problem?.let { latestOnProblem(it) }
            }
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) prepare(AttachmentKind.Photo) { preparePhoto(appContext, uri) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The picker's temporary grant covers the copy; a persisted one would outlive a panic wipe.
        if (uri != null) prepare(AttachmentKind.File) { preparePickedFile(appContext, uri) }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { isTaken ->
        cameraPath?.let { path ->
            if (isTaken) {
                prepare(AttachmentKind.Photo) { prepareTakenPhoto(appContext, path) }
            } else {
                runCatching { File(path).delete() }
            }
        }
        cameraPath = null
    }

    fun openCamera() {
        try {
            val folder = File(context.filesDir, "images/outgoing").apply { mkdirs() }
            val file = File(folder, "camera_${System.currentTimeMillis()}.jpg")
            cameraPath = file.absolutePath
            camera.launch(
                FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not open the camera", e)
            cameraPath = null
            latestOnProblem(ComposerProblem.CameraUnavailable)
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        when {
            isGranted -> openCamera()
            context.isPermissionBlocked(Manifest.permission.CAMERA) ->
                latestOnProblem(ComposerProblem.CameraBlocked)
        }
    }

    fun <I> open(launcher: ActivityResultLauncher<I>, input: I, problem: ComposerProblem) {
        forPeerID = latestPeerID
        forChannel = latestChannel
        try {
            launcher.launch(input)
        } catch (e: Exception) {
            Log.e(TAG, "Could not open the picker", e)
            latestOnProblem(problem)
        }
    }

    return remember {
        AttachmentPicker(
            takePhoto = {
                forPeerID = latestPeerID
                forChannel = latestChannel
                val permission = Manifest.permission.CAMERA
                if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                    openCamera()
                } else {
                    cameraPermission.launch(permission)
                }
            },
            pickPhoto = { open(photos, "image/*", ComposerProblem.PhotoUnreadable) },
            pickFile = { open(files, arrayOf("*/*"), ComposerProblem.FileUnreadable) }
        ).also { pickerRef[0] = it }
    }
}

/**
 * Whether Android no longer asks for [permission], right after it was refused. Only the system
 * settings can turn it on then.
 */
internal fun Context.isPermissionBlocked(permission: String): Boolean {
    val activity = findActivity() ?: return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

private fun preparePickedPhoto(context: Context, uri: Uri): PreparedAttachment =
    photoOrProblem(ImageUtils.downscaleAndSaveToAppFiles(context, uri))

private fun prepareTakenPhoto(context: Context, path: String): PreparedAttachment = try {
    photoOrProblem(ImageUtils.downscalePathAndSaveToAppFiles(context, path))
} finally {
    runCatching { File(path).delete() }
}

private fun photoOrProblem(path: String?): PreparedAttachment =
    if (path.isNullOrBlank()) PreparedAttachment(problem = ComposerProblem.PhotoUnreadable)
    else PreparedAttachment(path)

/** Asks for the size first, so that a film of several gigabytes is not copied for nothing. */
private fun preparePickedFile(context: Context, uri: Uri): PreparedAttachment {
    val limit = AppConstants.Media.MAX_FILE_SIZE_BYTES
    val announcedSize = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull() ?: 0L
    if (announcedSize > limit) return PreparedAttachment(problem = ComposerProblem.FileTooLarge)
    val path = FileUtils.copyFileForSending(context, uri)
        ?: return PreparedAttachment(problem = ComposerProblem.FileUnreadable)
    val file = File(path)
    if (file.length() > limit) {
        file.delete()
        return PreparedAttachment(problem = ComposerProblem.FileTooLarge)
    }
    return PreparedAttachment(path)
}
