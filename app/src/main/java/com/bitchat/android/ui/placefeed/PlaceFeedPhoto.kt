package com.bitchat.android.ui.placefeed

import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.media.VIEWER_MAX_BYTES
import com.bitchat.android.ui.media.VIEWER_MAX_DECODED_SIDE
import com.bitchat.android.ui.media.VIEWER_MAX_INPUT_SIDE
import com.bitchat.android.ui.media.ViewerPhoto
import android.graphics.Bitmap
import com.bitchat.android.features.file.decodeSampledBytes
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

internal fun decodeSampled(bytes: ByteArray, maxDimension: Int): Bitmap? =
    decodeSampledBytes(
        bytes = bytes,
        maxInputSide = VIEWER_MAX_INPUT_SIDE,
        maxDecodedSide = VIEWER_MAX_DECODED_SIDE,
        maxBytes = VIEWER_MAX_BYTES,
        targetMaxSide = maxDimension,
    )
