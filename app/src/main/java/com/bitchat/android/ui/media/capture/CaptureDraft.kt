package com.bitchat.android.ui.media.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

private const val TAG = "MediaCaptureSheet"
private const val PHOTO_DRAFT_MAX_DIM = 1600

/** What was just taken and is being looked at. It is the user's only once they keep it. */
internal sealed interface CaptureDraft {
    val path: String
}

internal class PhotoDraft(override val path: String, val bitmap: ImageBitmap) : CaptureDraft

internal class ClipDraft(override val path: String, durationMs: Long) : CaptureDraft {
    val trim = ClipTrim(durationMs)
    val frames = mutableStateListOf<ImageBitmap>()
}

/** Takes a photo and gives it, or null if that failed, to [onTaken] on the main thread. */
internal fun ImageCapture.takePhotoDraft(
    context: Context,
    mirror: Boolean,
    directory: File,
    onTaken: (PhotoDraft?) -> Unit
) {
    val main = ContextCompat.getMainExecutor(context)
    takePicture(Dispatchers.IO.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val taken = try {
                buildPhotoDraft(image, mirror, directory)
            } catch (e: Exception) {
                Log.w(TAG, "Photo processing failed: ${e.message}")
                null
            } finally {
                image.close()
            }
            main.execute { onTaken(taken) }
        }

        override fun onError(exception: ImageCaptureException) {
            Log.w(TAG, "Photo capture failed: ${exception.message}")
            main.execute { onTaken(null) }
        }
    })
}

/** Uprights (and mirrors, for the selfie lens) a captured still and keeps a review-sized copy. */
private fun buildPhotoDraft(image: ImageProxy, mirror: Boolean, directory: File): PhotoDraft? {
    val source = image.toBitmap()
    val longest = max(source.width, source.height).toFloat()
    val scale = min(1f, PHOTO_DRAFT_MAX_DIM / longest)
    val matrix = Matrix().apply {
        postRotate(image.imageInfo.rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
        postScale(scale, scale)
    }
    val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    if (upright !== source) source.recycle()
    val file = File(directory, "camera_${System.currentTimeMillis()}.jpg")
    FileOutputStream(file).use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    return PhotoDraft(file.absolutePath, upright.asImageBitmap())
}
