package com.bitchat.android.service.notifications

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.groups.crew.CrewCheckInPayload
import com.bitchat.android.services.ConversationListPreferences
import java.util.Collections
import java.util.WeakHashMap

/**
 * Enhanced notification manager for direct messages and geohash chats with production-ready features:
 * - Notification grouping per sender/geohash
 * - Click handling to open specific DM or geohash chat
 * - App background state awareness
 * - Support for mention notifications in geohash chats
 * - Support for first message notifications in geohash chats
 * - Proper notification management and cleanup
 */
class NotificationManager(
  private val context: Context,
  private val notificationManager: NotificationManagerCompat,
  isConversationMuted: (String) -> Boolean = { conversationID ->
      ConversationListPreferences.getInstance(context.applicationContext).isMuted(conversationID)
  },
  resolveString: (Int, Array<out Any>) -> String = { resId, args ->
      if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
  },
  resolveShortcutIcon: () -> IconCompat = {
      IconCompat.createWithResource(context, R.mipmap.ic_launcher)
  }
) {

    companion object {
        private const val TAG = "NotificationManager"

        // Intent extras for notification handling
        const val EXTRA_OPEN_PRIVATE_CHAT = NotificationContract.EXTRA_OPEN_PRIVATE_CHAT
        const val EXTRA_OPEN_GEOHASH_CHAT = NotificationContract.EXTRA_OPEN_GEOHASH_CHAT
        const val EXTRA_OPEN_CREW_RADAR = NotificationContract.EXTRA_OPEN_CREW_RADAR
        const val EXTRA_OPEN_PLACE_FEED = NotificationContract.EXTRA_OPEN_PLACE_FEED
        const val EXTRA_PEER_ID = NotificationContract.EXTRA_PEER_ID
        const val EXTRA_SENDER_NICKNAME = NotificationContract.EXTRA_SENDER_NICKNAME
        const val EXTRA_GEOHASH = NotificationContract.EXTRA_GEOHASH
        const val ACTION_REPLY_TO_CONVERSATION = NotificationContract.ACTION_REPLY_TO_CONVERSATION
        const val ACTION_MARK_CONVERSATION_READ = NotificationContract.ACTION_MARK_CONVERSATION_READ
        const val KEY_TEXT_REPLY = NotificationContract.KEY_TEXT_REPLY

        /**
         * A new manager that posts to the system. Each part of the app that notifies keeps one of
         * its own, as a manager remembers what it posted and which screen it was told is open.
         */
        fun create(context: Context): NotificationManager =
            NotificationManager(context, NotificationManagerCompat.from(context))

        /** The radar of [conversationID] is on screen: it shows every check-in by itself. */
        fun onCrewRadarShown(context: Context, conversationID: String) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            NotificationFocusState.visibleCrewRadar = canonicalID
            CrewCheckInNotifier.cancelAll(NotificationManagerCompat.from(context), canonicalID)
        }

        fun onCrewRadarHidden(conversationID: String) {
            // The radar of another group may have come up in the meantime.
            if (NotificationFocusState.visibleCrewRadar == ContactDirectory.canonicalConversationId(conversationID)) {
                NotificationFocusState.visibleCrewRadar = null
            }
        }

        private val liveManagers: MutableSet<NotificationManager> =
            Collections.newSetFromMap(WeakHashMap<NotificationManager, Boolean>())

        /**
         * Synchronizes notification action receivers with every manager instance in this process.
         * Without this, an old in-memory MessagingStyle history could reappear on the next DM.
         */
        fun acknowledgeConversation(context: Context, conversationID: String) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            val managers = synchronized(liveManagers) { liveManagers.toList() }
            if (managers.isEmpty()) {
                cancelConversation(NotificationManagerCompat.from(context), canonicalID)
            } else {
                managers.forEach { it.clearNotificationsForSenderLocal(canonicalID) }
                reconcileDmSummary(managers)
            }
        }

        /** Every notification about [canonicalID], whatever posted it. */
        private fun cancelConversation(compat: NotificationManagerCompat, canonicalID: String) {
            compat.cancel(canonicalID.hashCode())
            compat.cancel(NotificationContract.groupInviteNotificationId(canonicalID))
            compat.cancel(NotificationContract.groupAdminNotificationId(canonicalID))
            compat.cancel(NotificationContract.groupRemovedNotificationId(canonicalID))
            compat.cancel(NotificationContract.favoriteNotificationId(canonicalID))
            CrewCheckInNotifier.cancelAll(compat, canonicalID)
        }

        /**
         * Turns the notification of a conversation into one that says [reply] was not sent. It has
         * to be the same one: Android keeps a notification that was replied to, with the reply in
         * it as if it had been sent. It lets go only for an update, and not if we cancel first.
         */
        fun showReplyNotSent(
            context: Context,
            conversationID: String,
            nickname: String?,
            reply: String
        ) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            val managers = synchronized(liveManagers) { liveManagers.toList() }
            managers.forEach { it.unread.pendingNotifications.remove(canonicalID) }
            reconcileDmSummary(managers)
            val manager = managers.firstOrNull() ?: create(context.applicationContext)
            manager.conversations.showReplyNotSent(canonicalID, nickname, reply)
        }

        private fun reconcileDmSummary(managers: List<NotificationManager>) {
            val summaryOwner = managers.firstOrNull { it.unread.pendingNotifications.size > 1 }
            if (summaryOwner != null) {
                summaryOwner.unread.showSummaryNotification()
            } else {
                managers.firstOrNull()?.notificationManager?.cancel(NotificationContract.SUMMARY_NOTIFICATION_ID)
            }
        }

        private fun reconcileGeohashSummary(managers: List<NotificationManager>) {
            val summaryOwner = managers.firstOrNull { it.geohashes.pendingGeohashNotifications.size > 1 }
            if (summaryOwner != null) {
                summaryOwner.geohashes.showGeohashSummaryNotification()
            } else {
                managers.firstOrNull()?.notificationManager?.cancel(NotificationContract.GEOHASH_SUMMARY_NOTIFICATION_ID)
            }
        }

        /**
         * Clears in-memory notification histories and posted notifications across every
         * [NotificationManager] instance in this process (for example on panic wipe).
         */
        fun clearAllLiveManagers(
            context: Context,
            removeConversationShortcuts: Boolean = false
        ) {
            val managers = synchronized(liveManagers) { liveManagers.toList() }
            managers.forEach {
                it.clearAllNotificationsLocal(removeConversationShortcuts = false)
            }
            NotificationManagerCompat.from(context).cancelAll()
            if (removeConversationShortcuts) {
                ConversationShortcuts.removeAll(context)
            }
            NotificationFocusState.reset()
        }
    }

    private val text = NotificationText(resolveString)
    private val poster = NotificationPoster(context, notificationManager)
    private val focus = ScreenFocus()
    private val shortcuts = ConversationShortcuts(context, resolveShortcutIcon)
    private val unread = MessageNotificationGroup(context, poster, text)
    private val conversations =
        ConversationNotifier(context, poster, text, focus, unread, shortcuts, isConversationMuted)
    private val meshMentions = MeshMentionNotifier(context, poster, text, focus, unread)
    private val geohashes = GeohashNotifier(context, poster, text, focus)
    private val groups = GroupNotifier(context, poster, text, focus, isConversationMuted)
    private val crewCheckIns = CrewCheckInNotifier(context, poster, text, focus, isConversationMuted)
    private val contacts = ContactNotifier(context, poster, text, focus, isConversationMuted)
    private val placeFeed = PlaceFeedNotifier(context, poster, text, focus)

    init {
        synchronized(liveManagers) { liveManagers.add(this) }
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        listOf(
            AppNotificationChannel.DirectMessages,
            AppNotificationChannel.Geohash,
            AppNotificationChannel.CrewCheckIns,
            AppNotificationChannel.PlaceFeed,
        ).forEach { channel -> channel.create(context) { text(it) } }
    }

    /**
     * Update app background state - notifications should only be shown when app is backgrounded
     */
    fun setAppBackgroundState(inBackground: Boolean) {
        focus.isAppInBackground = inBackground
        Log.d(TAG, "App background state changed: $inBackground")
    }

    /**
     * Update current private chat peer - affects notification logic
     */
    fun setCurrentPrivateChatPeer(peerID: String?) {
        focus.currentPrivateChatPeer = peerID?.let { ContactDirectory.canonicalConversationId(it) }
        Log.d(TAG, "Current private chat peer changed: ${focus.currentPrivateChatPeer}")
    }

    /**
     * Update current geohash - affects notification logic for geohash chats
     */
    fun setCurrentGeohash(geohash: String?) {
        focus.currentGeohash = geohash
        NotificationFocusState.currentGeohash = geohash
        Log.d(TAG, "Current geohash changed")
    }

    fun setPlaceFeedVisible(visible: Boolean) {
        focus.isPlaceFeedVisible = visible
        NotificationFocusState.isPlaceFeedVisible = visible
    }

    fun setPublicTimelineVisible(visible: Boolean) {
        focus.isPublicTimelineVisible = visible
        NotificationFocusState.isPublicTimelineVisible = visible
    }

    /**
     * Synchronizes this manager instance with process-wide UI focus state before posting from a
     * background or service-owned runtime.
     */
    fun syncFocusFromApp() = focus.syncFromApp()

    /**
     * Show a notification for a private message with proper grouping and state awareness
     */
    fun showPrivateMessageNotification(senderPeerID: String, senderNickname: String, messageContent: String) =
        conversations.showPrivateMessageNotification(senderPeerID, senderNickname, messageContent)

    /**
     * Show a notification for a private group message with per-sender attribution.
     */
    fun showGroupMessageNotification(
        groupPeerID: String,
        groupName: String,
        senderNickname: String,
        messageContent: String
    ) = conversations.showGroupMessageNotification(groupPeerID, groupName, senderNickname, messageContent)

    /** Show a dedicated notification when the user is added to a private group. */
    fun showGroupInviteNotification(groupPeerID: String, groupName: String, notice: String) =
        groups.showGroupInviteNotification(groupPeerID, groupName, notice)

    /** Show a dedicated Crew Radar check-in notification (Safe, Moving, At meetup, Need help, SOS). */
    fun showCrewCheckInNotification(
        groupPeerID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) = crewCheckIns.showCrewCheckInNotification(
        groupPeerID,
        groupName,
        senderNickname,
        senderFingerprint,
        checkIn,
        hasLocation
    )

    /** Show a notification when the user is removed from a private group. */
    fun showGroupRemovedNotification(groupPeerID: String, groupName: String) =
        groups.showGroupRemovedNotification(groupPeerID, groupName)

    /** Show a notification when the user's admin status in a private group changes. */
    fun showGroupAdminChangedNotification(groupPeerID: String, groupName: String, isNowAdmin: Boolean) =
        groups.showGroupAdminChangedNotification(groupPeerID, groupName, isNowAdmin)

    /** Show a notification when another peer adds us as a favorite. */
    fun showFavoriteNotification(conversationID: String, senderNickname: String, isMutual: Boolean) =
        contacts.showFavoriteNotification(conversationID, senderNickname, isMutual)

    /** Show a notification for a live reply or reaction to one of the user's Place Feed posts. */
    fun showPlaceFeedNotification(
        placeLabel: String,
        senderNickname: String,
        body: String,
        isReaction: Boolean,
        reactionText: String? = null
    ) = placeFeed.showPlaceFeedNotification(placeLabel, senderNickname, body, isReaction, reactionText)

    fun clearPlaceFeedNotifications() = placeFeed.clear()

    fun showVerificationNotification(title: String, body: String, peerID: String? = null) =
        contacts.showVerificationNotification(title, body, peerID)

    /**
     * Clear notifications for a specific sender (e.g., when user opens their chat) across every
     * live [NotificationManager] instance in this process so background-owned instances do not
     * resurrect read history on the next arrival.
     */
    fun clearNotificationsForSender(senderPeerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(senderPeerID)
        val managers = synchronized(liveManagers) { liveManagers.toList() }
        val targets = if (this in managers) managers else managers + this
        targets.forEach { it.clearNotificationsForSenderLocal(conversationID) }
        reconcileDmSummary(targets)
    }

    private fun clearNotificationsForSenderLocal(conversationID: String) {
        conversations.clear(conversationID)
        cancelConversation(notificationManager, conversationID)

        Log.d(TAG, "Cleared notifications for conversation: $conversationID")
    }

    fun removeConversationShortcut(conversationID: String) = shortcuts.remove(conversationID)

    /**
     * Show a notification for a geohash message with mention, reply, or first message
     */
    fun showGeohashNotification(
        geohash: String,
        senderNickname: String,
        messageContent: String,
        isMention: Boolean = false,
        isFirstMessage: Boolean = false,
        locationName: String? = null,
        isReply: Boolean = false
    ) = geohashes.showGeohashNotification(
        geohash,
        senderNickname,
        messageContent,
        isMention,
        isFirstMessage,
        locationName,
        isReply
    )

    /**
     * Clear notifications for a specific geohash (e.g., when user opens that chat) across every
     * live [NotificationManager] instance in this process.
     */
    fun clearNotificationsForGeohash(geohash: String) {
        val managers = synchronized(liveManagers) { liveManagers.toList() }
        val targets = if (this in managers) managers else managers + this
        targets.forEach { it.geohashes.clear(geohash) }
        reconcileGeohashSummary(targets)
    }

    /**
     * Show a notification for a mesh mention (`@username`) or quoted reply to one of our messages.
     */
    fun showMeshMentionNotification(
        senderNickname: String,
        messageContent: String,
        senderPeerID: String? = null,
        isReply: Boolean = false
    ) = meshMentions.showMeshMentionNotification(senderNickname, messageContent, senderPeerID, isReply)

    /**
     * Clear mesh mention notifications (when user opens mesh chat) across every live instance.
     */
    fun clearMeshMentionNotifications() {
        val managers = synchronized(liveManagers) { liveManagers.toList() }
        val targets = if (this in managers) managers else managers + this
        targets.forEach { it.meshMentions.clear() }
        reconcileDmSummary(targets)
    }

    /**
     * Clear all pending notifications across every live instance.
     */
    fun clearAllNotifications(removeConversationShortcuts: Boolean = false) {
        clearAllNotificationsLocal(removeConversationShortcuts)
        val others = synchronized(liveManagers) { liveManagers.filter { it !== this } }
        others.forEach { it.clearAllNotificationsLocal(removeConversationShortcuts = false) }
        NotificationFocusState.reset()
    }

    private fun clearAllNotificationsLocal(removeConversationShortcuts: Boolean) {
        unread.pendingNotifications.clear()
        notificationManager.cancelAll()
        geohashes.pendingGeohashNotifications.clear()
        if (removeConversationShortcuts) {
            ConversationShortcuts.removeAll(context)
        }
        Log.d(TAG, "Cleared all notifications")
    }

    /**
     * Get pending notification count for UI badging
     */
    fun getPendingNotificationCount(): Int {
        return unread.pendingNotifications.values.sumOf { it.size } +
               geohashes.pendingGeohashNotifications.values.sumOf { it.size }
    }

    /**
     * Get app background state for reactive read receipts
     */
    fun getAppBackgroundState(): Boolean {
        return focus.isAppInBackground
    }

    /**
     * Get current private chat peer for reactive read receipts
     */
    fun getCurrentPrivateChatPeer(): String? {
        return focus.currentPrivateChatPeer
    }

    /**
     * Get pending notifications for debugging
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("Notification Manager Debug Info:")
            appendLine("App in background: ${focus.isAppInBackground}")
            appendLine("Current private chat peer: ${focus.currentPrivateChatPeer}")
            appendLine("Current geohash: ${focus.currentGeohash}")
            appendLine("Pending DM notifications: ${unread.pendingNotifications.size} senders")
            unread.pendingNotifications.forEach { (peerID, notifications) ->
                appendLine("  $peerID: ${notifications.size} messages")
            }
            appendLine("Pending geohash notifications: ${geohashes.pendingGeohashNotifications.size} geohashes")
            geohashes.pendingGeohashNotifications.forEach { (geohash, notifications) ->
                val mentions = notifications.count { it.isMention }
                val firstMessages = notifications.count { it.isFirstMessage }
                appendLine("  #$geohash: ${notifications.size} messages ($mentions mentions, $firstMessages first messages)")
            }
        }
    }
}
