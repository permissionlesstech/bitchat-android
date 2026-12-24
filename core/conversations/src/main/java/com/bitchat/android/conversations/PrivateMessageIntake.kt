package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec

/** Takes private messages into the process-wide state and hands them to storage. Guarded by [lock]. */
internal class PrivateMessageIntake(
    private val lock: Any,
    private val state: PrivateConversationState,
    private val ledger: MessageIdLedger,
    private val identities: PrivateConversationIdentities,
    private val retention: PrivateMessageRetention
) {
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
