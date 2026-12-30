package com.bitchat.android.model

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Base64

/**
 * Points to one encrypted media file on a public server and carries everything needed to open it.
 *
 * Travels as the whole text of an encrypted private message: `[bitchat-media:v1:<base64url JSON>]`.
 * The format is shared with iOS (`EncryptedRemoteMediaDescriptor`) and specified in
 * `docs/REMOTE_MEDIA_V1.md`. [key] decrypts the file, so an encoded reference is as sensitive as
 * the media itself: never log it, copy it to the clipboard or show it.
 *
 * Parsing checks structure only. Whether [url] is safe to contact is decided where it is fetched.
 */
data class RemoteMediaReference(
    val url: String,
    /** Base64url encoded 32-byte AES-256-GCM key. */
    val key: String,
    /** Lowercase hex SHA-256 of the uploaded bytes. */
    val cipherSha256: String,
    /** Lowercase hex SHA-256 of the decrypted file. */
    val plainSha256: String,
    val mimeType: String,
    val fileName: String,
    val sizeBytes: Int
) {
    /** Name that is safe to store under: no directories and only extensions the app can play or show. */
    val localFileName: String
        get() {
            val baseName = fileName.substringAfterLast('/').substringAfterLast('\\')
            val stem = baseName.substringBeforeLast('.').take(MAX_FILE_STEM_LENGTH).ifBlank { "media" }
            val extension = baseName.substringAfterLast('.', "").lowercaseAscii()
            val safeExtension = when {
                extension in SAFE_EXTENSIONS -> extension
                mimeType.startsWith("image/", ignoreCase = true) -> "jpg"
                mimeType.startsWith("audio/", ignoreCase = true) -> "m4a"
                else -> "bin"
            }
            return "$stem.$safeExtension"
        }

    fun encode(): String {
        // Alphabetical like the sorted keys iOS writes, so both platforms share golden vectors.
        val json = JsonObject().apply {
            addProperty("h", cipherSha256)
            addProperty("k", key)
            addProperty("m", mimeType)
            addProperty("n", fileName)
            addProperty("p", plainSha256)
            addProperty("s", sizeBytes)
            addProperty("u", url)
            addProperty("v", VERSION)
        }
        val payload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(GSON.toJson(json).toByteArray(Charsets.UTF_8))
        return "$PREFIX$payload$SUFFIX"
    }

    /** Kind of message that shows this file. */
    val messageType: BitchatMessageType
        get() = when {
            mimeType.startsWith("image/", ignoreCase = true) -> BitchatMessageType.Image
            mimeType.startsWith("audio/", ignoreCase = true) -> BitchatMessageType.Audio
            else -> BitchatMessageType.File
        }

    override fun toString(): String = "RemoteMediaReference($mimeType, $sizeBytes bytes)"

    companion object {
        const val MAX_PLAINTEXT_BYTES = 2 * 1024 * 1024
        const val KEY_BYTES = 32

        private const val VERSION = 1
        private const val PREFIX = "[bitchat-media:v1:"
        private const val SUFFIX = "]"
        private const val MAX_URL_LENGTH = 1024
        private const val MAX_FILE_STEM_LENGTH = 64
        private val SAFE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "m4a", "aac", "mp3", "ogg")
        private val SHA256_HEX = Regex("[0-9a-f]{64}")
        private val GSON: Gson = GsonBuilder().disableHtmlEscaping().create()

        /**
         * Type for a received private message. A reference is a media message, so its text,
         * which includes the key, is never displayed.
         */
        fun messageTypeOf(content: String): BitchatMessageType =
            parse(content)?.messageType ?: BitchatMessageType.Message

        /** Returns null unless [content] is exactly one well-formed reference. */
        fun parse(content: String): RemoteMediaReference? {
            val trimmed = content.trim()
            if (!trimmed.startsWith(PREFIX) || !trimmed.endsWith(SUFFIX)) return null
            // Read by name instead of through reflection, which release builds could break.
            val reference = try {
                val payload = trimmed.substring(PREFIX.length, trimmed.length - SUFFIX.length)
                val json = JsonParser
                    .parseString(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8))
                    .asJsonObject
                if (json.int("v") != VERSION) return null
                RemoteMediaReference(
                    url = json.string("u"),
                    key = json.string("k"),
                    cipherSha256 = json.string("h").lowercaseAscii(),
                    plainSha256 = json.string("p").lowercaseAscii(),
                    mimeType = json.string("m"),
                    fileName = json.string("n"),
                    sizeBytes = json.int("s")
                )
            } catch (_: RuntimeException) {
                return null
            }
            return reference.takeIf {
                it.url.length <= MAX_URL_LENGTH &&
                    it.decodedKey() != null &&
                    SHA256_HEX.matches(it.cipherSha256) &&
                    SHA256_HEX.matches(it.plainSha256) &&
                    it.sizeBytes in 1..MAX_PLAINTEXT_BYTES
            }
        }

        private fun JsonObject.string(name: String): String =
            getAsJsonPrimitive(name).also { require(it.isString) }.asString

        private fun JsonObject.int(name: String): Int =
            getAsJsonPrimitive(name).also { require(it.isNumber) }.asString.toInt()
    }

    fun decodedKey(): ByteArray? = try {
        Base64.getUrlDecoder().decode(key).takeIf { it.size == KEY_BYTES }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Set while this message's file is still on a server. Once loaded, `content` is the local path. */
val BitchatMessage.remoteMedia: RemoteMediaReference?
    get() = if (type == BitchatMessageType.Message) null else RemoteMediaReference.parse(content)

/** File name to show for a media message, wherever the file currently is. */
val BitchatMessage.mediaFileName: String
    get() = remoteMedia?.localFileName
        ?: content.trim().substringAfterLast('/').substringAfterLast('\\')
