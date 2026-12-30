package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Private conversations as this process shows them, and whether they may be written at all.
 *
 * Changes are made while holding [lock]. Functions named `Locked` expect the caller to hold it.
 */
internal class PrivateConversationState(val lock: Any) {
    // Private messages by peerID
    val messages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())

    /** The unread messages of each conversation, as [repository] last published them. */
    val unreadMessageIDs = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val displayNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val selectedPeer = MutableStateFlow<String?>(null)

    /** The chat on screen in the foreground, which [visiblePeerOwner] put there. */
    val visiblePeer = MutableStateFlow<String?>(null)
    private var visiblePeerOwner: Any? = null

    @Volatile
    var repository: ConversationRepository? = null
        private set

    /** Set by a panic wipe: until it is over, nothing may be added or stored. */
    var writesSuspended = false
        private set

    /** Changes with every wipe, so work that began before one can tell that it is out of date. */
    var generation = 0L
        private set

    fun attachRepository(repository: ConversationRepository?) {
        synchronized(lock) {
            if (repository !== this.repository) unreadMessageIDs.value = emptyMap()
            this.repository = repository
            repository?.onUnreadChanged = { unread ->
                synchronized(lock) {
                    // Writes queued before a panic wipe still finish, and must not show anything again.
                    if (repository === this.repository && !writesSuspended) {
                        unreadMessageIDs.value = unread
                    }
                }
            }
        }
    }

    fun showLocked(conversationID: String, owner: Any) {
        visiblePeer.value = conversationID
        visiblePeerOwner = owner
    }

    /** Takes the visible chat off screen, with [owner] only if that one showed it. */
    fun hide(owner: Any? = null): Boolean = synchronized(lock) {
        if (visiblePeer.value == null) return false
        if (owner != null && visiblePeerOwner !== owner) return false
        visiblePeer.value = null
        visiblePeerOwner = null
        true
    }

    fun isVisible(conversationID: String): Boolean {
        val visible = visiblePeer.value ?: return false
        return ContactDirectory.canonicalConversationId(visible)
            .equals(ContactDirectory.canonicalConversationId(conversationID), ignoreCase = true)
    }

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
            hide()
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
        unreadMessageIDs.value = emptyMap()
        displayNames.value = emptyMap()
    }
}
