package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.io.File
import java.security.MessageDigest

/** By what a public message is recognised when it arrives again, possibly under another ID. */
internal object PublicMessageKeys {
    /** Tells a digest from an ID, which may be a hash as well. */
    private const val DIGEST_PREFIX = "#"

    fun isDigest(key: String): Boolean = key.startsWith(DIGEST_PREFIX)

    private val RECORDING = Regex("^(?:voice|video)_(?:live_)?([0-9a-fA-F]{16})(?:[_.]| \\(\\d+\\)).*")

    fun of(message: BitchatMessage): Set<String> =
        setOfNotNull(message.id, content(message), recording(message))

    /**
     * Radio copies of one message may carry different IDs. Bridged ones are told apart by the ID of
     * their event alone. A digest, so that what was deleted is not kept in another place.
     */
    fun content(message: BitchatMessage): String? {
        if (message.isBridged) return null
        return digest(
            message.senderPeerID ?: message.sender,
            message.timestamp.time.toString(),
            message.type.name,
            message.channel ?: "",
            message.content
        )
    }

    /** What the live stream of a person and the finished recording they send after it have in common. */
    fun recording(message: BitchatMessage): String? {
        if (message.type != BitchatMessageType.Audio && message.type != BitchatMessageType.Video) return null
        val sender = message.senderPeerID ?: return null
        val streamID = RECORDING.matchEntire(File(message.content).name)?.groupValues?.get(1) ?: return null
        return recording(sender, message.type, streamID)
    }

    fun recording(senderPeerID: String, type: BitchatMessageType, streamID: String): String =
        digest("recording", senderPeerID.lowercase(), type.name, streamID.lowercase())

    /** Whether the file was put together here from live packets, and so may have gaps. */
    fun isReconstructed(message: BitchatMessage): Boolean {
        val sender = message.senderPeerID ?: return false
        return recording(message) != null &&
            File(message.content).name.contains("_${sender}_mesh", ignoreCase = true)
    }

    private fun digest(vararg parts: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(parts.joinToString("\u001F").toByteArray(Charsets.UTF_8))
            .joinToString("", prefix = DIGEST_PREFIX) { "%02x".format(it) }
}
