package com.bitchat.android.conversations

/**
 * Keeps each private conversation, its name and its unread count under the one ID of the person it
 * is with, while the IDs that person is known by change. Guarded by the lock of [state].
 */
internal class PrivateConversationIdentities(private val state: PrivateConversationState) {
    private val lock = state.lock

    /**
     * Derive aliases from the routed conversation, never from the message author.
     *
     * For outgoing messages senderPeerID is our own ID, which is shared by every private chat.
     * Persisting it as an alias would merge otherwise unrelated conversation histories.
     */
    fun aliasesOf(
        peerID: String,
        conversationID: String
    ): Set<String> = runCatching {
        ContactDirectory.aliasesForConversation(peerID) +
            ContactDirectory.aliasesForConversation(conversationID)
    }.getOrDefault(setOf(peerID, conversationID))

    fun unifyPrivateChatsIntoPeer(
        targetPeerID: String,
        keysToMerge: List<String>,
        canonicalizeAfterMerge: Boolean
    ) {
        if (keysToMerge.isEmpty()) return
        synchronized(lock) {
            if (state.writesSuspended) return
            val targetConversationID = ContactDirectory.canonicalConversationId(targetPeerID)
            val persistenceAliases = (keysToMerge + targetPeerID + targetConversationID)
                .flatMap { key ->
                    runCatching {
                        ContactDirectory.aliasesForConversation(key).toList()
                    }.getOrDefault(listOf(key))
                }
                .toSet()
            state.repository?.mergeAliases(targetConversationID, persistenceAliases)
            val map = state.messages.value.toMutableMap()
            val targetList = (map[targetConversationID] ?: emptyList()).toMutableList()
            val targetIds = targetList.map { it.id }.toMutableSet()
            var changed = false

            keysToMerge.distinct().forEach { key ->
                val canonicalKey = ContactDirectory.canonicalConversationId(key)
                if (canonicalKey == targetConversationID) {
                    val messages = map.remove(key)
                    if (messages != null) {
                        changed = true
                        messages.forEach { message ->
                            if (targetIds.add(message.id)) targetList.add(message)
                        }
                    }
                    return@forEach
                }
                if (key == targetConversationID) return@forEach
                val messages = map.remove(key) ?: return@forEach
                changed = true
                messages.forEach { message ->
                    if (targetIds.add(message.id)) {
                        targetList.add(message)
                    }
                }
            }

            if (changed) {
                if (targetList.isEmpty()) {
                    map.remove(targetConversationID)
                } else {
                    map[targetConversationID] = targetList
                }
                state.messages.value = map
            }
            if (canonicalizeAfterMerge) canonicalizeLocked()
        }
    }

    fun reconcilePeerConversations(peers: List<PeerConversationReconciler.PeerAliases>) {
        synchronized(lock) {
            peers.forEach { peer ->
                unifyPrivateChatsIntoPeer(peer.conversationID, peer.aliases.toList(), canonicalizeAfterMerge = false)
            }
            canonicalizeLocked()
        }
    }

    fun canonicalizePrivateChats() {
        synchronized(lock) {
            canonicalizeLocked()
        }
    }

    /**
     * Applies current peer announcements to retained conversations and persists the latest name
     * independently of message history. A nickname change must not require another message to
     * survive process death.
     */
    fun updatePrivateConversationDisplayNames(peerNicknames: Map<String, String>) {
        if (peerNicknames.isEmpty()) return
        synchronized(lock) {
            if (state.writesSuspended || state.messages.value.isEmpty()) return
            canonicalizeLocked()
            val conversationIDs = state.messages.value.keys
                .mapTo(mutableSetOf()) { it.lowercase() }
            peerNicknames.forEach { (peerID, nickname) ->
                val usableName = nickname.takeUnless {
                    it.isBlank() || it.equals("Unknown", ignoreCase = true)
                } ?: return@forEach
                val canonicalID = ContactDirectory.canonicalConversationId(peerID)
                if (canonicalID.lowercase() !in conversationIDs) {
                    return@forEach
                }
                setDisplayNameLocked(canonicalID, usableName)
                val aliases = runCatching {
                    ContactDirectory.aliasesForConversation(peerID) +
                        ContactDirectory.aliasesForConversation(canonicalID)
                }.getOrDefault(setOf(peerID, canonicalID))
                state.repository?.updateConversationIdentity(
                    conversationID = canonicalID,
                    aliases = aliases,
                    displayName = usableName
                )
            }
        }
    }

    fun setDisplayNameLocked(
        conversationID: String,
        displayName: String
    ) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        val updated = state.displayNames.value
            .filterKeys { key ->
                !ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            .toMutableMap()
        updated[canonicalID] = displayName
        state.displayNames.value = updated
    }

    fun removeDisplayNamesLocked(conversationID: String) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        state.displayNames.value =
            state.displayNames.value.filterKeys { key ->
                !ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
    }

    /**
     * Identity mappings can become richer after a Noise handshake or favorite/Nostr update.
     * Keep every process-wide projection on the same canonical key so unread/read/delete updates
     * cannot leave a stale alias behind.
     */
    fun canonicalizeLocked() {
        val canonicalChats = ContactDirectory.canonicalizePrivateChats(state.messages.value)
        if (canonicalChats != state.messages.value) {
            state.messages.value = canonicalChats
        }

        val canonicalUnreadCounts = linkedMapOf<String, Int>()
        state.unreadCounts.value.forEach { (conversationID, count) ->
            if (count <= 0) return@forEach
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            canonicalUnreadCounts[canonicalID] =
                (canonicalUnreadCounts[canonicalID] ?: 0) + count
        }
        if (canonicalUnreadCounts != state.unreadCounts.value) {
            state.unreadCounts.value = canonicalUnreadCounts
        }

        val canonicalDisplayNames = linkedMapOf<String, String>()
        state.displayNames.value.forEach { (conversationID, displayName) ->
            if (displayName.isBlank()) return@forEach
            canonicalDisplayNames[
                ContactDirectory.canonicalConversationId(conversationID)
            ] = displayName
        }
        if (canonicalDisplayNames != state.displayNames.value) {
            state.displayNames.value = canonicalDisplayNames
        }

        state.selectedPeer.value?.let { selected ->
            val canonicalSelected = ContactDirectory.canonicalConversationId(selected)
            if (canonicalSelected != selected) {
                state.selectedPeer.value = canonicalSelected
            }
        }
    }
}
