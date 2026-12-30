package com.bitchat.android.features.media

import android.graphics.BitmapFactory

/** Pixel dimensions of an image file, as stored (before any EXIF rotation). */
data class ImageBounds(val width: Int, val height: Int) {
    val aspectRatio: Float get() = width.toFloat() / height.toFloat()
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
