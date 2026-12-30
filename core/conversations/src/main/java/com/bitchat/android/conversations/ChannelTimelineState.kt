package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The timelines of named and location channels. They end with the process.
 *
 * Changes are made while holding [lock]. Functions named `Locked` expect the caller to hold it.
 */
internal class ChannelTimelineState(
    private val lock: Any,
    private val ledger: MessageIdLedger,
    /** Called with the messages a timeline dropped, to delete files nothing shows any more. */
    private val discardUnusedMedia: (Collection<BitchatMessage>) -> Unit
) {
    // Channel messages by channel name
    private val _channelMessages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> = _channelMessages.asStateFlow()

    /**
     * Returns whether [msg] was added. With [requiredMessageID] it only is while that message is
     * still there, so a late notice about it does not turn up in a cleared channel.
     */
    fun addChannelMessage(
        channel: String,
        msg: BitchatMessage,
        requiredMessageID: String?
    ): Boolean = synchronized(lock) {
        val existing = _channelMessages.value[channel].orEmpty()
        if (requiredMessageID != null && existing.none { it.id == requiredMessageID }) return false
        if (msg.id in ledger || existing.any { it.id == msg.id }) return false
        ledger.rememberPublicMessageID(msg.id)
        val map = _channelMessages.value.toMutableMap()
        // Removed first, so that the channel used last is also the last one to be dropped.
        map.remove(channel)
        map[channel] = appendWithinTimelineLimit(existing, msg)
        val dropped = existing.dropLast(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES - 1).toMutableList()
        while (map.size > AppStateStore.MAX_RETAINED_CHANNEL_TIMELINES) {
            map.remove(map.keys.first())?.let(dropped::addAll)
        }
        _channelMessages.value = map
        discardUnusedMedia(dropped)
        true
    }

    /** Puts [msg] at the end in place of a message that failed. Returns false if that is gone. */
    fun replaceFailedChannelMessage(
        channel: String,
        replacedID: String,
        msg: BitchatMessage
    ): Boolean = synchronized(lock) {
        val existing = _channelMessages.value[channel] ?: return false
        if (existing.none { it.id == replacedID && it.deliveryStatus is DeliveryStatus.Failed }) return false
        if (msg.id in ledger || existing.any { it.id == msg.id }) return false
        ledger.remove(replacedID)
        ledger.rememberPublicMessageID(msg.id)
        val map = _channelMessages.value.toMutableMap()
        map.remove(channel)
        map[channel] = existing.filterNot { it.id == replacedID } + msg
        _channelMessages.value = map
        true
    }

    /** Records the ID a published location-channel message is known by on other devices. */
    fun setChannelMessageWireID(channel: String, messageID: String, wireMessageID: String) {
        synchronized(lock) {
            val messages = _channelMessages.value[channel] ?: return
            if (messages.none { it.id == messageID }) return
            _channelMessages.value = _channelMessages.value + (
                channel to messages.map {
                    if (it.id == messageID) it.copy(wireMessageID = wireMessageID) else it
                }
            )
        }
    }

    fun setMessageStatusLocked(messageID: String, status: DeliveryStatus?) {
        val channel = _channelMessages.value.entries
            .firstOrNull { (_, messages) -> messages.any { it.id == messageID } }
        if (channel != null) {
            _channelMessages.value += (channel.key to channel.value.withStatus(messageID, status))
        }
    }

    fun removeChannelMessage(messageID: String) {
        synchronized(lock) {
            val channel = _channelMessages.value.entries
                .firstOrNull { (_, messages) -> messages.any { it.id == messageID } } ?: return
            _channelMessages.value += (channel.key to channel.value.filterNot { it.id == messageID })
            ledger.remove(messageID)
        }
    }

    fun clearChannelMessages(channel: String, remove: Boolean) {
        synchronized(lock) {
            val messages = _channelMessages.value.toMutableMap()
            val dropped = messages[channel].orEmpty()
            if (remove) messages.remove(channel) else if (channel in messages) messages[channel] = emptyList()
            _channelMessages.value = messages
            discardUnusedMedia(dropped)
        }
    }

    fun removeGeohashMessagesFromSender(pubkeyHex: String) {
        synchronized(lock) {
            val messages = _channelMessages.value.mapValues { (channel, list) ->
                if (!channel.startsWith("geo:")) list
                else list.filterNot { it.senderNostrPubkey.equals(pubkeyHex, ignoreCase = true) }
            }
            _channelMessages.value = messages
        }
    }

    fun clearLocked() {
        _channelMessages.value = emptyMap()
    }
}

internal fun List<BitchatMessage>.withStatus(messageID: String, status: DeliveryStatus?) =
    map { if (it.id == messageID) it.copy(deliveryStatus = status) else it }

internal fun appendWithinTimelineLimit(messages: List<BitchatMessage>, message: BitchatMessage) =
    buildList(minOf(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES, messages.size + 1)) {
        val start = (messages.size - AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES + 1).coerceAtLeast(0)
        for (index in start until messages.size) add(messages[index])
        add(message)
    }
