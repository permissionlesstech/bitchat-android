package com.bitchat.android.model

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * Invites the people of a private chat or group to open a mini app together.
 *
 * Travels as the whole text of an ordinary private or group message:
 * `[bitchat-app:v1:<base64url>]`. It names the app by the hash of its content and holds none of it.
 * Specified in `docs/MINI_APPS_V1.md`.
 *
 * [name] and [icon] are what the sender says. They are shown, and never trusted.
 */
class MiniAppInvite(
    /** 16 random bytes that name this round of the app. */
    val sessionID: ByteArray,
    /** SHA-256 over [format] and the content, see `MiniAppPackage.hash`. */
    val appHash: ByteArray,
    val format: Int,
    /** Size of the content, before any compression. */
    val sizeBytes: Int,
    /** How many can take part, or 0 for any number. Others can watch. */
    val maxPlayers: Int,
    val name: String,
    /** One emoji, or empty. */
    val icon: String
) {
    val sessionHex: String get() = hex(sessionID)
    val appHex: String get() = hex(appHash)

    /** Whether this version of BitChat can open the app at all. */
    val isSupported: Boolean get() = format == FORMAT_HTML

    fun encode(): String {
        val bytes = ByteArrayOutputStream()
        bytes.write(sessionID)
        bytes.write(appHash)
        bytes.write(format)
        bytes.write(ByteBuffer.allocate(4).putInt(sizeBytes).array())
        bytes.write(maxPlayers)
        bytes.writeField(FIELD_NAME, name)
        if (icon.isNotEmpty()) bytes.writeField(FIELD_ICON, icon)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray()) + SUFFIX
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is MiniAppInvite && encode() == other.encode())

    override fun hashCode(): Int = sessionID.contentHashCode()

    override fun toString(): String = "MiniAppInvite($sizeBytes bytes)"

    companion object {
        /** One self-contained HTML file. */
        const val FORMAT_HTML = 0x01

        const val MAX_NAME_BYTES = 64
        const val MAX_ICON_BYTES = 32
        const val MAX_SIZE_BYTES = 512 * 1024
        const val SESSION_ID_BYTES = 16
        const val HASH_BYTES = 32

        private const val PREFIX = "[bitchat-app:v1:"
        private const val SUFFIX = "]"
        private const val FIELD_NAME = 0x01
        private const val FIELD_ICON = 0x02
        private const val FIXED_BYTES = SESSION_ID_BYTES + HASH_BYTES + 1 + 4 + 1

        /** Returns null unless [content] is exactly one well-formed invite. */
        fun parse(content: String): MiniAppInvite? {
            val trimmed = content.trim()
            if (!trimmed.startsWith(PREFIX) || !trimmed.endsWith(SUFFIX)) return null
            val data = try {
                Base64.getUrlDecoder().decode(trimmed.substring(PREFIX.length, trimmed.length - SUFFIX.length))
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (data.size < FIXED_BYTES) return null
            val buffer = ByteBuffer.wrap(data)
            val sessionID = ByteArray(SESSION_ID_BYTES).also(buffer::get)
            val appHash = ByteArray(HASH_BYTES).also(buffer::get)
            val format = buffer.get().toInt() and 0xff
            val sizeBytes = buffer.int
            val maxPlayers = buffer.get().toInt() and 0xff
            var name: String? = null
            var icon = ""
            while (buffer.hasRemaining()) {
                if (buffer.remaining() < 2) return null
                val type = buffer.get().toInt() and 0xff
                val length = buffer.get().toInt() and 0xff
                if (buffer.remaining() < length) return null
                val value = ByteArray(length).also(buffer::get)
                when (type) {
                    FIELD_NAME -> name = text(value, MAX_NAME_BYTES) ?: return null
                    FIELD_ICON -> icon = text(value, MAX_ICON_BYTES) ?: return null
                }
            }
            if (name.isNullOrBlank() || sizeBytes !in 1..MAX_SIZE_BYTES) return null
            return MiniAppInvite(sessionID, appHash, format, sizeBytes, maxPlayers, name, icon)
        }

        /** [text] on one line without invisible characters, cut to [maxBytes] of UTF-8. */
        fun shownText(text: String, maxBytes: Int): String {
            val clean = StringBuilder()
            var size = 0
            for (codePoint in text.trim().codePoints().toArray()) {
                val shown = if (Character.isWhitespace(codePoint)) ' '.code else codePoint
                if (!isShown(shown)) continue
                val character = String(Character.toChars(shown))
                size += character.toByteArray().size
                if (size > maxBytes) break
                clean.append(character)
            }
            return clean.toString().trim()
        }

        /** Rejects what could reorder or hide the text around the name. The joiner makes emoji. */
        private fun isShown(codePoint: Int): Boolean = codePoint == ZERO_WIDTH_JOINER ||
            when (Character.getType(codePoint).toByte()) {
                Character.CONTROL, Character.FORMAT, Character.SURROGATE,
                Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.UNASSIGNED -> false
                else -> true
            }

        private const val ZERO_WIDTH_JOINER = 0x200d

        private fun text(value: ByteArray, maxBytes: Int): String? {
            if (value.size > maxBytes) return null
            return try {
                val decoded = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(value)).toString()
                shownText(decoded, maxBytes)
            } catch (_: java.nio.charset.CharacterCodingException) {
                null
            }
        }

        private fun ByteArrayOutputStream.writeField(type: Int, value: String) {
            val bytes = value.toByteArray()
            write(type)
            write(bytes.size)
            write(bytes)
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}

/** The mini app this message invites to, or null if it is any other message. */
val BitchatMessage.miniAppInvite: MiniAppInvite?
    get() = if (type == BitchatMessageType.Message && isPrivate) MiniAppInvite.parse(content) else null
