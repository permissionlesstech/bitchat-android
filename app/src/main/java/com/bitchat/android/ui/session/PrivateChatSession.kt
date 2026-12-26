package com.bitchat.android.ui.session

import android.app.Application
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.ChatState
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.matchingUnreadAliases
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val application: Application,
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val notificationManager: NotificationManager,
    private val geohashSession: GeohashSession,
    private val groupRuntime: GroupRuntime,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) {
    private companion object {
        const val HISTORY_PRELOAD_TIMEOUT_MS = 250L
    }

    private val ownerLock = Any()
    private var activeOwnerToken: Long = 0L
    private var activeConversationID: String? = null

    /** The chat whose history is being read before its screen is pushed. Main thread only. */
    private var pendingOpen: PendingOpen? = null

    private class PendingOpen(val conversationID: String)

    /** A history being read for a chat that is opening, so its screen does not read it again. */
    @Volatile
    private var historyRead: HistoryRead? = null

    private class HistoryRead(val conversationID: String, val result: Deferred<Boolean>)

    private val _loadedConversationID = MutableStateFlow<String?>(null)

    /**
     * The chat whose whole history is in [ChatState.privateChats]. Any other chat may hold only
     * its latest message, which a screen must not show as if it were the conversation.
     */
    val loadedConversationID: StateFlow<String?> = _loadedConversationID.asStateFlow()

    private val _pendingCrewRadarPeer = MutableStateFlow<String?>(null)
    val pendingCrewRadarPeer: StateFlow<String?> = _pendingCrewRadarPeer.asStateFlow()

    /** Optional hook used by Navigation 3 to push a private chat destination. */
    @Volatile
    var onNavigateToPrivateChat: ((String) -> Unit)? = null

    /** Optional hook used by Navigation 3 to close a private chat destination. */
    @Volatile
    var onClosePrivateChat: ((String) -> Unit)? = null

    init {
        closeChatsOfDepartedGroups()
        sessionScope.addOnCleared {
            AppStateStore.clearVisiblePrivateChatPeer()
            AppStateStore.setSelectedPrivateChatPeer(null)
        }
    }

    fun isSameConversation(first: String, second: String): Boolean =
        ContactDirectory.canonicalConversationId(first)
            .equals(ContactDirectory.canonicalConversationId(second), ignoreCase = true)

    /**
     * Opens the chat with [peerID]. Its history is read before the screen is pushed, so the chat
     * slides in complete and already at its newest message. A slow read only delays the screen by
     * [HISTORY_PRELOAD_TIMEOUT_MS]; the rest then appears in place.
     *
     * [onOpening] runs right before the push, in the same frame, for callers that close
     * themselves or put a screen underneath. Neither happens if [cancelPendingOpen] comes first.
     */
    fun showSheet(
        peerID: String,
        openCrewRadar: Boolean = false,
        onOpening: () -> Unit = {}
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (pendingOpen?.let { isSameConversation(it.conversationID, conversationID) } == true) {
            // A second tap while the first is loading: that one opens it.
            if (openCrewRadar) _pendingCrewRadarPeer.value = conversationID
            return
        }
        if (openCrewRadar) {
            _pendingCrewRadarPeer.value = conversationID
        } else {
            clearPendingCrewRadar(conversationID)
        }
        state.setPrivateChatSheetPeer(conversationID)
        val request = PendingOpen(conversationID)
        pendingOpen = request
        sessionScope.scope.launch {
            val history = async(Dispatchers.IO) {
                AppStateStore.loadPrivateConversationHistory(conversationID)
            }
            historyRead = HistoryRead(conversationID, history)
            history.invokeOnCompletion { if (historyRead?.result === history) historyRead = null }
            val loaded = withTimeoutOrNull(HISTORY_PRELOAD_TIMEOUT_MS) { history.await() } == true
            val stillWanted = pendingOpen === request &&
                state.getPrivateChatSheetPeerValue()
                    ?.let { isSameConversation(it, conversationID) } == true
            if (pendingOpen === request) pendingOpen = null
            if (!stillWanted) {
                history.await()
                releaseUnlessActive(conversationID)
                return@launch
            }
            if (loaded) {
                state.setPrivateChats(
                    ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
                )
                _loadedConversationID.value = conversationID
            }
            onOpening()
            onNavigateToPrivateChat?.invoke(conversationID)
        }
    }

    /** Drops a chat that is still being opened, because the user has gone somewhere else. */
    fun cancelPendingOpen() {
        val pending = pendingOpen ?: return
        pendingOpen = null
        clearPendingCrewRadar(pending.conversationID)
        // `/msg` and group links select the chat before its screen opens. That screen never
        // started, so the selection goes too, or the main composer would keep sending privately.
        val selectedOnlyForOpen = synchronized(ownerLock) {
            val selected = state.getSelectedPrivateChatPeerValue()
            val active = activeConversationID
            selected != null &&
                isSameConversation(selected, pending.conversationID) &&
                (active == null || !isSameConversation(active, pending.conversationID))
        }
        if (selectedOnlyForOpen) privateChatManager.endPrivateChat()
        val sheetPeer = state.getPrivateChatSheetPeerValue() ?: return
        if (isSameConversation(sheetPeer, pending.conversationID)) {
            state.setPrivateChatSheetPeer(state.getSelectedPrivateChatPeerValue())
        }
    }

    private fun releaseUnlessActive(conversationID: String) {
        // Another open of the same chat is still loading it.
        if (pendingOpen?.let { isSameConversation(it.conversationID, conversationID) } == true) return
        val isActive = synchronized(ownerLock) {
            val active = state.getSelectedPrivateChatPeerValue() ?: activeConversationID
            active != null && isSameConversation(active, conversationID)
        }
        if (!isActive) {
            forgetLoaded(conversationID)
            AppStateStore.releasePrivateConversationHistory(conversationID)
        }
    }

    private fun forgetLoaded(conversationID: String) {
        val loaded = _loadedConversationID.value ?: return
        if (isSameConversation(loaded, conversationID)) {
            _loadedConversationID.compareAndSet(loaded, null)
        }
    }

    /** Opens the Crew Radar of a group whose chat is already open. */
    fun showCrewRadar(peerID: String) {
        _pendingCrewRadarPeer.value = ContactDirectory.canonicalConversationId(peerID)
    }

    fun consumePendingCrewRadar(peerID: String): Boolean {
        val pending = _pendingCrewRadarPeer.value ?: return false
        if (!isSameConversation(pending, peerID)) return false
        return _pendingCrewRadarPeer.compareAndSet(pending, null)
    }

    private fun clearPendingCrewRadar(peerID: String?) {
        val pending = _pendingCrewRadarPeer.value ?: return
        if (peerID == null || isSameConversation(pending, peerID)) {
            _pendingCrewRadarPeer.compareAndSet(pending, null)
        }
    }

    fun hideSheet() {
        state.setPrivateChatSheetPeer(null)
    }

    /**
     * Blocks a person under every identity we know: their mesh fingerprint and their Nostr keys.
     * Returns false if there is nothing to block them by.
     */
    fun blockPerson(peerID: String): Boolean {
        // Looked up first: blocking closes the chat that may tell who this is.
        val pubkeys = privateChatManager.nostrPubkeysOf(peerID)
        val blocksMeshPeer = privateChatManager.blockPeer(peerID, meshAccess.unified, announces = false)
        if (!blocksMeshPeer && pubkeys.isEmpty()) return false
        pubkeys.forEach(geohashSession::blockPubkey)
        closeIfShowing(peerID)
        return true
    }

    /** Lifts every block that [blockPerson] sets. Returns false if there was none. */
    fun unblockPerson(peerID: String): Boolean {
        if (!privateChatManager.isPeerBlocked(peerID)) return false
        privateChatManager.unblockPeer(peerID, meshAccess.unified, announces = false)
        privateChatManager.nostrPubkeysOf(peerID).forEach(geohashSession::unblockPubkey)
        return true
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
        val (conversationID, unreadAliases) = withContext(Dispatchers.IO) {
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            // Reading decrypts every message, which takes a moment in a long chat: once is enough.
            val alreadyRead = _loadedConversationID.value?.let { isSameConversation(it, canonicalID) } == true ||
                historyRead?.takeIf { isSameConversation(it.conversationID, canonicalID) }?.result?.await() == true
            if (!alreadyRead) AppStateStore.loadPrivateConversationHistory(canonicalID)
            val aliases = matchingUnreadAliases(
                unreadConversationIDs = state.getUnreadPrivateMessagesValue(),
                canonicalConversationID = canonicalID,
                canonicalize = ContactDirectory::canonicalConversationId
            )
            canonicalID to aliases
        }

        val (stillOwner, success) = synchronized(ownerLock) {
            if (activeOwnerToken != token) {
                false to false
            } else {
                state.setPrivateChats(
                    ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
                )
                _loadedConversationID.value = conversationID
                val started = privateChatManager.startPrivateChat(
                    peerID = conversationID,
                    meshService = meshAccess.unified,
                    unreadAliases = unreadAliases
                )
                activeConversationID = if (started) conversationID else null
                true to started
            }
        }
        if (!stillOwner) {
            val shouldRelease = synchronized(ownerLock) {
                val active = state.getSelectedPrivateChatPeerValue() ?: activeConversationID
                active == null || !isSameConversation(active, conversationID)
            }
            if (shouldRelease) {
                forgetLoaded(conversationID)
                AppStateStore.releasePrivateConversationHistory(conversationID)
            }
            return false
        }

        if (success) {
            if (state.getPrivateChatSheetPeerValue() == null) {
                state.setPrivateChatSheetPeer(conversationID)
            }
        } else {
            closeIfShowing(conversationID)
        }
        return success
    }

    /**
     * Updates which private or group thread is actively visible to the user in the foreground.
     * Setting a visible conversation atomically marks it read in [AppStateStore], acknowledges its
     * notifications, and sends any pending 1:1 mesh read receipts.
     */
    fun setVisibleConversation(conversationID: String?, owner: Any) {
        if (conversationID == null) {
            if (AppStateStore.clearVisiblePrivateChatPeer(owner = owner)) {
                notificationManager.setCurrentPrivateChatPeer(null)
            }
            return
        }
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        val unreadAliases = matchingUnreadAliases(
            unreadConversationIDs = state.getUnreadPrivateMessagesValue(),
            canonicalConversationID = canonicalID,
            canonicalize = ContactDirectory::canonicalConversationId
        )
        AppStateStore.setVisiblePrivateChatPeer(
            peerID = canonicalID,
            owner = owner,
            markRead = true
        )
        privateChatManager.onConversationViewed(
            peerID = canonicalID,
            meshService = meshAccess.unified,
            unreadAliases = unreadAliases
        )
        notificationManager.setCurrentPrivateChatPeer(canonicalID)
        notificationManager.clearNotificationsForSender(canonicalID)
        if (GroupIds.isGroup(canonicalID)) {
            NotificationManager.acknowledgeConversation(application, canonicalID)
        }
    }

    fun clearVisibleConversation(owner: Any) {
        if (AppStateStore.clearVisiblePrivateChatPeer(owner = owner)) {
            notificationManager.setCurrentPrivateChatPeer(null)
        }
    }

    /**
     * Makes an open chat the active one again, once a page about it is back in front of another
     * chat. Its history is then loaded by the time the user returns to the chat itself.
     */
    suspend fun resume(peerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val isActive = synchronized(ownerLock) {
            state.getSelectedPrivateChatPeerValue()?.let { isSameConversation(it, conversationID) } == true
        }
        if (isActive) return
        // Claimed first, so that the page just left cannot end this chat instead of its own.
        state.setPrivateChatSheetPeer(conversationID)
        start(conversationID)
    }

    /**
     * Closes the active private chat. When [expectedConversationID] is non-null and a different
     * conversation has already taken ownership, only lets go of the history that was loaded for it.
     */
    fun end(expectedConversationID: String? = null) {
        if (expectedConversationID != null && isOwnedByAnother(expectedConversationID)) {
            releaseUnlessActive(expectedConversationID)
            return
        }
        val conversationToRelease = synchronized(ownerLock) {
            // Another chat may have taken over since the check above.
            if (expectedConversationID != null && isOwnedByAnother(expectedConversationID)) return
            val current = state.getSelectedPrivateChatPeerValue() ?: activeConversationID
            activeOwnerToken++
            activeConversationID = null
            current
        }

        privateChatManager.endPrivateChat()
        if (conversationToRelease != null) {
            AppStateStore.clearVisiblePrivateChatPeer(expectedPeerID = conversationToRelease)
            forgetLoaded(conversationToRelease)
            AppStateStore.releasePrivateConversationHistory(conversationToRelease)
            state.setPrivateChats(
                ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
            )
        }
        notificationManager.setCurrentPrivateChatPeer(null)
        notificationManager.clearMeshMentionNotifications()
        clearPendingCrewRadar(expectedConversationID ?: conversationToRelease)
        hideSheet()
        if (expectedConversationID != null) {
            onClosePrivateChat?.invoke(expectedConversationID)
        } else if (conversationToRelease != null) {
            onClosePrivateChat?.invoke(conversationToRelease)
        }
    }

    private fun isOwnedByAnother(conversationID: String): Boolean = synchronized(ownerLock) {
        listOfNotNull(
            state.getSelectedPrivateChatPeerValue() ?: activeConversationID,
            state.getPrivateChatSheetPeerValue()
        ).any { !isSameConversation(it, conversationID) }
    }

    /**
     * A sheet/screen whose chat was refused has nothing to offer, and the reason is posted to the
     * timeline behind it. A newer chat for someone else is left alone.
     */
    fun closeIfShowing(peerID: String) {
        val conversationToRelease = synchronized(ownerLock) {
            val sheetPeer = state.getPrivateChatSheetPeerValue()
            val selectedPeer = state.getSelectedPrivateChatPeerValue() ?: activeConversationID
            val matches = when {
                sheetPeer != null -> isSameConversation(sheetPeer, peerID)
                selectedPeer != null -> isSameConversation(selectedPeer, peerID)
                // Restored PrivateChatRoute for a blocked peer where neither sheetPeer nor
                // selectedPeer was ever set yet.
                else -> true
            }
            if (!matches) return
            activeOwnerToken++
            activeConversationID = null
            selectedPeer
        }

        privateChatManager.endPrivateChat()
        AppStateStore.clearVisiblePrivateChatPeer(expectedPeerID = conversationToRelease ?: peerID)
        if (conversationToRelease != null) {
            forgetLoaded(conversationToRelease)
            AppStateStore.releasePrivateConversationHistory(conversationToRelease)
            state.setPrivateChats(
                ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
            )
        }
        notificationManager.setCurrentPrivateChatPeer(null)
        notificationManager.clearMeshMentionNotifications()
        clearPendingCrewRadar(peerID)
        hideSheet()
        onClosePrivateChat?.invoke(peerID)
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
                // Also those behind the chat of a member, which ending that one leaves on the stack.
                departed.forEach { onClosePrivateChat?.invoke(it) }
            }
        }
    }
}
