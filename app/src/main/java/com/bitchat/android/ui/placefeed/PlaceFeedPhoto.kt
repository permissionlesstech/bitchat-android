package com.bitchat.android.ui.placefeed

import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.media.ViewerPhoto
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost

/** A photo that was loaded. It keeps its bytes: the cache may have let go of them by the time it is opened. */
internal class PlaceFeedPhoto(val attachment: NostrProtocol.MediaAttachment, private val bytes: ByteArray) {
    fun forViewer(caption: PhotoCaption): ViewerPhoto {
        val type = when (attachment.mimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        return ViewerPhoto(
            name = "bitchat_${attachment.sha256Hex.take(12)}.$type",
            caption = caption,
            decode = { decodeSampled(bytes, maxDimension = 2560) },
            open = { bytes.inputStream() }
        )
    }
}

/** Every photo of [post] that was loaded, [opened] among them, for the full-screen viewer. */
internal fun loadedPhotosOf(post: PlaceFeedPost, opened: PlaceFeedPhoto): List<PlaceFeedPhoto> =
    post.attachments.mapNotNull { attachment ->
        if (attachment.id == opened.attachment.id) return@mapNotNull opened
        PlaceFeedMediaService.getCachedBytes(attachment.sha256Hex)?.let { PlaceFeedPhoto(attachment, it) }
    }

internal fun decodeSampled(bytes: ByteArray, maxDimension: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
