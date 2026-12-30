package com.bitchat.android.service.notifications

import com.bitchat.android.conversations.ContactDirectory

/** What is on screen, as far as one [NotificationManager] was told, and so needs no notification. */
internal class ScreenFocus {
    @Volatile
    var isAppInBackground = false

    @Volatile
    var currentPrivateChatPeer: String? = null

    @Volatile
    var currentGeohash: String? = null

    @Volatile
    var isPlaceFeedVisible = false

    @Volatile
    var isPublicTimelineVisible = true

    /** Takes over the state of the whole process. */
    fun syncFromApp() {
        isAppInBackground = NotificationFocusState.isAppInBackground()
        currentPrivateChatPeer = NotificationFocusState.currentPrivateChatPeer()
            ?.let(ContactDirectory::canonicalConversationId)
        currentGeohash = NotificationFocusState.currentGeohash
        isPlaceFeedVisible = NotificationFocusState.isPlaceFeedVisible
        isPublicTimelineVisible = NotificationFocusState.isPublicTimelineVisible
    }
}
