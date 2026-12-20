package com.bitchat.android.ui.session

import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.NotificationManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.matchingUnreadAliases
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Owns opening, closing, and atomic ownership tracking for the active private chat or group
 * conversation. Prevents races where closing or failing to start an older sheet/screen clears a
 * newly opened conversation.
 */
@ActivityRetainedScoped
class PrivateChatSession @Inject constructor(
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val notificationManager: NotificationManager,
    private val geohashSession: GeohashSession,
    private val groupRuntime: GroupRuntime,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) {
    private val ownerLock = Any()
    private var activeOwnerToken: Long = 0L
    private var activeConversationID: String? = null

    /** Optional hook used by Navigation 3 to push a private chat destination. */
    @Volatile
    var onNavigateToPrivateChat: ((String) -> Unit)? = null

    /** Optional hook used by Navigation 3 to close a private chat destination. */
    @Volatile
    var onClosePrivateChat: ((String) -> Unit)? = null

    init {
        closeChatsOfDepartedGroups()
        sessionScope.addOnCleared {
            AppStateStore.setSelectedPrivateChatPeer(null)
        }
    }

    fun isSameConversation(first: String, second: String): Boolean =
        ContactDirectory.canonicalConversationId(first)
            .equals(ContactDirectory.canonicalConversationId(second), ignoreCase = true)

    fun showSheet(peerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        state.setPrivateChatSheetPeer(conversationID)
        onNavigateToPrivateChat?.invoke(conversationID)
    }

    fun hideSheet() {
        state.setPrivateChatSheetPeer(null)
    }

    fun openGroup(groupPeerID: String) {
        privateChatManager.startPrivateChat(groupPeerID, meshAccess.unified)
        showSheet(groupPeerID)
    }

    /**
     * Loads history and activates [peerID] as the active private chat. Returns true if the chat
     * was accepted (not blocked) and remains the current owner.
     */
    suspend fun start(peerID: String): Boolean {
        if (peerID.startsWith("nostr_")) {
            geohashSession.ensureGeohashDMSubscriptionForConversation(peerID)
        }

        val token = synchronized(ownerLock) { ++activeOwnerToken }
        val (conversationID, success) = withContext(Dispatchers.IO) {
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            AppStateStore.loadPrivateConversationHistory(canonicalID)
            state.setPrivateChats(
                ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
            )
            val unreadAliases = matchingUnreadAliases(
                unreadConversationIDs = state.getUnreadPrivateMessagesValue(),
                canonicalConversationID = canonicalID,
                canonicalize = ContactDirectory::canonicalConversationId
            )
            canonicalID to privateChatManager.startPrivateChat(
                peerID = canonicalID,
                meshService = meshAccess.unified,
                unreadAliases = unreadAliases
            )
        }

        val stillOwner = synchronized(ownerLock) {
            if (activeOwnerToken != token) {
                false
            } else {
                activeConversationID = if (success) conversationID else null
                true
            }
        }
        if (!stillOwner) return false

        if (success) {
            if (state.getPrivateChatSheetPeerValue() == null) {
                state.setPrivateChatSheetPeer(conversationID)
            }
            notificationManager.setCurrentPrivateChatPeer(conversationID)
            notificationManager.clearNotificationsForSender(conversationID)
        } else {
            closeIfShowing(conversationID)
        }
        return success
    }

    /**
     * Closes the active private chat. When [expectedConversationID] is non-null, does nothing if
     * a different conversation has already taken ownership.
     */
    fun end(expectedConversationID: String? = null) {
        val conversationToRelease = synchronized(ownerLock) {
            val current = state.getSelectedPrivateChatPeerValue() ?: activeConversationID
            if (expectedConversationID != null &&
                current != null &&
                !isSameConversation(current, expectedConversationID)
            ) {
                return
            }
            val sheetPeer = state.getPrivateChatSheetPeerValue()
            if (expectedConversationID != null &&
                sheetPeer != null &&
                !isSameConversation(sheetPeer, expectedConversationID)
            ) {
                return
            }
            activeOwnerToken++
            activeConversationID = null
            current
        }

        privateChatManager.endPrivateChat()
        if (conversationToRelease != null) {
            AppStateStore.releasePrivateConversationHistory(conversationToRelease)
            state.setPrivateChats(
                ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
            )
        }
        notificationManager.setCurrentPrivateChatPeer(null)
        notificationManager.clearMeshMentionNotifications()
        hideSheet()
        if (expectedConversationID != null) {
            onClosePrivateChat?.invoke(expectedConversationID)
        } else if (conversationToRelease != null) {
            onClosePrivateChat?.invoke(conversationToRelease)
        }
    }

    /**
     * A sheet/screen whose chat was refused has nothing to offer, and the reason is posted to the
     * timeline behind it. A newer chat for someone else is left alone.
     */
    fun closeIfShowing(peerID: String) {
        val sheetPeer = state.getPrivateChatSheetPeerValue()
        if (sheetPeer != null) {
            if (isSameConversation(sheetPeer, peerID)) {
                end()
            }
            return
        }
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (selectedPeer != null && isSameConversation(selectedPeer, peerID)) {
            end()
        }
    }

    private fun closeChatsOfDepartedGroups() {
        sessionScope.scope.launch {
            var previous = emptySet<String>()
            groupRuntime.groups.collect { current ->
                val currentIDs = current.mapTo(HashSet()) { it.peerID }
                val departed = previous - currentIDs
                previous = currentIDs
                val selected = state.getSelectedPrivateChatPeerValue()
                val sheet = state.getPrivateChatSheetPeerValue()
                if (selected in departed || sheet in departed) {
                    end(expectedConversationID = selected ?: sheet)
                }
            }
        }
    }
}
