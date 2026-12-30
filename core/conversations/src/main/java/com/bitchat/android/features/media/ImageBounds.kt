package com.bitchat.android.features.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build

/** Pixel dimensions of an image file, as stored (before any EXIF rotation). */
data class ImageBounds(val width: Int, val height: Int) {
    val aspectRatio: Float get() = width.toFloat() / height.toFloat()
}

private fun ceilDiv(value: Int, divisor: Int): Long =
    (value.toLong() + divisor.toLong() - 1L) / divisor.toLong()

/** Worst-case bytes per decoded pixel for [config]; unknown or null configs fail closed to 8. */
fun imageBytesPerPixel(config: Bitmap.Config?): Int = when {
    config == Bitmap.Config.ALPHA_8 -> 1
    config == Bitmap.Config.RGB_565 -> 2
    config == Bitmap.Config.ARGB_8888 -> 4
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        config == Bitmap.Config.RGBA_1010102 -> 4
    config == Bitmap.Config.RGBA_F16 -> 8
    else -> 8
}

/**
 * Power-of-two `inSampleSize` within [maxInputSide], [maxDecodedSide], and [maxBytes] (hard caps
 * win over [targetMaxSide]), or null when dimensions are invalid, oversized, or cannot fit.
 */
fun safeImageSampleSize(
    width: Int,
    height: Int,
    bytesPerPixel: Int,
    maxInputSide: Int,
    maxDecodedSide: Int,
    maxBytes: Long,
    targetMaxSide: Int = maxDecodedSide,
): Int? {
    require(
        bytesPerPixel > 0 && maxInputSide > 0 && maxDecodedSide > 0 &&
            maxBytes > 0L && targetMaxSide > 0,
    ) { "Image decode limits must be positive" }
    if (width !in 1..maxInputSide || height !in 1..maxInputSide) return null
    val maxPixels = maxBytes / bytesPerPixel.toLong()
    if (maxPixels <= 0L) return null

    var sample = 1
    val longest = maxOf(width, height).toLong()
    while (longest / (sample.toLong() * 2L) >= targetMaxSide.toLong()) {
        sample *= 2
    }
    while (true) {
        val decodedW = ceilDiv(width, sample)
        val decodedH = ceilDiv(height, sample)
        if (maxOf(decodedW, decodedH) <= maxDecodedSide.toLong() &&
            decodedW <= maxPixels / decodedH
        ) {
            return sample
        }
        if (sample > Int.MAX_VALUE / 2) return null
        sample *= 2
    }
}

private fun decodeSampled(
    maxInputSide: Int,
    maxDecodedSide: Int,
    maxBytes: Long,
    targetMaxSide: Int,
    decode: (BitmapFactory.Options) -> Bitmap?,
): Bitmap? {
    val bounds = runCatching {
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { decode(it) }
    }.getOrNull() ?: return null
    val sample = safeImageSampleSize(
        width = bounds.outWidth,
        height = bounds.outHeight,
        bytesPerPixel = imageBytesPerPixel(bounds.outConfig),
        maxInputSide = maxInputSide,
        maxDecodedSide = maxDecodedSide,
        maxBytes = maxBytes,
        targetMaxSide = targetMaxSide,
    ) ?: return null
    return runCatching { decode(BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull()
}

/** Decodes [path] bounded by [maxInputSide], [maxDecodedSide], and [maxBytes], or null. */
fun decodeSampledFile(
    path: String,
    maxInputSide: Int,
    maxDecodedSide: Int,
    maxBytes: Long,
    targetMaxSide: Int = maxDecodedSide,
): Bitmap? = if (path.isBlank()) null else {
    decodeSampled(maxInputSide, maxDecodedSide, maxBytes, targetMaxSide) { opts ->
        BitmapFactory.decodeFile(path, opts)
    }
}

/** Byte-array counterpart to [decodeSampledFile]. */
fun decodeSampledBytes(
    bytes: ByteArray,
    maxInputSide: Int,
    maxDecodedSide: Int,
    maxBytes: Long,
    targetMaxSide: Int = maxDecodedSide,
): Bitmap? = if (bytes.isEmpty()) null else {
    decodeSampled(maxInputSide, maxDecodedSide, maxBytes, targetMaxSide) { opts ->
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

/**
 * The dimensions of image files by path, so that a chat card can be laid out at its final shape
 * before the photo is decoded. Whoever writes an image file puts them here before showing it.
 */
object ImageBoundsCache {
    private const val MAX_ENTRIES = 512

    private val cache = object : LinkedHashMap<String, ImageBounds>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ImageBounds>) = size > MAX_ENTRIES
    }

    /** Never touches the disk, so it is safe to call while composing. */
    fun get(path: String): ImageBounds? = synchronized(cache) { cache[path] }

    fun put(path: String, width: Int, height: Int): ImageBounds? {
        if (path.isBlank() || width <= 0 || height <= 0) return null
        return ImageBounds(width, height).also { synchronized(cache) { cache[path] = it } }
    }

    /** Takes the dimensions from the header of [content], which is about to be shown from [path]. */
    fun putFrom(path: String, content: ByteArray): ImageBounds? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(content, 0, content.size, options) }
        return put(path, options.outWidth, options.outHeight)
    }

    /** Reads the header of the file if needed. Does disk I/O: call off the main thread. */
    fun read(path: String): ImageBounds? {
        if (path.isBlank()) return null
        get(path)?.let { return it }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, options) }
        return put(path, options.outWidth, options.outHeight)
    }

    fun clear() = synchronized(cache) { cache.clear() }
}
