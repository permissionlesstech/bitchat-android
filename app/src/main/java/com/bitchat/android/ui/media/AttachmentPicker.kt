package com.bitchat.android.ui.media

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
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
import com.bitchat.android.R
import com.bitchat.android.chat.AttachmentKind
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.video.VideoTranscoder
import com.bitchat.android.ui.composer.ComposerProblem
import com.bitchat.android.util.AppConstants
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AttachmentPicker"

/**
 * Outlives the composer, so leaving the chat while a photo is scaled down or a video is
 * re-encoded does not lose it.
 */
private val PreparationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** The app's copy of what was chosen, or why there is none. Exactly one of them is set. */
internal data class PreparedAttachment(
    val attachment: ComposerAttachment? = null,
    val problem: ComposerProblem? = null
)

/** Opens the gallery or the files. What was chosen comes back through its callbacks. */
@Stable
class AttachmentPicker internal constructor(
    val pickFromGallery: (withVideos: Boolean) -> Unit,
    val pickFile: () -> Unit
) {
    internal var preparations by mutableIntStateOf(0)

    /** Something was chosen and is being copied or scaled down. */
    val isPreparing: Boolean get() = preparations > 0

    /** What is being prepared, once that is known. A video takes long enough to say so. */
    var preparing by mutableStateOf<AttachmentKind?>(null)
        internal set
}

/**
 * The picker for the chat with [peerID], or else the public [channel] or `#mesh`. [onReady] gets
 * the chat the picker was opened in, whatever is on screen by the time the attachment is ready.
 */
@Composable
internal fun rememberAttachmentPicker(
    peerID: String?,
    channel: String?,
    prepareMedia: suspend (Context, Uri) -> PreparedAttachment = ::preparePickedMedia,
    onProblem: (ComposerProblem) -> Unit,
    onReady: (peerID: String?, channel: String?, ComposerAttachment) -> Unit
): AttachmentPicker {
    val context = LocalContext.current
    val appContext = context.applicationContext
    // Saved, because the picker may outlive this activity.
    var forPeerID by rememberSaveable { mutableStateOf<String?>(null) }
    var forChannel by rememberSaveable { mutableStateOf<String?>(null) }
    val latestPeerID by rememberUpdatedState(peerID)
    val latestChannel by rememberUpdatedState(channel)
    val latestOnReady by rememberUpdatedState(onReady)
    val latestOnProblem by rememberUpdatedState(onProblem)
    val pickerRef = remember { arrayOfNulls<AttachmentPicker>(1) }

    fun prepare(uri: Uri, work: suspend () -> PreparedAttachment) {
        val picker = pickerRef[0]
        val ready = latestOnReady
        val toPeerID = forPeerID
        val toChannel = forChannel
        if (picker != null) {
            picker.preparations++
            picker.preparing = null
        }
        PreparationScope.launch {
            if (picker != null && isVideo(appContext, uri)) {
                withContext(Dispatchers.Main) { picker.preparing = AttachmentKind.Video }
            }
            val prepared = work()
            withContext(Dispatchers.Main) {
                if (picker != null) picker.preparations--
                prepared.attachment?.let { ready(toPeerID, toChannel, it) }
                prepared.problem?.let { latestOnProblem(it) }
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) prepare(uri) { prepareMedia(appContext, uri) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The picker's temporary grant covers the copy; a persisted one would outlive a panic wipe.
        if (uri != null) prepare(uri) { preparePickedFile(appContext, uri) }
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
            pickFromGallery = { withVideos ->
                open(
                    gallery,
                    PickVisualMediaRequest(if (withVideos) ImageAndVideo else ImageOnly),
                    ComposerProblem.PhotoUnreadable
                )
            },
            pickFile = { open(files, arrayOf("*/*"), ComposerProblem.FileUnreadable) }
        ).also { pickerRef[0] = it }
    }
}

private fun isVideo(context: Context, uri: Uri): Boolean =
    runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().startsWith("video/")

private suspend fun preparePickedMedia(context: Context, uri: Uri): PreparedAttachment {
    if (isVideo(context, uri)) return preparePickedVideo(context, uri)
    val path = ImageUtils.downscaleAndSaveToAppFiles(context, uri)
    return if (path.isNullOrBlank()) PreparedAttachment(problem = ComposerProblem.PhotoUnreadable)
    else PreparedAttachment(ComposerAttachment(path, AttachmentKind.Photo))
}

/** One transfer over the mesh is small, so a film of any size becomes a clip that fits. */
private suspend fun preparePickedVideo(context: Context, uri: Uri): PreparedAttachment {
    // Not `video_…`, which receivers take for the recording of a live stream.
    val clip = File(videoOutgoingDirectory(context), "clip_${System.currentTimeMillis()}.mp4")
    val result = VideoTranscoder.transcode(context, uri, clip)
        ?: return PreparedAttachment(problem = ComposerProblem.VideoUnreadable)
    if (result.trimmed) {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.video_trimmed, Toast.LENGTH_SHORT).show()
        }
    }
    return PreparedAttachment(ComposerAttachment(result.file.absolutePath, AttachmentKind.Video))
}

internal fun videoOutgoingDirectory(context: Context): File =
    File(context.filesDir, "videos/outgoing").apply { mkdirs() }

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
    return PreparedAttachment(ComposerAttachment(path, AttachmentKind.File))
}
