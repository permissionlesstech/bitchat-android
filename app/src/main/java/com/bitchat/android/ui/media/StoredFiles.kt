package com.bitchat.android.ui.media

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.bitchat.android.R
import com.bitchat.android.features.file.FileUtils
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * What can be done with a photo, video or file of a chat outside of the app: open it, share it with
 * another app, or keep it in the phone's Downloads.
 */

private const val TAG = "StoredFiles"

/** Copies made only to hand them to another app. Emptied before the next, and by a panic wipe. */
private const val SHARED_COPIES = "shared"

/**
 * Opens the file at [path] in another app. Where none can show it, offers the apps that can take
 * it instead, such as a file manager to save it with.
 */
internal fun openStoredFile(context: Context, path: String) {
    val mimeType = FileUtils.getMimeTypeFromExtension(File(path).name)
    try {
        val uri = uriForOtherApps(context, File(path))
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            share(context, uri, mimeType)
        }
    } catch (error: Exception) {
        Log.w(TAG, "Unable to open file: ${error.javaClass.simpleName}")
        Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
    }
}

/** Offers [photo] to the other apps on the phone. */
internal suspend fun sharePhoto(context: Context, photo: ViewerPhoto) {
    try {
        val file = photo.file ?: withContext(Dispatchers.IO) { copyForSharing(context, photo) }
        share(context, uriForOtherApps(context, file), FileUtils.getMimeTypeFromExtension(photo.name))
    } catch (cancelled: CancellationException) {
        throw cancelled // The viewer was closed.
    } catch (error: Exception) {
        Log.w(TAG, "Unable to share photo: ${error.javaClass.simpleName}")
        Toast.makeText(context, R.string.image_unavailable, Toast.LENGTH_SHORT).show()
    }
}

/** Offers the video or file at [path] to the other apps on the phone. */
internal fun shareStoredFile(context: Context, path: String) {
    try {
        share(context, uriForOtherApps(context, File(path)), FileUtils.getMimeTypeFromExtension(path))
    } catch (error: Exception) {
        Log.w(TAG, "Unable to share file: ${error.javaClass.simpleName}")
        Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
    }
}

private fun copyForSharing(context: Context, photo: ViewerPhoto): File {
    val folder = File(context.cacheDir, SHARED_COPIES)
    folder.deleteRecursively()
    folder.mkdirs()
    return File(folder, photo.name).also { copy ->
        photo.open().use { from -> copy.outputStream().use(from::copyTo) }
    }
}

private fun uriForOtherApps(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

private fun share(context: Context, uri: Uri, mimeType: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser hands on the permission only for what the clip data names.
    send.clipData = ClipData.newRawUri("", uri)
    context.startActivity(Intent.createChooser(send, null))
}

/** Before Android 10 there is no Downloads collection that an app can add to by itself. */
internal val canSaveToDownloads: Boolean
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

/** Copies the photo, video or file at [path] into the phone's Downloads and says how it went. */
internal fun saveToDownloads(context: Context, path: String) =
    saveToDownloads(context, File(path).name) { File(path).inputStream() }

internal fun saveToDownloads(context: Context, name: String, open: () -> InputStream) {
    val app = context.applicationContext
    // Outlives the screen it was started from: leaving it must not cut the copy short.
    CoroutineScope(Dispatchers.IO).launch {
        val saved = canSaveToDownloads &&
            runCatching { copyToDownloads(app, name, open) }.isSuccess
        withContext(Dispatchers.Main) {
            Toast.makeText(
                app,
                if (saved) R.string.toast_saved_to_downloads else R.string.toast_not_saved,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun copyToDownloads(context: Context, name: String, open: () -> InputStream) {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, FileUtils.getMimeTypeFromExtension(name))
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
    try {
        resolver.openOutputStream(uri).use { out ->
            open().use { it.copyTo(checkNotNull(out)) }
        }
        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
    } catch (error: Exception) {
        // Otherwise an empty or half a file stays behind in Downloads.
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
