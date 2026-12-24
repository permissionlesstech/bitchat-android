package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.canBecome

/**
 * Changes private messages that are already there: delivery status, content, read state and
 * removal. Guarded by [lock].
 */
internal class PrivateMessageUpdates(
    private val lock: Any,
    private val state: PrivateConversationState,
    private val identities: PrivateConversationIdentities
) {
    fun updatePrivateMessageStatus(messageID: String, status: DeliveryStatus) {
        synchronized(lock) {
            if (state.writesSuspended) return
            val map = state.messages.value.toMutableMap()
            var changed = false
            map.keys.toList().forEach { peer ->
                val list = map[peer]?.toMutableList() ?: mutableListOf()
                val idx = list.indexOfFirst { it.id == messageID }
                if (idx >= 0) {
                    if (list[idx].deliveryStatus.canBecome(status)) {
                        list[idx] = list[idx].copy(deliveryStatus = status)
                        map[peer] = list
                        changed = true
                    }
                }
            }
            if (changed) {
                state.messages.value = map
            }
            // Full histories are unloaded after a chat closes, so the message may only exist in
            // SQLite. Always offer the update to the repository; it safely ignores unknown IDs
            // and enforces the same monotonic status rules as the in-memory path.
            state.repository?.updateDeliveryStatus(messageID, status)
        }
    }

    /**
     * Marks a failed private message as being sent again. Returns false if it is not failed any
     * more, because it arrived after all or another retry took it.
     */
    fun claimFailedPrivateMessage(messageID: String): Boolean = synchronized(lock) {
        if (!isFailedPrivateMessage(messageID)) return false
        updatePrivateMessageStatus(messageID, DeliveryStatus.Sending)
        !isFailedPrivateMessage(messageID)
    }

    fun isFailedPrivateMessage(messageID: String): Boolean = state.messages.value.values
        .firstNotNullOfOrNull { messages -> messages.firstOrNull { it.id == messageID } }
        ?.deliveryStatus is DeliveryStatus.Failed

    /**
     * Points a received media message at its downloaded file. Returns false if the change could not
     * be stored or the message no longer exists; the caller then still owns the file. Once stored,
     * the file belongs to the message even if this process's view of it was cleared meanwhile.
     */
    suspend fun replacePrivateMessageContent(messageID: String, content: String): Boolean {
        val (repository, generation) = synchronized(lock) {
            if (state.writesSuspended) return false
            state.repository to state.generation
        }
        if (repository?.replaceMessageContentAndWait(messageID, content) != true) return false
        synchronized(lock) {
            if (generation != state.generation) return true
            state.messages.value = state.messages.value.mapValues { (_, messages) ->
                if (messages.none { it.id == messageID }) {
                    messages
                } else {
                    messages.map { if (it.id == messageID) it.copy(content = content) else it }
                }
            }
        }
        return true
    }

    fun markPrivateMessageRead(messageID: String) {
        synchronized(lock) {
            if (state.writesSuspended) return
            if (messageID in state.readMessageIDs.value) return
            identities.canonicalizeLocked()
            state.readMessageIDs.value = state.readMessageIDs.value + messageID
            val conversationID = state.messages.value.entries
                .firstOrNull { (_, messages) -> messages.any { it.id == messageID } }
                ?.key
            if (conversationID != null) {
                val counts = state.unreadCounts.value.toMutableMap()
                val remaining = ((counts[conversationID] ?: 0) - 1).coerceAtLeast(0)
                if (remaining == 0) counts.remove(conversationID) else {
                    counts[conversationID] = remaining
                }
                state.unreadCounts.value = counts
            }
            state.repository?.markRead(messageID)
        }
    }

    fun isPrivateMessageRead(messageID: String): Boolean =
        messageID in state.readMessageIDs.value

    suspend fun setPrivateConversationRead(
        conversationID: String,
        isRead: Boolean
    ): Boolean {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        val repository = state.repository ?: return false
        val result = repository.setConversationReadAndWait(canonicalID, isRead)
        if (!result.success) return false
        synchronized(lock) {
            val messageIDs = state.messages.value
                .filterKeys { key ->
                    ContactDirectory.canonicalConversationId(key)
                        .equals(canonicalID, ignoreCase = true)
                }
                .values
                .flatten()
                .mapTo(linkedSetOf(), BitchatMessage::id)
            if (isRead) {
                state.readMessageIDs.value = state.readMessageIDs.value + messageIDs
                state.unreadCounts.value =
                    state.unreadCounts.value.filterKeys { key ->
                        !ContactDirectory.canonicalConversationId(key)
                            .equals(canonicalID, ignoreCase = true)
                    }
            } else {
                result.affectedMessageID?.let { latestMessageID ->
                    state.readMessageIDs.value =
                        state.readMessageIDs.value - latestMessageID
                    state.unreadCounts.value =
                        state.unreadCounts.value + (canonicalID to 1)
                }
            }
        }
        return true
    }

    fun removePrivateMessage(messageID: String) {
        synchronized(lock) {
            val updated = state.messages.value.toMutableMap()
            var changed = false
            updated.keys.toList().forEach { conversationID ->
                val messages = updated[conversationID].orEmpty()
                if (messages.any { it.id == messageID }) {
                    val remaining = messages.filterNot { it.id == messageID }
                    if (remaining.isEmpty()) {
                        updated.remove(conversationID)
                    } else {
                        updated[conversationID] = remaining
                    }
                    changed = true
                }
            }
            if (!changed) return
            state.repository?.deleteMessage(messageID)
            state.messages.value = updated
            val retainedConversationIDs = updated.keys
                .mapTo(mutableSetOf()) {
                    ContactDirectory.canonicalConversationId(it).lowercase()
                }
            state.displayNames.value =
                state.displayNames.value.filterKeys {
                    ContactDirectory.canonicalConversationId(it).lowercase() in
                        retainedConversationIDs
                }
            state.readMessageIDs.value = state.readMessageIDs.value - messageID
        }
    }
}
