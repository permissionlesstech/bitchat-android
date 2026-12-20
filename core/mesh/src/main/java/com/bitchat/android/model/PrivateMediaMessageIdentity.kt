package com.bitchat.android.model

import com.bitchat.android.util.toHexString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * The ID both ends give a private photo or voice note, so reactions and receipts can name it.
 *
 * Must match iOS `PrivateMediaMessageIdentity` byte for byte. Only Noise-encrypted private media
 * gets one, and only when its file name carries enough randomness that two sends never collide:
 * `img_…_<UUID>.jpg`, `voice_…_<UUID>.m4a`, or a live voice note's `voice_<16 hex>.m4a`.
 */
object PrivateMediaMessageIdentity {
    private val DOMAIN = "bitchat-private-media-message-v1".toByteArray(Charsets.UTF_8)
    private const val ID_PREFIX = "media-"
    private const val DIGEST_HEX_LENGTH = 32
    private val STABLE_ID = Regex("media-[0-9a-f]{32}")
    private val UUID_TEXT = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val BURST_ID = Regex("[0-9a-fA-F]{16}")

    fun isStableID(candidate: String): Boolean = STABLE_ID.matches(candidate)

    /** Peer IDs are the 16-hex mesh IDs of the sender and the recipient. */
    fun stableID(senderPeerID: String, recipientPeerID: String, fileName: String?): String? {
        if (fileName.isNullOrEmpty() || fileName.contains('/')) return null
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val extension = if (dot > 0) fileName.substring(dot + 1).lowercase(Locale.ROOT) else ""
        when {
            stem.startsWith("img_") -> if (extension != "jpg" && extension != "jpeg") return null
            stem.startsWith("voice_") -> if (extension != "m4a") return null
            else -> return null
        }
        // Swift's `split(separator:)` drops empty pieces, so a trailing `_` does not hide the UUID.
        val lastToken = stem.split('_').lastOrNull { it.isNotEmpty() }.orEmpty()
        val hasUUID = UUID_TEXT.matches(lastToken)
        val hasBurstID = stem.startsWith("voice_") && BURST_ID.matches(stem.removePrefix("voice_"))
        if (!hasUUID && !hasBurstID) return null

        val input = ByteArrayOutputStream().apply { write(DOMAIN) }
        for (field in listOf(senderPeerID.lowercase(Locale.ROOT), recipientPeerID.lowercase(Locale.ROOT), fileName)) {
            val bytes = field.toByteArray(Charsets.UTF_8)
            input.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
            input.write(bytes)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return ID_PREFIX + digest.toHexString().take(DIGEST_HEX_LENGTH)
    }
}

/**
 * Names for photos and voice notes as they are sent, matching iOS `OutgoingMediaFilename`.
 *
 * The time is in UTC so a name never reveals the sender's time zone, and the UUID makes the
 * name, and so the private media ID, unique.
 */
object OutgoingMediaFileName {
    fun image(nowMs: Long = System.currentTimeMillis(), uuid: UUID = UUID.randomUUID()): String =
        "img_${utcStamp(nowMs)}_${uuid.toString().uppercase(Locale.ROOT)}.jpg"

    fun voiceNote(nowMs: Long = System.currentTimeMillis(), uuid: UUID = UUID.randomUUID()): String =
        "voice_${utcStamp(nowMs)}_${uuid.toString().uppercase(Locale.ROOT)}.m4a"

    private fun utcStamp(nowMs: Long): String {
        val calendar = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"), Locale.ROOT)
            .apply { timeInMillis = nowMs }
        return String.format(
            Locale.ROOT,
            "%04d%02d%02d_%02d%02d%02d",
            calendar.get(java.util.Calendar.YEAR),
            calendar.get(java.util.Calendar.MONTH) + 1,
            calendar.get(java.util.Calendar.DAY_OF_MONTH),
            calendar.get(java.util.Calendar.HOUR_OF_DAY),
            calendar.get(java.util.Calendar.MINUTE),
            calendar.get(java.util.Calendar.SECOND)
        )
    }
}
