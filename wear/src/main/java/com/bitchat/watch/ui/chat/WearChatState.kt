package com.bitchat.watch.ui.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide UI state for the watch app: unread DM counters and the currently open DM thread.
 */
object WearChatState {
    private val _unreadDms = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadDms: StateFlow<Map<String, Int>> = _unreadDms.asStateFlow()

    @Volatile
    var appInForeground: Boolean = false
        private set

    /** The private or group chat on screen. */
    @Volatile
    var openDmPeer: String? = null

    /** The group whose crew radar is on screen. */
    @Volatile
    var openRadar: String? = null

    /** Whether the user sees what arrives in this private or group chat. */
    fun isViewing(peerID: String): Boolean = appInForeground && openDmPeer == peerID

    fun isViewingRadar(conversationID: String): Boolean =
        appInForeground && openRadar == conversationID

    @Synchronized
    fun onPrivateMessageArrived(peerID: String) {
        if (isViewing(peerID)) return
        _unreadDms.value = _unreadDms.value + (peerID to ((_unreadDms.value[peerID] ?: 0) + 1))
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
    }

    @Synchronized
    fun openDm(peerID: String) {
        openDmPeer = peerID
        _unreadDms.value = _unreadDms.value - peerID
    }

    @Synchronized
    fun closeDm() {
        openDmPeer = null
    }

    /** Drops what is counted for a group that is gone. */
    @Synchronized
    fun forget(peerID: String) {
        _unreadDms.value = _unreadDms.value - peerID
    }

    fun unreadCount(peerID: String): Int = _unreadDms.value[peerID] ?: 0
}
