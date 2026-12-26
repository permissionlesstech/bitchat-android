package com.bitchat.android.service.notifications

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.conversations.AppStateStore

/**
 * Process-wide UI focus snapshot shared between Activity-scoped screens and process-owned
 * background processors (groups, Nostr DMs, geohash channels, Place Feed) so notifications are
 * never raised for a surface the user is actively viewing.
 */
object NotificationFocusState {
    @Volatile
    var currentGeohash: String? = null

    @Volatile
    var isPlaceFeedVisible: Boolean = false

    /** The group whose Crew Radar is on screen, or null when none is. */
    @Volatile
    var visibleCrewRadar: String? = null

    fun isAppInBackground(): Boolean = runCatching {
        !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }.getOrDefault(false)

    fun currentPrivateChatPeer(): String? = AppStateStore.selectedPrivateChatPeer.value

    fun reset() {
        currentGeohash = null
        isPlaceFeedVisible = false
        visibleCrewRadar = null
    }
}
