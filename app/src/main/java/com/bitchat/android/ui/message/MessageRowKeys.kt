package com.bitchat.android.ui.message

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

/**
 * Which row of the list each message has.
 *
 * That is its ID, except for media that takes another one while it is on screen, as a live voice
 * note does once its recording is here: it stays the row it was instead of being replaced by a
 * new one.
 */
internal class MessageRowKeys {
    /** The rows of media by who sent it when, which stays the same. */
    private var mediaRows = emptyMap<Pair<String, Long>, String>()
    private var rows = emptyMap<String, String>()

    fun update(messages: List<BitchatMessage>) {
        val media = HashMap<Pair<String, Long>, String>()
        val renamed = HashMap<String, String>()
        var ids: Set<String>? = null
        messages.forEach { message ->
            val sender = message.senderPeerID
            if (message.type == BitchatMessageType.Message || sender == null) return@forEach
            val origin = sender to message.timestamp.time
            if (origin in media) return@forEach
            val row = mediaRows[origin]
            val isRenamed = row != null && row != message.id &&
                row !in (ids ?: messages.mapTo(HashSet()) { it.id }.also { ids = it })
            if (isRenamed) renamed[message.id] = row
            media[origin] = if (isRenamed) row else message.id
        }
        mediaRows = media
        rows = renamed
    }

    fun keyOf(message: BitchatMessage): String = rows[message.id] ?: message.id

    fun messageIDOf(key: String): String = rows.entries.firstOrNull { it.value == key }?.key ?: key
}
