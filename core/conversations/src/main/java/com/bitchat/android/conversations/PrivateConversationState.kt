package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Private conversations as this process shows them, and whether they may be written at all.
 *
 * Changes are made while holding [lock]. Functions named `Locked` expect the caller to hold it.
 */
internal class PrivateConversationState(private val lock: Any) {
    // Private messages by peerID
    val messages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())
    val readMessageIDs = MutableStateFlow<Set<String>>(emptySet())
    val unreadCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val displayNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val selectedPeer = MutableStateFlow<String?>(null)

    @Volatile
    var repository: ConversationRepository? = null

    /** Set by a panic wipe: until it is over, nothing may be added or stored. */
    var writesSuspended = false
        private set

    /** Changes with every wipe, so work that began before one can tell that it is out of date. */
    var generation = 0L
        private set

    /**
     * Atomically hides all conversations, rejects in-flight transport deliveries, then waits for
     * every earlier database write and the panic wipe itself to finish.
     */
    suspend fun panicClearPrivateConversations(): Boolean {
        val repository = synchronized(lock) {
            writesSuspended = true
            startNewGenerationLocked()
            clearConversationsLocked()
            selectedPeer.value = null
            this.repository
        }
        return repository?.clearAllAndWait() ?: true
    }

    fun resumePrivateConversationsAfterPanic() {
        synchronized(lock) {
            writesSuspended = false
        }
    }

    fun startNewGenerationLocked() {
        generation += 1
    }

    fun clearConversationsLocked() {
        messages.value = emptyMap()
        readMessageIDs.value = emptySet()
        unreadCounts.value = emptyMap()
        displayNames.value = emptyMap()
    }
}
