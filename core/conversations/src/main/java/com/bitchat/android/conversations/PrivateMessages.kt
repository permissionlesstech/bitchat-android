package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred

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
        if (!addPrivateMessageLocked(peerID, msg)) return false
        // A durable insert of the same message that is still being written must not add it as well.
        ledger.release(msg.id)
        val isRead = forceRead ||
            isReadOnArrival(ContactDirectory.canonicalConversationId(peerID), msg)
        persistPrivateMessageLocked(peerID, msg, isRead)
        true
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
            val previous = messages.getOrNull(index)
            if (index >= 0) {
                messages[index] = msg
            } else {
                if (msg.id in ledger) return
                messages += msg
                ledger.add(msg.id)
            }
            map[matchingKey] = messages
            state.messages.value = ContactDirectory.canonicalizePrivateChats(map)
            val aliases = identities.aliasesOf(peerID, canonicalID)
            state.repository?.upsertMessage(
                conversationID = canonicalID,
                aliases = aliases,
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = msg,
                isRead = forceRead || isReadOnArrival(canonicalID, msg)
            )
            // The stored row keeps the first content it was given, which for a live recording is the
            // partial file that is gone by now.
            if (previous != null && previous.content != msg.content) {
                state.repository?.replaceMessageContent(
                    expected = previous,
                    content = msg.content,
                    conversationID = canonicalID,
                    aliases = aliases
                )
            }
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
            val existing = map[matchingKey].orEmpty()
            if (existing.none { it.id == replacement.id } && replacement.id in ledger) return
            val messages = existing
                .filterNot { it.id == replacement.id }
                .toMutableList()
            val index = messages.indexOfFirst { it.id == oldID }
            if (index >= 0) messages[index] = replacement else messages += replacement
            ledger.add(replacement.id)
            PrivateMessageArrivalOrder.transfer(oldID, replacement.id)
            map[matchingKey] = messages
            state.messages.value = ContactDirectory.canonicalizePrivateChats(map)
            state.repository?.replaceMessage(
                oldMessageID = oldID,
                conversationID = canonicalID,
                aliases = identities.aliasesOf(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = replacement,
                isRead = forceRead || isReadOnArrival(canonicalID, replacement)
            )
        }
    }

    /**
     * Persists an incoming private message before it is admitted to UI, unread, haptic, or
     * notification state. Transport callbacks invoke this from their background worker.
     *
     * It is stored as unread even while its chat is on screen, and marked read once it has entered
     * the chat. If the user leaves before that, or the process ends, it was never seen.
     */
    suspend fun addPrivateMessageDurably(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean
    ): Boolean {
        val isRead = forceRead || neverCountsAsUnread(msg)
        val (write, generation) = synchronized(lock) {
            if (state.writesSuspended || state.repository == null) return false
            if (msg.id in ledger || !ledger.reserve(msg.id)) {
                return false
            }
            persistPrivateMessageLocked(peerID, msg, isRead) to state.generation
        }
        val persisted = try {
            write?.await() == true
        } catch (cancelled: CancellationException) {
            write?.cancel()
            synchronized(lock) { ledger.release(msg.id) }
            throw cancelled
        }
        return synchronized(lock) {
            val isStillExpected = ledger.release(msg.id)
            if (
                !isStillExpected ||
                !persisted ||
                state.writesSuspended ||
                generation != state.generation
            ) {
                return@synchronized false
            }
            // The history may have been read between this write and now, and shows it already.
            val isShown = msg.id in ledger || addPrivateMessageLocked(peerID, msg)
            val conversationID = ContactDirectory.canonicalConversationId(peerID)
            if (isShown && !isRead && state.isVisible(conversationID)) {
                setPrivateConversationReadLocked(conversationID, isRead = true)
            }
            isShown
        }
    }

    fun addPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage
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

        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: msg.nameOfOtherPerson(conversationID)
        displayName
            ?.takeUnless {
                it.isBlank() || it.equals("Unknown", ignoreCase = true)
            }
            ?.let { identities.setDisplayNameLocked(conversationID, it) }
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

    /** The conversation that holds exactly this [message], not just one with the same ID. */
    fun conversationIdForPrivateMessage(message: BitchatMessage): String? = synchronized(lock) {
        state.messages.value.entries
            .firstOrNull { (_, messages) -> messages.any { it.matchesContentReplacementTarget(message) } }
            ?.key?.let(ContactDirectory::canonicalConversationId)
    }

    /**
     * Points a received media message at its downloaded file. Returns false if the change could not
     * be stored or the message no longer exists; the caller then still owns the file. Once stored,
     * the file belongs to the message even if this process's view of it was cleared meanwhile.
     */
    suspend fun replacePrivateMessageContent(
        expected: BitchatMessage,
        content: String,
        conversationID: String?
    ): Boolean {
        val canonicalID = conversationID?.let(ContactDirectory::canonicalConversationId)
        val aliases = if (conversationID != null && canonicalID != null) {
            identities.aliasesOf(conversationID, canonicalID)
        } else {
            emptySet()
        }
        val (repository, generation) = synchronized(lock) {
            if (state.writesSuspended) return false
            state.repository to state.generation
        }
        if (repository?.replaceMessageContentAndWait(expected, content, canonicalID, aliases) != true) {
            return false
        }
        synchronized(lock) {
            if (generation != state.generation) return true
            fun BitchatMessage.isTarget() =
                matchesContentReplacementTarget(expected, allowLiveVoiceFallback = canonicalID != null)
            state.messages.value = state.messages.value.mapValues { (key, messages) ->
                val sameConversation = canonicalID == null ||
                    ContactDirectory.canonicalConversationId(key).equals(canonicalID, ignoreCase = true)
                if (!sameConversation || messages.none { it.isTarget() }) {
                    messages
                } else {
                    messages.map { if (it.isTarget()) it.copy(content = content) else it }
                }
            }
        }
        return true
    }

    /**
     * Puts the chat with [peerID] on screen for [owner] and marks it read. Messages enter a chat
     * under the same lock, so each one is either marked read here or enters a chat that is already
     * on screen.
     */
    fun showPrivateChat(peerID: String, owner: Any) {
        synchronized(lock) {
            val conversationID = ContactDirectory.canonicalConversationId(peerID)
            state.showLocked(conversationID, owner)
            if (!state.writesSuspended) {
                setPrivateConversationReadLocked(conversationID, isRead = true)
            }
        }
    }

    /** Returns once the change is stored and shows in [PrivateConversationState.unreadMessageIDs]. */
    suspend fun setPrivateConversationRead(
        conversationID: String,
        isRead: Boolean
    ): Boolean {
        val write = synchronized(lock) {
            if (state.writesSuspended) return false
            setPrivateConversationReadLocked(
                ContactDirectory.canonicalConversationId(conversationID),
                isRead
            )
        }
        return write?.await() == true
    }

    private fun setPrivateConversationReadLocked(
        conversationID: String,
        isRead: Boolean
    ): Deferred<Boolean>? = state.repository?.setConversationRead(
        conversationID = conversationID,
        aliases = identities.aliasesOf(conversationID, conversationID),
        isRead = isRead,
        // Stored or about to be, but not in the chat yet, so nobody has read them.
        notShownMessageIDs = ledger.reservedButNotAdded()
    )

    private fun isReadOnArrival(conversationID: String, message: BitchatMessage): Boolean =
        neverCountsAsUnread(message) || state.isVisible(conversationID)

    private fun neverCountsAsUnread(message: BitchatMessage): Boolean =
        message.author != MessageAuthor.Other || MessageReactionCodec.isReaction(message)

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
        }
    }

    fun resetLocked() = retention.resetLocked()

    /** Queues the write of a new message. The result tells whether it was not stored before. */
    private fun persistPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage,
        isRead: Boolean
    ): Deferred<Boolean>? {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val existingMessages = state.messages.value[conversationID].orEmpty()
        return state.repository?.upsertMessage(
            conversationID = conversationID,
            aliases = identities.aliasesOf(peerID, conversationID),
            displayName = ContactDirectory.resolve(conversationID).displayName
                ?: (existingMessages + msg).asReversed()
                    .firstNotNullOfOrNull { it.nameOfOtherPerson(conversationID) },
            message = msg,
            isRead = isRead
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
