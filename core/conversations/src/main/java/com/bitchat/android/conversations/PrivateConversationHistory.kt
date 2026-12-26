package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor

/**
 * Whole private conversations: brings stored ones into memory, joins them with what arrived
 * meanwhile, lets go of them again, and deletes them, for good or so that it can be undone.
 * Guarded by the lock of [state].
 */
internal class PrivateConversationHistory(
    private val state: PrivateConversationState,
    private val ledger: MessageIdLedger,
    private val identities: PrivateConversationIdentities,
    private val privateMessages: PrivateMessages
) {
    private val lock = state.lock

    suspend fun loadPrivateConversationHistory(conversationID: String): Boolean {
        val repository = state.repository ?: return false
        val snapshot = repository.loadConversationAndWait(
            ContactDirectory.canonicalConversationId(conversationID)
        ) ?: return false
        restorePrivateConversations(snapshot)
        return true
    }

    /**
     * Every photo, video and file of a private conversation in arrival order, whether or not its history
     * is loaded. What is in memory wins over what is stored, which may lag behind it.
     */
    suspend fun privatePhotosAndFiles(conversationID: String): List<BitchatMessage> {
        val stored = state.repository
            ?.loadPhotosAndFiles(ContactDirectory.canonicalConversationId(conversationID))
            .orEmpty()
        val live = privateThread(conversationID, state.messages.value)
            .filter { it.type in SHARED_MEDIA_TYPES }
            .associateBy { it.id }
        val storedIDs = stored.mapTo(HashSet()) { it.id }
        return stored.map { live[it.id] ?: it } + live.values.filter { it.id !in storedIDs }
    }

    /**
     * Returns all private messages for [peerID] across both its raw peer ID and canonical
     * contact ID (e.g. `contact:<fingerprint>` for favorited peers), sorted in arrival order.
     */
    fun privateThread(
        peerID: String,
        chats: Map<String, List<BitchatMessage>>
    ): List<BitchatMessage> {
        val canonicalID = ContactDirectory.canonicalConversationId(peerID)
        return chats.entries
            .filter { (key, _) ->
                key.equals(peerID, ignoreCase = true) ||
                    ContactDirectory.canonicalConversationId(key).equals(canonicalID, ignoreCase = true)
            }
            .flatMap { it.value }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<BitchatMessage> {
                    PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MAX_VALUE
                }.thenBy { it.timestamp.time }
            )
    }

    /**
     * Drops an opened conversation's full payloads from memory while retaining its summary row.
     * The complete bounded history remains encrypted in SQLite and is loaded again on demand.
     */
    fun releasePrivateConversationHistory(conversationID: String) {
        synchronized(lock) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            val matching = state.messages.value.entries.filter { (id, _) ->
                ContactDirectory.canonicalConversationId(id)
                    .equals(canonicalID, ignoreCase = true)
            }
            val latest = matching
                .flatMap { it.value }
                .distinctBy { it.id }
                .maxWithOrNull(
                    compareBy<BitchatMessage> {
                        PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MIN_VALUE
                    }.thenBy { it.timestamp.time }
                )
                ?: return
            val compacted = state.messages.value.toMutableMap()
            matching.forEach { compacted.remove(it.key) }
            compacted[canonicalID] = listOf(latest)
            state.messages.value = compacted
        }
    }

    fun restorePrivateConversations(snapshot: PersistedConversationSnapshot) {
        synchronized(lock) {
            if (state.writesSuspended) return
            val liveChats = state.messages.value
            val liveMessageIDs = liveChats.values.flatten().map { it.id }
            PrivateMessageArrivalOrder.restore(
                snapshot.arrivalOrder,
                liveMessageIDs,
                snapshot.receivedAtByMessageID,
                snapshot.arrivalSequenceByMessageID
            )

            val merged = linkedMapOf<String, MutableList<BitchatMessage>>()
            snapshot.chats.forEach { (conversationID, messages) ->
                merged.getOrPut(conversationID) { mutableListOf() }.addAll(messages)
            }
            liveChats.forEach { (conversationID, messages) ->
                val target = merged.getOrPut(conversationID) { mutableListOf() }
                messages
                    .filterNot { it.id in snapshot.deletedMessageIDs }
                    .forEach { live ->
                        val existingIndex = target.indexOfFirst { it.id == live.id }
                        if (existingIndex >= 0) {
                            target[existingIndex] = live
                        } else {
                            target.add(live)
                        }
                    }
            }

            merged.values.flatten().forEach { ledger.add(it.id) }
            ledger.addAll(snapshot.deletedMessageIDs)
            state.readMessageIDs.value =
                (snapshot.readMessageIDs + state.readMessageIDs.value) -
                    snapshot.deletedMessageIDs
            val unreadCounts = state.unreadCounts.value.toMutableMap()
            snapshot.unreadCounts.forEach { (conversationID, count) ->
                if (count > 0) unreadCounts[conversationID] = count
                else unreadCounts.remove(conversationID)
            }
            state.unreadCounts.value = unreadCounts
            state.displayNames.value =
                snapshot.displayNames + state.displayNames.value
            state.messages.value = ContactDirectory.canonicalizePrivateChats(
                merged.mapValues { (_, messages) ->
                    PrivateMessageArrivalOrder.order(messages.distinctBy { it.id })
                }
            )
            identities.canonicalizeLocked()
        }
    }

    fun deletePrivateConversation(peerOrConversationID: String): Set<String> {
        synchronized(lock) {
            val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
            val matchingKeys = state.messages.value.keys.filterTo(linkedSetOf()) { key ->
                ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            val aliases = (matchingKeys + peerOrConversationID + canonicalID)
                .flatMap { key ->
                    runCatching {
                        ContactDirectory.aliasesForConversation(key).toList()
                    }.getOrDefault(listOf(key))
                }
                .toSet()
            val messageIDs = matchingKeys
                .flatMapTo(linkedSetOf()) { state.messages.value[it].orEmpty().map { it.id } }

            // Queue the database deletion while holding the same lock used by addPrivateMessage.
            // A genuinely new arrival is therefore queued after the delete and starts a fresh chat.
            state.repository?.deleteConversation(canonicalID, aliases)

            val updated = state.messages.value.toMutableMap()
            matchingKeys.forEach(updated::remove)
            state.messages.value = updated
            identities.removeDisplayNamesLocked(canonicalID)
            state.readMessageIDs.value = state.readMessageIDs.value - messageIDs
            state.unreadCounts.value =
                state.unreadCounts.value - matchingKeys - canonicalID
            if (
                state.selectedPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(canonicalID, ignoreCase = true) == true
            ) {
                state.selectedPeer.value = null
            }
            return messageIDs
        }
    }

    /**
     * Deletes a conversation in a way [restoreDeletedConversation] can undo. The caller must call
     * [finishConversationDeletion] with the result once an undo is no longer offered.
     */
    suspend fun deletePrivateConversationAndWait(
        peerOrConversationID: String
    ): DeletedPrivateConversation? {
        loadPrivateConversationHistory(peerOrConversationID)
        val deletion = synchronized(lock) {
            if (state.writesSuspended) return null
            buildDeletedConversationLocked(peerOrConversationID)
        }
        val repository = state.repository ?: return null
        if (
            !repository.deleteConversationKeepingMediaAndWait(
                deletion.conversationID,
                deletion.aliases,
                deletion.deletionID
            )
        ) {
            return null
        }
        synchronized(lock) {
            val updated = state.messages.value.toMutableMap()
            updated.keys.toList().forEach { key ->
                if (
                    ContactDirectory.canonicalConversationId(key)
                        .equals(deletion.conversationID, ignoreCase = true)
                ) {
                    val remaining = updated[key].orEmpty().filterNot {
                        it.id in deletion.messageIDs
                    }
                    if (remaining.isEmpty()) updated.remove(key) else updated[key] = remaining
                }
            }
            state.messages.value = updated
            identities.removeDisplayNamesLocked(deletion.conversationID)
            state.readMessageIDs.value =
                state.readMessageIDs.value - deletion.messageIDs
            identities.canonicalizeLocked()
            val counts = state.unreadCounts.value.toMutableMap()
            val currentCount = counts[deletion.conversationID] ?: 0
            val remainingUnread = (currentCount - deletion.unreadMessageCount).coerceAtLeast(0)
            if (remainingUnread == 0) counts.remove(deletion.conversationID) else {
                counts[deletion.conversationID] = remainingUnread
            }
            state.unreadCounts.value = counts
            if (
                state.selectedPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(deletion.conversationID, ignoreCase = true) == true
            ) {
                state.selectedPeer.value = null
            }
        }
        return deletion
    }

    suspend fun restoreDeletedConversation(
        deletion: DeletedPrivateConversation
    ): Boolean {
        val repository = synchronized(lock) {
            if (state.writesSuspended) return false
            state.repository
        } ?: return false
        val restoredDisplayName =
            ContactDirectory.resolve(deletion.conversationID).displayName
                ?: deletion.displayName
        if (
            !repository.restoreConversationAndWait(
                conversationID = deletion.conversationID,
                aliases = deletion.aliases,
                displayName = restoredDisplayName,
                messages = deletion.messages,
                readMessageIDs = deletion.readMessageIDs
            )
        ) {
            return false
        }
        finishConversationDeletion(deletion)
        synchronized(lock) {
            ledger.removeAll(deletion.messageIDs)
            deletion.messages.forEach { message ->
                privateMessages.addPrivateMessageLocked(
                    peerID = deletion.conversationID,
                    msg = message,
                    forceRead = message.id in deletion.readMessageIDs,
                    persistAsynchronously = false
                )
            }
            restoredDisplayName?.let {
                identities.setDisplayNameLocked(deletion.conversationID, it)
            }
        }
        return true
    }

    /**
     * Deletes the files [deletion] kept for an undo, unless something else, such as another
     * deletion that can still be undone, uses them.
     */
    fun finishConversationDeletion(deletion: DeletedPrivateConversation) {
        synchronized(lock) {
            // A panic wipe takes the files itself, and nothing may touch the database after it.
            if (state.writesSuspended) return
            state.repository?.deletePendingMedia(deletion.deletionID)
        }
    }

    private fun buildDeletedConversationLocked(
        peerOrConversationID: String
    ): DeletedPrivateConversation {
        val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
        val matchingKeys = state.messages.value.keys.filterTo(linkedSetOf()) { key ->
            ContactDirectory.canonicalConversationId(key)
                .equals(canonicalID, ignoreCase = true)
        }
        val aliases = (matchingKeys + peerOrConversationID + canonicalID)
            .flatMap { key ->
                runCatching {
                    ContactDirectory.aliasesForConversation(key).toList()
                }.getOrDefault(listOf(key))
            }
            .toSet()
        val messages = matchingKeys
            .flatMap { state.messages.value[it].orEmpty() }
            .distinctBy(BitchatMessage::id)
        val messageIDs = messages.mapTo(linkedSetOf(), BitchatMessage::id)
        val readIDs = state.readMessageIDs.value.intersect(messageIDs)
        return DeletedPrivateConversation(
            conversationID = canonicalID,
            aliases = aliases,
            displayName = state.displayNames.value.entries
                .firstOrNull { (key, _) ->
                    ContactDirectory.canonicalConversationId(key)
                        .equals(canonicalID, ignoreCase = true)
                }
                ?.value
                ?: ContactDirectory.resolve(canonicalID).displayName,
            messages = messages,
            readMessageIDs = readIDs,
            unreadMessageCount = messages.count { message ->
                message.id !in readIDs && message.author == MessageAuthor.Other
            }
        )
    }
}

data class DeletedPrivateConversation(
    val conversationID: String,
    val aliases: Set<String>,
    val displayName: String?,
    val messages: List<BitchatMessage>,
    val readMessageIDs: Set<String>,
    val unreadMessageCount: Int,
    val wasPinned: Boolean = false,
    val wasMuted: Boolean = false,
    val draft: String? = null,
    /** Names the files this deletion keeps for an undo, apart from those of other deletions. */
    val deletionID: String = java.util.UUID.randomUUID().toString()
) {
    val messageIDs: Set<String> = messages.mapTo(linkedSetOf(), BitchatMessage::id)
}
