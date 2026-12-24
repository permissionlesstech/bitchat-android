package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage

/**
 * Brings stored private conversations into memory, joins them with what arrived meanwhile, and lets
 * go of them again. Guarded by [lock].
 */
internal class PrivateConversationHistory(
    private val lock: Any,
    private val state: PrivateConversationState,
    private val ledger: MessageIdLedger,
    private val identities: PrivateConversationIdentities
) {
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
}
