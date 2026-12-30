package com.bitchat.watch.ui.chat

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

/**
 * The list keys of a conversation's rows: a message's ID, except where that changes under a row.
 *
 * A private voice note is stored under a local ID first and takes the one both sides share when it
 * is sent, or when a live one is complete. Its sender and time stay the same. Keyed by the ID alone,
 * the bubble on screen would leave and arrive a second time.
 */
internal class ChatRowKeys {
    private data class Voice(val sender: String?, val time: Long)
    private class Row(val key: String, val voice: Voice?)

    private var rows = emptyMap<String, Row>()

    /** One key for each of [messages], in their order and never twice the same. */
    fun of(messages: List<BitchatMessage>): List<String> {
        val before = rows
        val replaced: MutableMap<Voice, String> by lazy(LazyThreadSafetyMode.NONE) {
            val current = messages.mapTo(HashSet()) { it.id }
            val gone = HashMap<Voice, String>()
            before.forEach { (id, row) -> if (row.voice != null && id !in current) gone[row.voice] = row.key }
            gone
        }
        val next = HashMap<String, Row>(messages.size)
        val taken = HashSet<String>(messages.size)
        val keys = messages.map { message ->
            val known = before[message.id]
            val voice = message.takeIf { it.type == BitchatMessageType.Audio }
                ?.let { Voice(it.senderPeerID, it.timestamp.time) }
            var key = known?.key ?: voice?.let { replaced.remove(it) } ?: message.id
            while (!taken.add(key)) key += "+"
            next[message.id] = Row(key, voice)
            key
        }
        rows = next
        return keys
    }
}
