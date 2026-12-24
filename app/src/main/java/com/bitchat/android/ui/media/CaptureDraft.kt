package com.bitchat.android.ui.media

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

private const val PHOTO_DRAFT_MAX_DIM = 1600

/** What was just taken and is being looked at. It is the user's only once they keep it. */
internal sealed interface CaptureDraft {
    val path: String
}

internal class PhotoDraft(override val path: String, val bitmap: ImageBitmap) : CaptureDraft

internal class ClipDraft(override val path: String) : CaptureDraft

/** Uprights (and mirrors, for the selfie lens) a captured still and keeps a review-sized copy. */
internal fun buildPhotoDraft(image: ImageProxy, mirror: Boolean, directory: File): PhotoDraft? {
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
