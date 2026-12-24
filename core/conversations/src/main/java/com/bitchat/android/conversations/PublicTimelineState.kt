package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The public mesh timeline and the timelines of channels. Guarded by [lock]. */
internal class PublicTimelineState(
    private val lock: Any,
    private val ledger: MessageIdLedger
) {
    // Public mesh timeline messages (non-channel)
    private val _publicMessages = MutableStateFlow<List<BitchatMessage>>(emptyList())
    val publicMessages: StateFlow<List<BitchatMessage>> = _publicMessages.asStateFlow()

    // Channel messages by channel name
    private val _channelMessages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> = _channelMessages.asStateFlow()

    fun addPublicMessage(msg: BitchatMessage) {
        synchronized(lock) {
            if (!msg.isBridged) {
                val radioStableId = msg.senderPeerID?.let { sender ->
                    if (sender.length == 16) {
                        com.bitchat.android.model.MeshMessageIdentity.stableID(
                            sender,
                            msg.timestamp.time,
                            msg.content
                        )
                    } else {
                        null
                    }
                }
                if (radioStableId != null) {
                    removeBridgedAliasesLocked(radioStableId)
                }
            }
            if (ledger.hasPublicMessage(msg.id)) return
            val publicKey = if (msg.isBridged) null else publicMessageKey(msg)
            if (publicKey != null && ledger.hasPublicMessageKey(publicKey)) return
            ledger.rememberPublicMessageID(msg.id)
            if (publicKey != null) {
                ledger.rememberPublicMessageKey(publicKey)
            }
            appendToPublicTimeline(msg)
        }
    }

    /**
     * Hydrates the `#mesh` public timeline from the local 6-hour archive in chronological order,
     * deduplicating against any messages already present and reconciling bridged aliases without
     * triggering live notifications, haptics, or mention alerts.
     */
    fun restorePublicMessages(restored: List<BitchatMessage>) {
        if (restored.isEmpty()) return
        synchronized(lock) {
            val newlyAdded = ArrayList<BitchatMessage>(restored.size)
            val ordered = restored.sortedWith(
                compareBy<BitchatMessage> { it.timestamp.time }.thenBy { it.id }
            )
            for (msg in ordered) {
                if (msg.isPrivate || msg.channel != null) continue
                if (!msg.isBridged) {
                    val radioStableId = msg.senderPeerID?.let { sender ->
                        if (sender.length == 16) {
                            com.bitchat.android.model.MeshMessageIdentity.stableID(
                                sender,
                                msg.timestamp.time,
                                msg.content
                            )
                        } else {
                            null
                        }
                    }
                    if (radioStableId != null) {
                        removeBridgedAliasesLocked(radioStableId)
                    }
                }
                if (ledger.hasPublicMessage(msg.id)) {
                    continue
                }
                val publicKey = if (msg.isBridged) null else publicMessageKey(msg)
                if (publicKey != null && ledger.hasPublicMessageKey(publicKey)) {
                    continue
                }
                ledger.rememberPublicMessageID(msg.id)
                if (publicKey != null) {
                    ledger.rememberPublicMessageKey(publicKey)
                }
                newlyAdded.add(msg)
            }
            if (newlyAdded.isEmpty()) return

            val combined = (newlyAdded + _publicMessages.value)
                .sortedBy { it.timestamp.time }
                .takeLast(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES)
            ledger.releaseAllPublicMessages()
            combined.forEach { ledger.retainPublicMessage(it.id) }
            _publicMessages.value = combined
        }
    }

    fun hasPublicMessageById(messageID: String): Boolean = synchronized(lock) {
        _publicMessages.value.any { it.id == messageID }
    }

    fun hasPublicRadioMessage(stableMessageID: String): Boolean = synchronized(lock) {
        _publicMessages.value.any { existing ->
            val senderPeerID = existing.senderPeerID
            !existing.isBridged &&
                senderPeerID?.length == 16 &&
                com.bitchat.android.model.MeshMessageIdentity.stableID(
                    senderPeerID,
                    existing.timestamp.time,
                    existing.content
                ) == stableMessageID
        }
    }

    private fun removeBridgedAliasesLocked(radioStableId: String) {
        val current = _publicMessages.value
        val toRemove = current.filter { it.isBridged && it.bridgeRadioMessageIdHint == radioStableId }
        if (toRemove.isEmpty()) return
        val removedIds = toRemove.mapTo(HashSet()) { it.id }
        _publicMessages.value = current.filterNot { it.id in removedIds }
        toRemove.forEach { alias ->
            ledger.remove(alias.id)
            ledger.releasePublicMessage(alias.id)
        }
    }

    /** Replace a live media row by ID, or append it if the row was not admitted yet. */
    fun upsertPublicMessage(msg: BitchatMessage) {
        synchronized(lock) {
            val index = _publicMessages.value.indexOfFirst { it.id == msg.id }
            if (index >= 0) {
                _publicMessages.value = _publicMessages.value.toMutableList().also { it[index] = msg }
            } else {
                ledger.rememberPublicMessageID(msg.id)
                if (!msg.isBridged) {
                    ledger.rememberPublicMessageKey(publicMessageKey(msg))
                }
                appendToPublicTimeline(msg)
            }
        }
    }

    /** Records how far a public or channel message of ours got, such as a photo on its way out. */
    fun setTimelineMessageStatus(messageID: String, status: DeliveryStatus?) {
        fun List<BitchatMessage>.withStatus() =
            map { if (it.id == messageID) it.copy(deliveryStatus = status) else it }
        synchronized(lock) {
            if (_publicMessages.value.any { it.id == messageID }) {
                _publicMessages.value = _publicMessages.value.withStatus()
            }
            val channel = _channelMessages.value.entries
                .firstOrNull { (_, messages) -> messages.any { it.id == messageID } }
            if (channel != null) {
                _channelMessages.value += (channel.key to channel.value.withStatus())
            }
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

    fun removePublicMessage(messageID: String) {
        synchronized(lock) {
            val existing = _publicMessages.value.firstOrNull { it.id == messageID } ?: return
            _publicMessages.value = _publicMessages.value.filterNot { it.id == messageID }
            ledger.remove(messageID)
            ledger.releasePublicMessage(messageID)
            if (!existing.isBridged) {
                ledger.forgetPublicMessageKey(publicMessageKey(existing))
            }
        }
    }

    fun addChannelMessage(channel: String, msg: BitchatMessage) {
        synchronized(lock) {
            if (msg.id in ledger ||
                _channelMessages.value[channel].orEmpty().any { it.id == msg.id }
            ) return
            ledger.rememberPublicMessageID(msg.id)
            val map = _channelMessages.value.toMutableMap()
            val list = appendPublicMessage(map.remove(channel).orEmpty(), msg)
            map[channel] = list
            while (map.size > AppStateStore.MAX_RETAINED_CHANNEL_TIMELINES) map.remove(map.keys.first())
            _channelMessages.value = map
        }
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

    /** Clear the mesh timeline only. Joined channels stay, and replay dedup records stay. */
    fun clearPublicMessages() {
        synchronized(lock) {
            _publicMessages.value = emptyList()
        }
    }

    /** Clear visible ephemeral history while retaining the bounded recent replay window. */
    fun clearPublicTimelines() {
        synchronized(lock) {
            _publicMessages.value = emptyList()
            _channelMessages.value = emptyMap()
            ledger.releaseAllPublicMessages()
        }
    }

    fun clearChannelMessages(channel: String, remove: Boolean) {
        synchronized(lock) {
            val messages = _channelMessages.value.toMutableMap()
            if (remove) messages.remove(channel) else if (channel in messages) messages[channel] = emptyList()
            _channelMessages.value = messages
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

    fun removeBridgedMessagesFromSender(pubkeyHex: String) {
        synchronized(lock) {
            val current = _publicMessages.value
            val toRemove = current.filter {
                it.isBridged && it.senderNostrPubkey.equals(pubkeyHex, ignoreCase = true)
            }
            if (toRemove.isEmpty()) return
            val removedIds = toRemove.mapTo(HashSet()) { it.id }
            _publicMessages.value = current.filterNot { it.id in removedIds }
            toRemove.forEach { msg ->
                ledger.remove(msg.id)
                ledger.releasePublicMessage(msg.id)
            }
        }
    }

    fun clearMeshTimelineLocked() {
        _publicMessages.value = emptyList()
    }

    fun clearChannelTimelinesLocked() {
        _channelMessages.value = emptyMap()
    }

    private fun appendPublicMessage(messages: List<BitchatMessage>, message: BitchatMessage) =
        buildList(minOf(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES, messages.size + 1)) {
            val start = (messages.size - AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES + 1).coerceAtLeast(0)
            for (index in start until messages.size) add(messages[index])
            add(message)
        }

    private fun appendToPublicTimeline(message: BitchatMessage) {
        val messages = _publicMessages.value
        if (messages.size >= AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES) {
            ledger.releasePublicMessage(messages.first().id)
        }
        ledger.retainPublicMessage(message.id)
        _publicMessages.value = appendPublicMessage(messages, message)
    }

    private fun publicMessageKey(msg: BitchatMessage): String {
        val sender = msg.senderPeerID ?: msg.sender
        return listOf(
            sender,
            msg.timestamp.time.toString(),
            msg.type.name,
            msg.channel ?: "",
            msg.content
        ).joinToString("\u001F")
    }
}
