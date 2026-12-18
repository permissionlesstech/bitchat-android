package com.bitchat.android.nostr.placefeed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.bitchat.android.features.media.remote.BlossomClient
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.toHexString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Handles EXIF-stripped image upload and SHA-256 verified image download for Place Feed
 * NIP-92 `imeta` attachments via the Tor-aware [BlossomClient].
 */
object PlaceFeedMediaService {
    private const val MAX_IMAGE_DIMENSION = 1600
    private const val MAX_UPLOAD_BYTES = 2 * 1024 * 1024 // 2 MiB
    private const val MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024 // 4 MiB
    private const val JPEG_QUALITY = 84

    private val blossomClient = BlossomClient()

    /** In-memory decoded bytes LRU cache keyed by SHA-256 hex; wiped on panic. */
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024
    private val cacheLock = Any()
    private var cachedBytesTotal = 0
    private val mediaCache = LinkedHashMap<String, ByteArray>(16, 0.75f, true)

    private fun putCached(key: String, bytes: ByteArray) {
        if (bytes.size > MAX_CACHE_BYTES) return
        synchronized(cacheLock) {
            mediaCache.remove(key)?.let { cachedBytesTotal -= it.size }
            mediaCache[key] = bytes
            cachedBytesTotal += bytes.size
            val iterator = mediaCache.entries.iterator()
            while (cachedBytesTotal > MAX_CACHE_BYTES && iterator.hasNext()) {
                val eldest = iterator.next()
                cachedBytesTotal -= eldest.value.size
                iterator.remove()
            }
        }
    }

    /**
     * Reads an image URI, strips all EXIF/location metadata by decoding & re-encoding to JPEG,
     * scales down if needed, uploads over Tor via Blossom, and returns a validated
     * [NostrProtocol.MediaAttachment].
     */
    suspend fun uploadImageUri(
        context: Context,
        uri: Uri
    ): NostrProtocol.MediaAttachment = withContext(Dispatchers.IO) {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > 16 * 1024 * 1024) {
                    throw IOException("Image file exceeds 16 MiB limit")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IOException("Unable to read selected image")

        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: throw IOException("Unsupported or corrupted image")

        val scaled = scaleDownIfNeeded(decoded, MAX_IMAGE_DIMENSION)
        if (scaled !== decoded) decoded.recycle()

        val width = scaled.width
        val height = scaled.height
        val strippedJpeg = try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                throw IOException("Failed to encode image")
            }
            out.toByteArray()
        } finally {
            scaled.recycle()
        }

        if (strippedJpeg.size > MAX_UPLOAD_BYTES) {
            throw IOException("Compressed image exceeds 2 MiB limit")
        }

        val sha256Hex = sha256Hex(strippedJpeg)
        val url = blossomClient.upload(
            blob = strippedJpeg,
            sha256 = sha256Hex,
            onProgress = {}
        )
        putCached(sha256Hex, strippedJpeg)
        NostrProtocol.MediaAttachment(
            url = url,
            mimeType = "image/jpeg",
            sha256Hex = sha256Hex,
            sizeBytes = strippedJpeg.size,
            dimensions = "${width}x$height"
        )
    }

    /**
     * Downloads a [NostrProtocol.MediaAttachment] over Tor via [BlossomClient] and verifies its
     * SHA-256 digest before returning the raw image bytes.
     */
    suspend fun downloadAttachment(attachment: NostrProtocol.MediaAttachment): ByteArray =
        withContext(Dispatchers.IO) {
            val expectedHash = attachment.sha256Hex.lowercase()
            getCachedBytes(expectedHash)?.let { return@withContext it }

            val bytes = blossomClient.download(attachment.url, MAX_DOWNLOAD_BYTES)
            val actualHash = sha256Hex(bytes)
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                throw IOException("Attachment integrity check failed")
            }
            putCached(expectedHash, bytes)
            bytes
        }

    fun getCachedBytes(sha256Hex: String): ByteArray? = synchronized(cacheLock) {
        mediaCache[sha256Hex.lowercase()]
    }

    fun clearCache() {
        synchronized(cacheLock) {
            mediaCache.clear()
            cachedBytesTotal = 0
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDimension && h <= maxDimension) return bitmap
        val scale = maxDimension.toFloat() / maxOf(w, h).toFloat()
        val newW = (w * scale).toInt().coerceAtLeast(1)
        val newH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexString().lowercase()
}
