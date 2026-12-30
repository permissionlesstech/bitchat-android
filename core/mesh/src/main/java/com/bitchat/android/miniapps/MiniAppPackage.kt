package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupTlv
import com.bitchat.android.groups.concat
import com.bitchat.android.groups.sha256
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** What a mini app says about itself. */
data class MiniAppManifest(
    val name: String,
    val icon: String,
    val description: String,
    /** How many can take part, or 0 for any number. */
    val maxPlayers: Int,
    /** How many it takes. */
    val minPlayers: Int = 1
)

/** The content of a mini app. For now always one HTML file ([MiniAppInvite.FORMAT_HTML]). */
class MiniAppPackage private constructor(
    val format: Int,
    val content: ByteArray,
    val manifest: MiniAppManifest
) {
    val hash: ByteArray = hash(format, content)
    val hashHex: String = hash.hexEncodedString()

    fun invite(sessionID: ByteArray) = MiniAppInvite(
        sessionID = sessionID,
        appHash = hash,
        format = format,
        sizeBytes = content.size,
        maxPlayers = manifest.maxPlayers,
        name = manifest.name,
        icon = manifest.icon
    )

    companion object {
        private const val MAX_DESCRIPTION_BYTES = 200
        /** Where the head of a file is looked for what the app says about itself. */
        private const val HEAD_CHARACTERS = 16 * 1024
        private val TITLE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val META = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)

        fun hash(format: Int, content: ByteArray): ByteArray = sha256(concat(byteArrayOf(format.toByte()), content))

        /** Reads one HTML file. Returns null if it is too large, not UTF-8 text or no HTML. */
        fun ofHtml(content: ByteArray, fallbackName: String = ""): MiniAppPackage? {
            if (content.isEmpty() || content.size > MiniAppInvite.MAX_SIZE_BYTES) return null
            val text = GroupTlv.strictUtf8(content) ?: return null
            val head = text.take(HEAD_CHARACTERS)
            if (!head.contains("<html", ignoreCase = true) && !head.contains("<!doctype html", ignoreCase = true)) return null
            val metas = META.findAll(head).associate { tag ->
                attribute(tag.value, "name").orEmpty().lowercase() to attribute(tag.value, "content").orEmpty()
            }
            fun shown(value: String?, maxBytes: Int) = MiniAppInvite.shownText(unescape(value.orEmpty()), maxBytes)
            val name = shown(TITLE.find(head)?.groupValues?.get(1), MiniAppInvite.MAX_NAME_BYTES)
                .ifEmpty { shown(fallbackName, MiniAppInvite.MAX_NAME_BYTES) }
                .ifEmpty { return null }
            // "2", or "2-6".
            val players = metas["bitchat-players"].orEmpty().split('-').map { it.trim().toIntOrNull()?.coerceIn(0, 0xff) ?: 0 }
            return MiniAppPackage(
                MiniAppInvite.FORMAT_HTML,
                content,
                MiniAppManifest(
                    name = name,
                    icon = shown(metas["bitchat-icon"], MiniAppInvite.MAX_ICON_BYTES),
                    description = shown(metas["description"], MAX_DESCRIPTION_BYTES),
                    maxPlayers = players.last(),
                    minPlayers = players.first().coerceAtLeast(1)
                )
            )
        }

        private fun attribute(tag: String, name: String): String? =
            Regex("\\s$name\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(tag)
                ?.let { it.groupValues[2] + it.groupValues[3] }

        private fun unescape(text: String): String = text
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&amp;", "&")
    }
}

/**
 * Cuts the content into slices of a fixed size, so that every copy of an app has the same slices and
 * anyone who has it can supply any of them. Each is compressed on its own.
 */
object MiniAppChunks {
    /** One slice still fits a Nostr event after three layers of encryption and base64. */
    const val SLICE_BYTES = 12 * 1024
    private const val RAW = 0x00
    private const val DEFLATED = 0x01

    fun count(sizeBytes: Int): Int = (sizeBytes + SLICE_BYTES - 1) / SLICE_BYTES

    fun sliceSize(sizeBytes: Int, index: Int): Int = minOf(SLICE_BYTES, sizeBytes - index * SLICE_BYTES)

    /** `encoding(1) ‖ bytes`, or null if there is no such slice. */
    fun encode(content: ByteArray, index: Int): ByteArray? {
        if (index !in 0 until count(content.size)) return null
        val start = index * SLICE_BYTES
        val slice = content.copyOfRange(start, start + sliceSize(content.size, index))
        val deflated = deflate(slice)
        return if (deflated.size < slice.size) byteArrayOf(DEFLATED.toByte()) + deflated
        else byteArrayOf(RAW.toByte()) + slice
    }

    /** Never makes more than [expectedSize] bytes, whatever the sender claims. */
    fun decode(data: ByteArray, expectedSize: Int): ByteArray? {
        if (data.isEmpty() || data.size > SLICE_BYTES + 1) return null
        val body = data.copyOfRange(1, data.size)
        return when (data[0].toInt()) {
            RAW -> body.takeIf { it.size == expectedSize }
            DEFLATED -> inflate(body, expectedSize)
            else -> null
        }
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!deflater.finished()) output.write(buffer, 0, deflater.deflate(buffer))
            return output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(data: ByteArray, expectedSize: Int): ByteArray? {
        val inflater = Inflater(true)
        return try {
            // Raw deflate needs one byte beyond the stream with some versions of zlib.
            inflater.setInput(data + 0)
            val output = ByteArray(expectedSize + 1)
            var size = 0
            while (!inflater.finished() && size < output.size) {
                val read = inflater.inflate(output, size, output.size - size)
                if (read == 0) break
                size += read
            }
            output.copyOf(size).takeIf { size == expectedSize && inflater.finished() }
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }
}
