package com.bitchat.android.service.notifications

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.conversations.AppStateStore
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Process-wide UI focus snapshot shared between Activity-scoped screens and process-owned
 * background processors (groups, Nostr DMs, geohash channels, Place Feed) so notifications are
 * never raised for a surface the user is actively viewing.
 */
object NotificationFocusState {
    private val startedActivities =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()))

    @Volatile
    private var hasTrackedActivityLifecycle: Boolean = false

    @Volatile
    var currentGeohash: String? = null

    @Volatile
    var isPlaceFeedVisible: Boolean = false

    @Volatile
    var isPublicTimelineVisible: Boolean = true

    /** The group whose Crew Radar is on screen, or null when none is. */
    @Volatile
    var visibleCrewRadar: String? = null

    fun onActivityStarted(activityToken: Any) {
        hasTrackedActivityLifecycle = true
        startedActivities.add(activityToken)
    }

    fun onActivityStopped(activityToken: Any) {
        hasTrackedActivityLifecycle = true
        startedActivities.remove(activityToken)
    }

    fun isAppInBackground(): Boolean {
        if (hasTrackedActivityLifecycle) {
            return startedActivities.isEmpty()
        }
        return runCatching {
            !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }.getOrDefault(false)
    }

    fun currentPrivateChatPeer(): String? = AppStateStore.visiblePrivateChatPeer.value

    fun reset() {
        startedActivities.clear()
        hasTrackedActivityLifecycle = false
        currentGeohash = null
        isPlaceFeedVisible = false
        isPublicTimelineVisible = true
        visibleCrewRadar = null
    }
}
