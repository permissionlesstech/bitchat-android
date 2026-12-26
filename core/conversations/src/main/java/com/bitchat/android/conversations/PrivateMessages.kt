package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome

/**
 * The life of a private message: it is taken in and stored, changes its status, content and read
 * state, and is removed or dropped when there are too many. Guarded by the lock of [state].
 */
internal class PrivateMessages(
    private val state: PrivateConversationState,
    private val ledger: MessageIdLedger,
    private val identities: PrivateConversationIdentities
) {
    private val lock = state.lock
    private val retention = PrivateMessageRetention(state)

    fun addPrivateMessage(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean
    ): Boolean = synchronized(lock) {
        addPrivateMessageLocked(peerID, msg, forceRead, persistAsynchronously = true)
    }

    /** Replace-or-append used by a live voice row as its partial file becomes final media. */
    fun upsertPrivateMessage(peerID: String, msg: BitchatMessage, forceRead: Boolean) {
        synchronized(lock) {
            if (state.writesSuspended) return
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            val map = state.messages.value.toMutableMap()
            val matchingKey = map.keys.firstOrNull {
                ContactDirectory.canonicalConversationId(it).equals(canonicalID, ignoreCase = true)
            } ?: canonicalID
            val messages = map[matchingKey].orEmpty().toMutableList()
            val index = messages.indexOfFirst { it.id == msg.id }
            val contentChanged = index >= 0 && messages[index].content != msg.content
            if (index >= 0) {
                messages[index] = msg
            } else {
                messages += msg
                ledger.add(msg.id)
            }
            map[matchingKey] = messages
            state.messages.value = ContactDirectory.canonicalizePrivateChats(map)
            if (forceRead) {
                state.readMessageIDs.value = state.readMessageIDs.value + msg.id
            }
            state.repository?.upsertMessage(
                conversationID = canonicalID,
                aliases = identities.aliasesOf(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = msg,
                isRead = forceRead
            )
            // The stored row keeps the first content it was given, which for a live recording is the
            // partial file that is gone by now.
            if (contentChanged) state.repository?.replaceMessageContent(msg.id, msg.content)
        }
    }

    /**
     * Puts [replacement] where the message [oldID] was, so a message that learns its shared ID
     * keeps its place: a live voice note once the recording is final, or a sent photo once its
     * transfer has an ID. The read state carries over. Appends when [oldID] is not there.
     */
    fun replacePrivateMessage(
        peerID: String,
        oldID: String,
        replacement: BitchatMessage,
        forceRead: Boolean
    ) {
        if (oldID == replacement.id) return upsertPrivateMessage(peerID, replacement, forceRead)
        synchronized(lock) {
            if (state.writesSuspended) return
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            val map = state.messages.value.toMutableMap()
            val matchingKey = map.keys.firstOrNull {
                ContactDirectory.canonicalConversationId(it).equals(canonicalID, ignoreCase = true)
            } ?: canonicalID
            val messages = map[matchingKey].orEmpty()
                .filterNot { it.id == replacement.id }
                .toMutableList()
            val index = messages.indexOfFirst { it.id == oldID }
            if (index >= 0) messages[index] = replacement else messages += replacement
            ledger.add(replacement.id)
            PrivateMessageArrivalOrder.transfer(oldID, replacement.id)
            map[matchingKey] = messages
            state.messages.value = ContactDirectory.canonicalizePrivateChats(map)
            val isRead = forceRead || oldID in state.readMessageIDs.value
            state.readMessageIDs.value = (state.readMessageIDs.value - oldID).let {
                if (isRead) it + replacement.id else it
            }
            state.repository?.replaceMessage(
                oldMessageID = oldID,
                conversationID = canonicalID,
                aliases = identities.aliasesOf(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = replacement,
                isRead = isRead
            )
        }
    }

    /**
     * Persists an incoming private message before it is admitted to UI, unread, haptic, or
     * notification state. Transport callbacks invoke this from their background worker.
     */
    suspend fun addPrivateMessageDurably(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean
    ): Boolean {
        val persistence = synchronized(lock) {
            if (state.writesSuspended) return false
            if (msg.id in ledger || !ledger.reserve(msg.id)) {
                return false
            }
            privateMessagePersistence(peerID, msg, forceRead)
        }
        val repository = persistence.repository
        if (repository == null) {
            synchronized(lock) { ledger.release(msg.id) }
            return false
        }
        val persisted = repository.upsertMessageAndWait(
            conversationID = persistence.conversationID,
            aliases = persistence.aliases,
            displayName = persistence.displayName,
            message = msg,
            isRead = persistence.isRead
        )
        return synchronized(lock) {
            ledger.release(msg.id)
            if (
                !persisted ||
                state.writesSuspended ||
                persistence.generation != state.generation ||
                msg.id in ledger
            ) {
                return@synchronized false
            }
            addPrivateMessageLocked(
                peerID = peerID,
                msg = msg,
                forceRead = forceRead,
                persistAsynchronously = false
            )
        }
    }

    fun addPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean,
        persistAsynchronously: Boolean
    ): Boolean {
        if (state.writesSuspended) return false
        if (msg.id in ledger) return false
        ledger.add(msg.id)
        PrivateMessageArrivalOrder.record(msg.id)
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val map = state.messages.value.toMutableMap()
        val list = (map[conversationID] ?: emptyList()) + msg
        map[conversationID] = list
        state.messages.value = ContactDirectory.canonicalizePrivateChats(map)

        val isRead = forceRead ||
            msg.author != MessageAuthor.Other ||
            MessageReactionCodec.isReaction(msg) ||
            state.selectedPeer.value
                ?.let(ContactDirectory::canonicalConversationId)
                ?.equals(conversationID, ignoreCase = true) == true
        if (isRead) {
            state.readMessageIDs.value = state.readMessageIDs.value + msg.id
        } else {
            val counts = state.unreadCounts.value.toMutableMap()
            counts[conversationID] = (counts[conversationID] ?: 0) + 1
            state.unreadCounts.value = counts
        }
        val aliases = identities.aliasesOf(peerID, conversationID)
        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: msg.nameOfOtherPerson(conversationID)
        displayName
            ?.takeUnless {
                it.isBlank() || it.equals("Unknown", ignoreCase = true)
            }
            ?.let { identities.setDisplayNameLocked(conversationID, it) }
        if (persistAsynchronously) {
            state.repository?.upsertMessage(
                conversationID = conversationID,
                aliases = aliases,
                displayName = displayName,
                message = msg,
                isRead = isRead
            )
        }
        retention.pruneLocked(conversationID)
        return true
    }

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

    fun resetLocked() = retention.resetLocked()

    private fun privateMessagePersistence(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean
    ): PendingPrivateMessagePersistence {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val existingMessages = state.messages.value[conversationID].orEmpty()
        val isRead = forceRead ||
            msg.author != MessageAuthor.Other ||
            MessageReactionCodec.isReaction(msg) ||
            state.selectedPeer.value
                ?.let(ContactDirectory::canonicalConversationId)
                ?.equals(conversationID, ignoreCase = true) == true
        val aliases = identities.aliasesOf(peerID, conversationID)
        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: (existingMessages + msg).asReversed()
                .firstNotNullOfOrNull { it.nameOfOtherPerson(conversationID) }
        return PendingPrivateMessagePersistence(
            repository = state.repository,
            conversationID = conversationID,
            aliases = aliases,
            displayName = displayName,
            isRead = isRead,
            generation = state.generation
        )
    }

    /**
     * The sender's name if they are who [conversationID] is with. A message of ours that an older
     * version stored does not say so, but it is filed under somebody else's ID.
     */
    private fun BitchatMessage.nameOfOtherPerson(conversationID: String): String? = sender.takeIf {
        it.isNotBlank() && author == MessageAuthor.Other && senderPeerID?.let { senderID ->
            ContactDirectory.canonicalConversationId(senderID)
                .equals(conversationID, ignoreCase = true)
        } != false
    }
}

private data class PendingPrivateMessagePersistence(
    val repository: ConversationRepository?,
    val conversationID: String,
    val aliases: Set<String>,
    val displayName: String?,
    val isRead: Boolean,
    val generation: Long
)
