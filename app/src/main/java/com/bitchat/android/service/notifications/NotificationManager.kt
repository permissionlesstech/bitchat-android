package com.bitchat.android.service.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.content.LocusIdCompat
import androidx.core.graphics.drawable.IconCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.service.ConversationNotificationReceiver
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationListPreferences
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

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
  private val isConversationMuted: (String) -> Boolean = { conversationID ->
      ConversationListPreferences.getInstance(context.applicationContext)
          .isMuted(conversationID, includeDeferredLegacyGeohash = true)
  },
  private val resolveString: (Int, Array<out Any>) -> String = { resId, args ->
      if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
  },
  private val resolveShortcutIcon: () -> IconCompat = {
      IconCompat.createWithResource(context, R.mipmap.ic_launcher)
  }
) {

    companion object {
        private const val TAG = "NotificationManager"
        private val CHANNEL_ID = AppNotificationChannel.DirectMessages.id
        private val GEOHASH_CHANNEL_ID = AppNotificationChannel.Geohash.id
        internal val CREW_CHECK_IN_CHANNEL_ID = AppNotificationChannel.CrewCheckIns.id
        internal val PLACE_FEED_CHANNEL_ID = AppNotificationChannel.PlaceFeed.id
        private const val GROUP_KEY_DM = "bitchat_dm_group"
        private const val GROUP_KEY_GEOHASH = "bitchat_geohash_group"
        private const val NOTIFICATION_REQUEST_CODE = 1000
        private const val GEOHASH_NOTIFICATION_REQUEST_CODE = 2000
        private const val GROUP_INVITE_NOTIFICATION_REQUEST_CODE = 5000
        private const val CREW_CHECK_IN_NOTIFICATION_REQUEST_CODE = 6000
        private const val GROUP_EVENT_NOTIFICATION_REQUEST_CODE = 8000
        private const val FAVORITE_NOTIFICATION_REQUEST_CODE = 9000
        private const val PLACE_FEED_NOTIFICATION_REQUEST_CODE = 9500
        private const val REPLY_NOT_SENT_NOTIFICATION_REQUEST_CODE = 9700
        private const val SUMMARY_NOTIFICATION_ID = 999
        private const val GEOHASH_SUMMARY_NOTIFICATION_ID = 998
        internal const val PLACE_FEED_NOTIFICATION_ID = 4001
        private const val MAX_MESSAGES_IN_NOTIFICATION = 25
        private const val MAX_SHORTCUT_LABEL_CHARS = 40

        // Intent extras for notification handling
        const val EXTRA_OPEN_PRIVATE_CHAT = "open_private_chat"
        const val EXTRA_OPEN_GEOHASH_CHAT = "open_geohash_chat"
        const val EXTRA_OPEN_CREW_RADAR = "open_crew_radar"
        const val EXTRA_OPEN_PLACE_FEED = "open_place_feed"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_SENDER_NICKNAME = "sender_nickname"
        const val EXTRA_GEOHASH = "geohash"
        const val ACTION_REPLY_TO_CONVERSATION =
            "com.bitchat.android.action.REPLY_TO_CONVERSATION"
        const val ACTION_MARK_CONVERSATION_READ =
            "com.bitchat.android.action.MARK_CONVERSATION_READ"
        const val KEY_TEXT_REPLY = "conversation_reply_text"

        internal fun groupInviteNotificationId(conversationID: String): Int =
            "group_invite:$conversationID".hashCode()

        internal fun groupAdminNotificationId(conversationID: String): Int =
            "group_admin:$conversationID".hashCode()

        internal fun groupRemovedNotificationId(conversationID: String): Int =
            "group_removed:$conversationID".hashCode()

        internal fun favoriteNotificationId(conversationID: String): Int =
            "favorite:$conversationID".hashCode()

        private fun conversationShortcutID(conversationID: String): String =
            "dm_" + java.util.UUID.nameUUIDFromBytes(
                conversationID.lowercase().toByteArray(Charsets.UTF_8)
            ).toString()

        /**
         * Cancels pre-upgrade notifications and OS shortcuts keyed by [rawID] directly without
         * canonicalizing through [ContactDirectory], so retiring a legacy `nostr_<16hex>` geohash
         * alias removes the old shortcut/notification instead of touching the re-keyed conversation.
         */
        fun retireLegacyConversationNotification(context: Context, rawID: String) {
            val trimmed = rawID.trim()
            if (trimmed.isEmpty()) return
            val appContext = context.applicationContext
            val lowercase = trimmed.lowercase()
            val manager = NotificationManagerCompat.from(appContext)
            manager.cancel(trimmed.hashCode())
            if (lowercase != trimmed) {
                manager.cancel(lowercase.hashCode())
            }
            val shortcutIDs = listOf(conversationShortcutID(trimmed))
            ShortcutManagerCompat.removeDynamicShortcuts(appContext, shortcutIDs)
            ShortcutManagerCompat.removeLongLivedShortcuts(appContext, shortcutIDs)
        }

        /** Shared by the check-ins of a group, so that they can be found and cleared together. */
        internal fun crewCheckInNotificationTag(conversationID: String): String =
            "crew_checkin:${conversationID.hashCode()}"

        /** One for each member, so that a check-in replaces only what the same member sent before. */
        internal fun crewCheckInNotificationId(memberFingerprint: String): Int =
            memberFingerprint.lowercase().hashCode()

        private fun cancelCrewCheckIns(compat: NotificationManagerCompat, conversationID: String) {
            if (!GroupIds.isGroup(conversationID)) return
            val tag = crewCheckInNotificationTag(conversationID)
            compat.activeNotifications.filter { it.tag == tag }.forEach { compat.cancel(tag, it.id) }
        }

        /** The radar of [conversationID] is on screen: it shows every check-in by itself. */
        fun onCrewRadarShown(context: Context, conversationID: String) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            NotificationFocusState.visibleCrewRadar = canonicalID
            cancelCrewCheckIns(NotificationManagerCompat.from(context), canonicalID)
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
                val compat = NotificationManagerCompat.from(context)
                compat.cancel(canonicalID.hashCode())
                compat.cancel(groupInviteNotificationId(canonicalID))
                compat.cancel(groupAdminNotificationId(canonicalID))
                compat.cancel(groupRemovedNotificationId(canonicalID))
                compat.cancel(favoriteNotificationId(canonicalID))
                cancelCrewCheckIns(compat, canonicalID)
            } else {
                managers.forEach { it.clearNotificationsForSenderLocal(canonicalID) }
                reconcileDmSummary(managers)
            }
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
            managers.forEach { it.pendingNotifications.remove(canonicalID) }
            reconcileDmSummary(managers)
            val manager = managers.firstOrNull()
                ?: NotificationManager(context.applicationContext, NotificationManagerCompat.from(context))
            manager.showReplyNotSent(canonicalID, nickname, reply)
        }

        private fun reconcileDmSummary(managers: List<NotificationManager>) {
            val summaryOwner = managers.firstOrNull { it.pendingNotifications.size > 1 }
            if (summaryOwner != null) {
                summaryOwner.showSummaryNotification()
            } else {
                managers.firstOrNull()?.notificationManager?.cancel(SUMMARY_NOTIFICATION_ID)
            }
        }

        private fun reconcileGeohashSummary(managers: List<NotificationManager>) {
            val summaryOwner = managers.firstOrNull { it.pendingGeohashNotifications.size > 1 }
            if (summaryOwner != null) {
                summaryOwner.showGeohashSummaryNotification()
            } else {
                managers.firstOrNull()?.notificationManager?.cancel(GEOHASH_SUMMARY_NOTIFICATION_ID)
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
                val shortcutIDs = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
                ShortcutManagerCompat.removeAllDynamicShortcuts(context)
                if (shortcutIDs.isNotEmpty()) {
                    ShortcutManagerCompat.removeLongLivedShortcuts(context, shortcutIDs)
                }
            }
            NotificationFocusState.reset()
        }
    }

    // Track pending notifications per sender to enable grouping
    private val pendingNotifications = ConcurrentHashMap<String, MutableList<PendingNotification>>()
    private val pendingGeohashNotifications = ConcurrentHashMap<String, MutableList<GeohashNotification>>()

    // Track app background state
    @Volatile
    private var isAppInBackground = false
    
    // Track current view state
    @Volatile
    private var currentPrivateChatPeer: String? = null

    @Volatile
    private var currentGeohash: String? = null

    @Volatile
    private var isPlaceFeedVisible = false

    @Volatile
    private var isPublicTimelineVisible = true

    data class PendingNotification(
        val senderPeerID: String,
        val senderNickname: String,
        val messageContent: String,
        val timestamp: Long,
        val isReply: Boolean = false,
        val groupName: String? = null
    )

    data class GeohashNotification(
        val geohash: String,
        val senderNickname: String,
        val messageContent: String,
        val timestamp: Long,
        val isMention: Boolean,
        val isFirstMessage: Boolean,
        val locationName: String? = null,
        val isReply: Boolean = false
    )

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

    private fun text(resId: Int, vararg args: Any): String = resolveString(resId, args)

    /**
     * Update app background state - notifications should only be shown when app is backgrounded
     */
    fun setAppBackgroundState(inBackground: Boolean) {
        isAppInBackground = inBackground
        Log.d(TAG, "App background state changed: $inBackground")
    }

    /**
     * Update current private chat peer - affects notification logic
     */
    fun setCurrentPrivateChatPeer(peerID: String?) {
        currentPrivateChatPeer = peerID?.let { ContactDirectory.canonicalConversationId(it) }
        Log.d(TAG, "Current private chat peer changed: ${ContactIdentityResolver.redactForLog(currentPrivateChatPeer)}")
    }

    /**
     * Update current geohash - affects notification logic for geohash chats
     */
    fun setCurrentGeohash(geohash: String?) {
        currentGeohash = geohash
        NotificationFocusState.currentGeohash = geohash
        Log.d(TAG, "Current geohash changed")
    }

    fun setPlaceFeedVisible(visible: Boolean) {
        isPlaceFeedVisible = visible
        NotificationFocusState.isPlaceFeedVisible = visible
    }

    fun setPublicTimelineVisible(visible: Boolean) {
        isPublicTimelineVisible = visible
        NotificationFocusState.isPublicTimelineVisible = visible
    }

    /**
     * Synchronizes this manager instance with process-wide UI focus state before posting from a
     * background or service-owned runtime.
     */
    fun syncFocusFromApp() {
        isAppInBackground = NotificationFocusState.isAppInBackground()
        currentPrivateChatPeer = NotificationFocusState.currentPrivateChatPeer()
            ?.let(ContactDirectory::canonicalConversationId)
        currentGeohash = NotificationFocusState.currentGeohash
        isPlaceFeedVisible = NotificationFocusState.isPlaceFeedVisible
        isPublicTimelineVisible = NotificationFocusState.isPublicTimelineVisible
    }

    /**
     * Show a notification for a private message with proper grouping and state awareness
     */
    fun showPrivateMessageNotification(senderPeerID: String, senderNickname: String, messageContent: String) {
        enqueueConversationNotification(
            senderPeerID = senderPeerID,
            senderNickname = senderNickname,
            messageContent = messageContent,
            groupName = null
        )
    }

    /**
     * Show a notification for a private group message with per-sender attribution.
     */
    fun showGroupMessageNotification(
        groupPeerID: String,
        groupName: String,
        senderNickname: String,
        messageContent: String
    ) {
        enqueueConversationNotification(
            senderPeerID = groupPeerID,
            senderNickname = senderNickname,
            messageContent = messageContent,
            groupName = PeerNickname.clean(groupName) ?: text(R.string.unknown)
        )
    }

    private fun enqueueConversationNotification(
        senderPeerID: String,
        senderNickname: String,
        messageContent: String,
        groupName: String?
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(senderPeerID)
        if (isConversationMuted(conversationID)) {
            Log.d(TAG, "Skipping muted conversation notification")
            return
        }
        // Only show notifications if app is in background OR user is not viewing this specific chat
        val shouldNotify = isAppInBackground ||
            (!isAppInBackground && currentPrivateChatPeer != conversationID)
        
        if (!shouldNotify) {
            Log.d(TAG, "Skipping notification - app in foreground and viewing chat with $senderNickname")
            return
        }

        val isGroup = GroupIds.isGroup(conversationID)
        val displaySender = if (isGroup) {
            PeerNickname.clean(senderNickname) ?: text(R.string.unknown)
        } else {
            resolvePrivateMessageSender(senderPeerID, conversationID, senderNickname)
        }

        Log.d(TAG, "Showing notification for message from $displaySender")

        val notification = PendingNotification(
            senderPeerID = conversationID,
            senderNickname = displaySender,
            messageContent = messageContent,
            timestamp = System.currentTimeMillis(),
            groupName = if (isGroup) groupName else null
        )

        // Add to pending notifications for this sender
        pendingNotifications.computeIfAbsent(conversationID) { mutableListOf() }.add(notification)

        // Create or update notification for this sender
        showNotificationForSender(conversationID)
        
        // Update summary notification if we have multiple senders
        if (pendingNotifications.size > 1) {
            showSummaryNotification()
        }
    }

    private fun showNotificationForSender(senderPeerID: String) {
        val notifications = pendingNotifications[senderPeerID] ?: return
        if (notifications.isEmpty()) return

        val latestNotification = notifications.last()
        val messageCount = notifications.size
        val isGroup = GroupIds.isGroup(senderPeerID)
        val groupName = if (isGroup) latestNotification.groupName else null
        val conversationTitle = groupName ?: latestNotification.senderNickname

        // Create intent to open the specific private chat
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_PEER_ID, senderPeerID)
            putExtra(EXTRA_SENDER_NICKNAME, conversationTitle)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_REQUEST_CODE + senderPeerID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val isGeohashDm = com.bitchat.android.nostr.GeohashConversationRegistry.get(senderPeerID) != null
        val shortcutID = conversationShortcutID(senderPeerID)
        // Create person for better notification styling. Geohash DMs use throwaway location
        // identities, so keep their Person key hashed and omit long-lived OS ShortcutManager entries.
        val person = Person.Builder()
            .setName(conversationTitle)
            .setKey(if (isGeohashDm) shortcutID else senderPeerID)
            .build()
        if (!isGeohashDm) {
            publishConversationShortcut(
                shortcutID = shortcutID,
                shortLabel = truncateShortcutLabel(conversationTitle),
                person = person,
                contentIntent = intent
            )
        }

        // Build notification content
        val contentText = if (messageCount == 1) {
            latestNotification.messageContent
        } else {
            "${latestNotification.messageContent} (+${messageCount - 1} more)"
        }

        val contentTitle = if (messageCount == 1) {
            conversationTitle
        } else {
            "$conversationTitle ($messageCount messages)"
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addPerson(person)
            .apply {
                if (!isGeohashDm) {
                    setShortcutId(shortcutID)
                    setLocusId(LocusIdCompat(shortcutID))
                }
            }
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setShowWhen(true)
            .setWhen(latestNotification.timestamp)

        val markReadIntent = Intent(context, ConversationNotificationReceiver::class.java).apply {
            action = ACTION_MARK_CONVERSATION_READ
            putExtra(EXTRA_PEER_ID, senderPeerID)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_REQUEST_CODE + senderPeerID.hashCode() + 1,
            markReadIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        builder
            .addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_notification,
                    text(R.string.notification_mark_read),
                    markReadPendingIntent
                ).build()
            )
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(text(R.string.notification_private_message))
                    .setContentText(text(R.string.notification_content_hidden))
                    .build()
            )

        // The reply action sends a direct message. A private group has no single recipient, so it
        // is opened in the app to reply.
        if (!isGroup) {
            val replyIntent = Intent(context, ConversationNotificationReceiver::class.java).apply {
                action = ACTION_REPLY_TO_CONVERSATION
                putExtra(EXTRA_PEER_ID, senderPeerID)
                putExtra(EXTRA_SENDER_NICKNAME, latestNotification.senderNickname)
            }
            val replyPendingIntent = PendingIntent.getBroadcast(
                context,
                NOTIFICATION_REQUEST_CODE + senderPeerID.hashCode() + 2,
                replyIntent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
                .setLabel(text(R.string.notification_reply))
                .build()
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_notification,
                    text(R.string.notification_reply),
                    replyPendingIntent
                )
                    .addRemoteInput(remoteInput)
                    .setAllowGeneratedReplies(true)
                    .build()
            )
        }

        // Add to notification group if we have multiple senders
        if (pendingNotifications.size > 1) {
            builder.setGroup(GROUP_KEY_DM)
        }

        val self = Person.Builder()
            .setName(text(R.string.you))
            .setKey("bitchat-self")
            .build()
        val messagingStyle = NotificationCompat.MessagingStyle(self)
            .setGroupConversation(isGroup)
        if (groupName != null) {
            messagingStyle.setConversationTitle(groupName)
        }
        notifications.takeLast(MAX_MESSAGES_IN_NOTIFICATION).forEach { notification ->
            val messagePerson = if (isGroup) {
                Person.Builder().setName(notification.senderNickname).build()
            } else {
                person
            }
            messagingStyle.addMessage(
                notification.messageContent,
                notification.timestamp,
                messagePerson
            )
        }
        builder.setStyle(messagingStyle)

        // Use sender peer ID hash as notification ID to group messages from same sender
        val notificationId = senderPeerID.hashCode()
        notifySafely(notificationId, builder.build())

        Log.d(TAG, "Displayed notification for $contentTitle with ID $notificationId")
    }

    /** Opens the chat, where the reply waits to be sent again. */
    private fun showReplyNotSent(conversationID: String, nickname: String?, reply: String) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_PEER_ID, conversationID)
            putExtra(EXTRA_SENDER_NICKNAME, nickname)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            REPLY_NOT_SENT_NOTIFICATION_REQUEST_CODE + conversationID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val name = PeerNickname.clean(nickname) ?: text(R.string.unknown)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_reply_not_sent_title, name))
            .setContentText(reply)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reply))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(text(R.string.group_message_not_delivered))
                    .setContentText(text(R.string.notification_content_hidden))
                    .build()
            )
            .build()
        notifySafely(conversationID.hashCode(), notification)
    }

    private fun resolvePrivateMessageSender(
        senderPeerID: String,
        conversationID: String,
        senderNickname: String
    ): String =
        PeerNickname.clean(senderNickname)
            ?: senderPeerID.trim().takeIf {
                it.isNotEmpty() &&
                    !ContactDirectory.isContactConversationID(it) &&
                    !ContactIdentityResolver.isGeohashDmConversationId(it) &&
                    !ContactIdentityResolver.isFullNostrAccountConversationId(it)
            }
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(conversationID)?.take(16)
            ?: text(R.string.unknown)

    private fun truncateShortcutLabel(label: String): String {
        if (label.length <= MAX_SHORTCUT_LABEL_CHARS) return label
        val end = if (Character.isHighSurrogate(label[MAX_SHORTCUT_LABEL_CHARS - 1])) {
            MAX_SHORTCUT_LABEL_CHARS - 1
        } else {
            MAX_SHORTCUT_LABEL_CHARS
        }
        return label.substring(0, end).trimEnd()
    }

    private fun publishConversationShortcut(
        shortcutID: String,
        shortLabel: String,
        person: Person,
        contentIntent: Intent
    ) {
        // Android rejects a shortcut it cannot accept, or any while the user is locked. The message
        // must be shown regardless.
        try {
            val shortcut = ShortcutInfoCompat.Builder(context, shortcutID)
                .setShortLabel(shortLabel)
                .setLongLived(true)
                .setPerson(person)
                .setLocusId(LocusIdCompat(shortcutID))
                .setIcon(resolveShortcutIcon())
                .setIntent(Intent(contentIntent).apply { action = Intent.ACTION_VIEW })
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Failed to publish conversation shortcut: ${error.message}")
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Failed to publish conversation shortcut: ${error.message}")
        }
    }

    /**
     * Show a dedicated notification when the user is added to a private group, matching BitChat
     * for iOS (`👥 Added to <group>`), with lock-screen redaction and deep link into the group.
     */
    fun showGroupInviteNotification(
        groupPeerID: String,
        groupName: String,
        notice: String
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(groupPeerID)
        if (isConversationMuted(conversationID)) {
            Log.d(TAG, "Skipping muted group invite notification")
            return
        }
        val shouldNotify = isAppInBackground || currentPrivateChatPeer != conversationID
        if (!shouldNotify) {
            Log.d(TAG, "Skipping group invite notification - viewing group")
            return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_PEER_ID, conversationID)
            putExtra(EXTRA_SENDER_NICKNAME, groupName)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            GROUP_INVITE_NOTIFICATION_REQUEST_CODE + conversationID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = text(R.string.notification_group_invite_title, groupName)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_invite_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(notice)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notice))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notificationManager.cancel(groupRemovedNotificationId(conversationID))
        val notificationId = groupInviteNotificationId(conversationID)
        notifySafely(notificationId, builder.build())
        Log.d(TAG, "Displayed group invite notification with ID $notificationId")
    }

    /**
     * Show a dedicated Crew Radar check-in notification (Safe, Moving, At meetup, Need help, SOS).
     * Tapping opens the group chat with its Crew Radar sheet ready to view.
     *
     * Each member has one notification per group, which always is about their latest check-in. One
     * that is not worth a notification still takes down the previous one, which no longer holds.
     */
    fun showCrewCheckInNotification(
        groupPeerID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(groupPeerID)
        val notificationTag = crewCheckInNotificationTag(conversationID)
        val notificationId = crewCheckInNotificationId(senderFingerprint)
        val isUrgent = checkIn.status.isUrgent
        val isRadarVisible = !isAppInBackground && NotificationFocusState.visibleCrewRadar == conversationID
        val isChatVisible = !isAppInBackground && currentPrivateChatPeer == conversationID
        // A call for help breaks through soft mute and an open chat, where it is easily missed
        // between messages. Only the radar itself makes it plain enough.
        val isSuppressed = isRadarVisible ||
            (!isUrgent && (isChatVisible || isConversationMuted(conversationID)))
        if (isSuppressed) {
            Log.d(TAG, "Skipping crew check-in notification - muted or viewing group")
            notificationManager.cancel(notificationTag, notificationId)
            return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_OPEN_CREW_RADAR, true)
            putExtra(EXTRA_PEER_ID, conversationID)
            putExtra(EXTRA_SENDER_NICKNAME, groupName)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            CREW_CHECK_IN_NOTIFICATION_REQUEST_CODE + conversationID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = when (checkIn.status) {
            CrewCheckInStatus.SOS ->
                text(R.string.notification_crew_checkin_title_sos, senderNickname, groupName)
            CrewCheckInStatus.NEED_HELP ->
                text(R.string.notification_crew_checkin_title_need_help, senderNickname, groupName)
            CrewCheckInStatus.SAFE,
            CrewCheckInStatus.MOVING,
            CrewCheckInStatus.AT_MEETUP ->
                text(
                    R.string.notification_crew_checkin_title,
                    senderNickname,
                    groupName
                )
        }
        val statusLabel = text(crewCheckInStatusLabelRes(checkIn.status))
        val bodyParts = buildList {
            add(statusLabel)
            if (hasLocation) {
                add(text(R.string.notification_crew_checkin_location_shared))
            }
            checkIn.batteryPercent?.let { percent ->
                add(text(R.string.crew_battery, percent))
            }
        }
        val body = bodyParts.joinToString(" · ")

        val redactedTitle = text(
            if (isUrgent) {
                R.string.notification_crew_checkin_urgent_redacted_title
            } else {
                R.string.notification_crew_checkin_redacted_title
            }
        )
        val publicVersion = NotificationCompat.Builder(context, CREW_CHECK_IN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(redactedTitle)
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CREW_CHECK_IN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(if (isUrgent) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (isUrgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(notificationId, builder.build(), notificationTag)
        Log.d(TAG, "Displayed crew check-in notification (urgent=$isUrgent)")
    }

    private fun crewCheckInStatusLabelRes(status: CrewCheckInStatus): Int = when (status) {
        CrewCheckInStatus.SAFE -> R.string.crew_status_safe
        CrewCheckInStatus.MOVING -> R.string.crew_status_moving
        CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
        CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
        CrewCheckInStatus.SOS -> R.string.crew_status_sos
    }

    /**
     * Show a notification when the user is removed from a private group.
     */
    fun showGroupRemovedNotification(groupPeerID: String, groupName: String) {
        val conversationID = ContactDirectory.canonicalConversationId(groupPeerID)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            GROUP_EVENT_NOTIFICATION_REQUEST_CODE + conversationID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = text(R.string.notification_group_removed_title, groupName)
        val body = text(R.string.notification_group_removed_body, groupName)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_update_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(groupRemovedNotificationId(conversationID), builder.build())
    }

    /**
     * Show a notification when the user's admin status in a private group changes.
     */
    fun showGroupAdminChangedNotification(
        groupPeerID: String,
        groupName: String,
        isNowAdmin: Boolean
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(groupPeerID)
        if (isConversationMuted(conversationID)) return
        val shouldNotify = isAppInBackground || currentPrivateChatPeer != conversationID
        if (!shouldNotify) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_PEER_ID, conversationID)
            putExtra(EXTRA_SENDER_NICKNAME, groupName)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            GROUP_EVENT_NOTIFICATION_REQUEST_CODE + conversationID.hashCode() + 1,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = text(
            if (isNowAdmin) R.string.notification_group_admin_promoted_title
            else R.string.notification_group_admin_demoted_title,
            groupName
        )
        val body = text(
            if (isNowAdmin) R.string.notification_group_admin_promoted_body
            else R.string.notification_group_admin_demoted_body
        )
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_update_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(groupAdminNotificationId(conversationID), builder.build())
    }

    /**
     * Show a notification when another peer adds us as a favorite.
     */
    fun showFavoriteNotification(
        conversationID: String,
        senderNickname: String,
        isMutual: Boolean
    ) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        if (isConversationMuted(canonicalID)) return
        val shouldNotify = isAppInBackground || currentPrivateChatPeer != canonicalID
        if (!shouldNotify) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
            putExtra(EXTRA_PEER_ID, canonicalID)
            putExtra(EXTRA_SENDER_NICKNAME, senderNickname)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            FAVORITE_NOTIFICATION_REQUEST_CODE + canonicalID.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = text(R.string.notification_favorite_title, senderNickname)
        val body = text(
            if (isMutual) R.string.notification_favorite_body_mutual
            else R.string.notification_favorite_body_one_way
        )
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_favorite_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(favoriteNotificationId(canonicalID), builder.build())
    }

    /**
     * Show a notification for a live reply or reaction to one of the user's Place Feed posts.
     * Suppressed whenever Place Feed is currently visible in the foreground.
     */
    fun showPlaceFeedNotification(
        placeLabel: String,
        senderNickname: String,
        body: String,
        isReaction: Boolean,
        reactionText: String? = null
    ) {
        val shouldNotify = isAppInBackground || !isPlaceFeedVisible
        if (!shouldNotify) {
            Log.d(TAG, "Skipping Place Feed notification while Place Feed is focused")
            return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PLACE_FEED, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            PLACE_FEED_NOTIFICATION_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = text(
            if (isReaction) R.string.notification_place_feed_reaction_title
            else R.string.notification_place_feed_reply_title,
            placeLabel
        )
        val contentText = if (isReaction && !reactionText.isNullOrBlank()) {
            text(R.string.notification_place_feed_reaction_body, senderNickname, reactionText)
        } else {
            "$senderNickname: ${MessageReplyCodec.bodyOf(body)}"
        }
        val publicVersion = NotificationCompat.Builder(context, PLACE_FEED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_place_feed_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, PLACE_FEED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(PLACE_FEED_NOTIFICATION_ID, builder.build())
    }

    fun clearPlaceFeedNotifications() {
        notificationManager.cancel(PLACE_FEED_NOTIFICATION_ID)
    }

    fun showVerificationNotification(title: String, body: String, peerID: String? = null) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (peerID != null) {
                putExtra(EXTRA_OPEN_PRIVATE_CHAT, true)
                putExtra(EXTRA_PEER_ID, peerID)
                putExtra(EXTRA_SENDER_NICKNAME, body)
            }
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        notifySafely(
            (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
            builder.build()
        )
    }

    private fun showSummaryNotification() {
        if (pendingNotifications.isEmpty()) return

        val totalMessages = pendingNotifications.values.sumOf { it.size }
        val senderCount = pendingNotifications.size

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_new_messages))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.app_name))
            .setContentText(text(R.string.notification_messages_from_people, totalMessages, senderCount))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setGroup(GROUP_KEY_DM)
            .setGroupSummary(true)

        // Add inbox style showing recent senders
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(text(R.string.notification_new_messages))
            
        pendingNotifications.entries.take(5).forEach { (peerID, notifications) ->
            val latestNotif = notifications.last()
            val count = notifications.size
            val groupName = latestNotif.groupName
            val line = if (count == 1) {
                if (groupName != null) {
                    "$groupName: ${latestNotif.senderNickname}: ${latestNotif.messageContent}"
                } else {
                    "${latestNotif.senderNickname}: ${latestNotif.messageContent}"
                }
            } else {
                val label = groupName ?: latestNotif.senderNickname
                "$label: $count messages"
            }
            style.addLine(line)
        }
        
        if (pendingNotifications.size > 5) {
            style.setSummaryText(text(R.string.notification_more_conversations, pendingNotifications.size - 5))
        }
        
        builder.setStyle(style)

        notifySafely(SUMMARY_NOTIFICATION_ID, builder.build())

        Log.d(TAG, "Displayed summary notification for $senderCount senders")
    }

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
        val matchingKeys = pendingNotifications.keys.filter { key ->
            ContactDirectory.canonicalConversationId(key) == conversationID
        }
        matchingKeys.forEach { key ->
            pendingNotifications.remove(key)
            notificationManager.cancel(key.hashCode())
        }
        notificationManager.cancel(conversationID.hashCode())
        notificationManager.cancel(groupInviteNotificationId(conversationID))
        notificationManager.cancel(groupAdminNotificationId(conversationID))
        notificationManager.cancel(groupRemovedNotificationId(conversationID))
        notificationManager.cancel(favoriteNotificationId(conversationID))
        cancelCrewCheckIns(notificationManager, conversationID)
        
        Log.d(TAG, "Cleared notifications for conversation: ${ContactIdentityResolver.redactForLog(conversationID)}")
    }

    fun retireLegacyConversationNotification(rawID: String) {
        val trimmed = rawID.trim()
        if (trimmed.isEmpty()) return
        pendingNotifications.keys
            .filter { it.trim().equals(trimmed, ignoreCase = true) }
            .forEach { key ->
                pendingNotifications.remove(key)
                notificationManager.cancel(key.hashCode())
            }
        retireLegacyConversationNotification(context, trimmed)
    }

    fun removeConversationShortcut(conversationID: String) {
        val shortcutIDs = listOf(conversationShortcutID(conversationID))
        ShortcutManagerCompat.removeDynamicShortcuts(context, shortcutIDs)
        ShortcutManagerCompat.removeLongLivedShortcuts(
            context,
            shortcutIDs
        )
    }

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
    ) {
        // Only show notifications if app is in background OR user is not actively viewing this geohash
        val isViewingThisGeohash = !isAppInBackground &&
            isPublicTimelineVisible &&
            currentPrivateChatPeer == null &&
            !isPlaceFeedVisible &&
            currentGeohash == geohash
        if (isViewingThisGeohash) {
            Log.d(TAG, "Skipping geohash notification while viewing the channel")
            return
        }

        Log.d(TAG, "Showing geohash notification (mention: $isMention, reply: $isReply, first: $isFirstMessage)")

        val notification = GeohashNotification(
            geohash = geohash,
            senderNickname = senderNickname,
            messageContent = MessageReplyCodec.bodyOf(messageContent),
            timestamp = System.currentTimeMillis(),
            isMention = isMention,
            isFirstMessage = isFirstMessage,
            locationName = locationName,
            isReply = isReply
        )

        // Add to pending notifications for this geohash
        pendingGeohashNotifications.computeIfAbsent(geohash) { mutableListOf() }.add(notification)

        // Create or update notification for this geohash
        showNotificationForGeohash(geohash)

        // Update summary notification if we have multiple geohashes
        if (pendingGeohashNotifications.size > 1) {
            showGeohashSummaryNotification()
        }
    }

    private fun showNotificationForGeohash(geohash: String) {
        val notifications = pendingGeohashNotifications[geohash] ?: return
        if (notifications.isEmpty()) return

        val latestNotification = notifications.last()
        val messageCount = notifications.size
        val mentionCount = notifications.count { it.isMention }
        val replyCount = notifications.count { it.isReply }
        val firstMessageCount = notifications.count { it.isFirstMessage }

        // Create intent to open the specific geohash chat
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_GEOHASH_CHAT, true)
            putExtra(EXTRA_GEOHASH, geohash)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            GEOHASH_NOTIFICATION_REQUEST_CODE + geohash.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Build notification content with location name if available
        val geohashDisplay = latestNotification.locationName?.let { "$it (#$geohash)" } ?: "#$geohash"
        val contentTitle = when {
            replyCount > 0 && mentionCount == 0 && messageCount == 1 ->
                text(R.string.notification_geohash_reply_in, geohashDisplay)
            replyCount > 0 && mentionCount == 0 && firstMessageCount == 0 ->
                text(R.string.notification_geohash_replies_in_plural, replyCount, geohashDisplay)
            (mentionCount + replyCount) > 0 && firstMessageCount > 0 && messageCount > 1 ->
                text(R.string.notification_mentions_in_more, geohashDisplay, messageCount - 1)
            replyCount > 0 && mentionCount > 0 ->
                text(R.string.notification_geohash_attention_in_plural, mentionCount + replyCount, geohashDisplay)
            mentionCount > 0 -> {
                if (mentionCount == 1) text(R.string.notification_mentions_in, geohashDisplay)
                else text(R.string.notification_mentions_in_plural, mentionCount, geohashDisplay)
            }
            firstMessageCount > 0 -> text(R.string.notification_new_activity_in, geohashDisplay)
            else -> text(R.string.notification_messages_in, geohashDisplay)
        }

        val contentText = when {
            latestNotification.isMention || latestNotification.isReply ->
                "${latestNotification.senderNickname}: ${latestNotification.messageContent}"
            latestNotification.isFirstMessage ->
                text(R.string.notification_joined_conversation, latestNotification.senderNickname)
            else -> "${latestNotification.senderNickname}: ${latestNotification.messageContent}"
        }

        val publicVersion = NotificationCompat.Builder(context, GEOHASH_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_new_location_messages))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, GEOHASH_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(
                if (latestNotification.isMention || latestNotification.isReply) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                }
            )
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(latestNotification.timestamp)

        // Add to notification group if we have multiple geohashes
        if (pendingGeohashNotifications.size > 1) {
            builder.setGroup(GROUP_KEY_GEOHASH)
        }

        // Add style for multiple messages
        if (messageCount > 1) {
            val style = NotificationCompat.InboxStyle()
                .setBigContentTitle(contentTitle)

            // Show last few messages in expanded view
            notifications.takeLast(5).forEach { notif ->
                style.addLine("${notif.senderNickname}: ${notif.messageContent}")
            }

            if (messageCount > 5) {
                val extra = messageCount - 5
                style.setSummaryText(text(R.string.notification_and_more, extra))
            }

            builder.setStyle(style)
        } else {
            // Single message - use BigTextStyle for long messages
            builder.setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(contentText)
            )
        }

        // Use geohash hash as notification ID to group messages from same geohash
        val notificationId = 3000 + geohash.hashCode()
        notifySafely(notificationId, builder.build())

        Log.d(TAG, "Displayed geohash notification for $contentTitle with ID $notificationId")
    }

    private fun showGeohashSummaryNotification() {
        if (pendingGeohashNotifications.isEmpty()) return

        val totalMessages = pendingGeohashNotifications.values.sumOf { it.size }
        val geohashCount = pendingGeohashNotifications.size
        val totalMentions = pendingGeohashNotifications.values.sumOf { notifications ->
            notifications.count { it.isMention }
        }
        val totalReplies = pendingGeohashNotifications.values.sumOf { notifications ->
            notifications.count { it.isReply }
        }
        val totalAttention = totalMentions + totalReplies

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            GEOHASH_NOTIFICATION_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val contentTitle = when {
            totalReplies > 0 && totalMentions == 0 ->
                text(R.string.notification_geohash_summary_title_replies, totalReplies)
            totalReplies > 0 && totalMentions > 0 ->
                text(R.string.notification_geohash_summary_title_attention, totalAttention)
            totalMentions > 0 ->
                text(R.string.notification_geohash_summary_title_mentions, totalMentions)
            else ->
                text(R.string.notification_geohash_summary_title)
        }

        val contentText = text(R.string.notification_geohash_summary_text, totalMessages, geohashCount)

        val publicVersion = NotificationCompat.Builder(context, GEOHASH_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_new_location_messages))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, GEOHASH_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setGroup(GROUP_KEY_GEOHASH)
            .setGroupSummary(true)

        // Add inbox style showing recent geohashes
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(text(R.string.notification_new_location_messages))

        pendingGeohashNotifications.entries.take(5).forEach { (geohash, notifications) ->
            val mentionCount = notifications.count { it.isMention }
            val replyCount = notifications.count { it.isReply }
            val attentionCount = mentionCount + replyCount
            val messageCount = notifications.size
            val latestNotification = notifications.last()
            val geohashDisplay = latestNotification.locationName?.let { "$it (#$geohash)" } ?: "#$geohash"
            val extraCount = messageCount - attentionCount
            val heading = when {
                attentionCount == 0 -> text(R.string.notification_messages_in, geohashDisplay)
                mentionCount == 0 && replyCount == 1 -> text(R.string.notification_geohash_reply_in, geohashDisplay)
                mentionCount == 0 -> text(R.string.notification_geohash_replies_in_plural, replyCount, geohashDisplay)
                replyCount == 0 && mentionCount == 1 -> text(R.string.notification_mentions_in, geohashDisplay)
                replyCount == 0 -> text(R.string.notification_mentions_in_plural, mentionCount, geohashDisplay)
                else -> text(R.string.notification_geohash_attention_in_plural, attentionCount, geohashDisplay)
            }
            val line = when {
                attentionCount == 0 -> "$heading ($messageCount)"
                extraCount > 0 -> "$heading (+$extraCount)"
                else -> heading
            }
            style.addLine(line)
        }

        if (pendingGeohashNotifications.size > 5) {
            style.setSummaryText(text(R.string.notification_more_locations, pendingGeohashNotifications.size - 5))
        }

        builder.setStyle(style)

        notifySafely(GEOHASH_SUMMARY_NOTIFICATION_ID, builder.build())

        Log.d(TAG, "Displayed geohash summary notification for $geohashCount locations")
    }

    /**
     * Clear notifications for a specific geohash (e.g., when user opens that chat) across every
     * live [NotificationManager] instance in this process.
     */
    fun clearNotificationsForGeohash(geohash: String) {
        val managers = synchronized(liveManagers) { liveManagers.toList() }
        val targets = if (this in managers) managers else managers + this
        targets.forEach { it.clearNotificationsForGeohashLocal(geohash) }
        reconcileGeohashSummary(targets)
    }

    private fun clearNotificationsForGeohashLocal(geohash: String) {
        pendingGeohashNotifications.remove(geohash)

        // Cancel the individual notification
        val notificationId = 3000 + geohash.hashCode()
        notificationManager.cancel(notificationId)

        Log.d(TAG, "Cleared notifications for geohash")
    }

    /**
     * Show a notification for a mesh mention (`@username`) or quoted reply to one of our messages.
     */
    fun showMeshMentionNotification(
        senderNickname: String,
        messageContent: String,
        senderPeerID: String? = null,
        isReply: Boolean = false
    ) {
        // Only show notifications if app is in background OR user is not viewing mesh chat
        // User is viewing mesh chat when: on the public timeline, not in private chat, not in geohash chat, and not in Place Feed
        val isViewingMeshChat = isPublicTimelineVisible &&
            currentPrivateChatPeer == null && currentGeohash == null && !isPlaceFeedVisible
        val shouldNotify = isAppInBackground || !isViewingMeshChat

        if (!shouldNotify) {
            Log.d(TAG, "Skipping mesh mention notification - app in foreground and viewing mesh chat")
            return
        }

        Log.d(TAG, "Showing mesh notification (reply=$isReply) from $senderNickname")

        // Use a special key for mesh mentions to group them together
        val meshMentionKey = "mesh_mentions"
        val notification = PendingNotification(
            senderPeerID = senderPeerID ?: meshMentionKey,
            senderNickname = senderNickname,
            messageContent = MessageReplyCodec.bodyOf(messageContent),
            timestamp = System.currentTimeMillis(),
            isReply = isReply
        )

        // Add to pending notifications for mesh mentions
        pendingNotifications.computeIfAbsent(meshMentionKey) { mutableListOf() }.add(notification)

        // Create or update notification for mesh mentions
        showNotificationForMeshMentions()

        // Update summary notification if we have multiple senders
        if (pendingNotifications.size > 1) {
            showSummaryNotification()
        }
    }

    private fun showNotificationForMeshMentions() {
        val notifications = pendingNotifications["mesh_mentions"] ?: return
        if (notifications.isEmpty()) return

        val latestNotification = notifications.last()
        val messageCount = notifications.size
        val hasReply = notifications.any { it.isReply }

        // Create intent to open the mesh chat (no specific peer, just main chat)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            // No specific chat to open, just bring the app to foreground
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_REQUEST_CODE + "mesh_mentions".hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Build notification content
        val contentTitle = when {
            messageCount == 1 && latestNotification.isReply ->
                text(R.string.notification_mesh_reply_title_singular)
            messageCount == 1 ->
                text(R.string.notification_mesh_mention_title_singular)
            hasReply ->
                text(R.string.notification_mesh_reply_title_plural, messageCount)
            else ->
                text(R.string.notification_mesh_mention_title_plural, messageCount)
        }

        val contentText = "${latestNotification.senderNickname}: ${latestNotification.messageContent}"

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_mesh_mention_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(latestNotification.timestamp)

        // Add to notification group if we have multiple senders
        if (pendingNotifications.size > 1) {
            builder.setGroup(GROUP_KEY_DM)
        }

        // Add style for multiple messages
        if (messageCount > 1) {
            val style = NotificationCompat.InboxStyle()
                .setBigContentTitle(contentTitle)

            // Show last few messages in expanded view
            notifications.takeLast(5).forEach { notif ->
                style.addLine("${notif.senderNickname}: ${notif.messageContent}")
            }

            if (messageCount > 5) {
                val extra = messageCount - 5
                style.setSummaryText(text(R.string.notification_and_more, extra))
            }

            builder.setStyle(style)
        } else {
            // Single message - use BigTextStyle for long messages
            builder.setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(contentText)
            )
        }

        // Use a special notification ID for mesh mentions
        val notificationId = 4000 // Different from DM and geohash IDs
        notifySafely(notificationId, builder.build())

        Log.d(TAG, "Displayed mesh mention notification: $contentTitle")
    }

    /**
     * Clear mesh mention notifications (when user opens mesh chat) across every live instance.
     */
    fun clearMeshMentionNotifications() {
        val managers = synchronized(liveManagers) { liveManagers.toList() }
        val targets = if (this in managers) managers else managers + this
        targets.forEach { it.clearMeshMentionNotificationsLocal() }
        reconcileDmSummary(targets)
    }

    private fun clearMeshMentionNotificationsLocal() {
        pendingNotifications.remove("mesh_mentions")

        // Cancel the mesh mention notification
        val notificationId = 4000
        notificationManager.cancel(notificationId)

        Log.d(TAG, "Cleared mesh mention notifications")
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
        pendingNotifications.clear()
        notificationManager.cancelAll()
        pendingGeohashNotifications.clear()
        if (removeConversationShortcuts) {
            val shortcutIDs = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            if (shortcutIDs.isNotEmpty()) {
                ShortcutManagerCompat.removeLongLivedShortcuts(context, shortcutIDs)
            }
        }
        Log.d(TAG, "Cleared all notifications")
    }

    private fun notifySafely(
        notificationID: Int,
        notification: android.app.Notification,
        tag: String? = null
    ) {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            notificationManager.notify(tag, notificationID, notification)
        } catch (error: SecurityException) {
            Log.w(TAG, "Notification permission was revoked: ${error.message}")
        }
    }

    /**
     * Get pending notification count for UI badging
     */
    fun getPendingNotificationCount(): Int {
        return pendingNotifications.values.sumOf { it.size } +
               pendingGeohashNotifications.values.sumOf { it.size }
    }

    /**
     * Get app background state for reactive read receipts
     */
    fun getAppBackgroundState(): Boolean {
        return isAppInBackground
    }

    /**
     * Get current private chat peer for reactive read receipts
     */
    fun getCurrentPrivateChatPeer(): String? {
        return currentPrivateChatPeer
    }

    /**
     * Get pending notifications for debugging
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("Notification Manager Debug Info:")
            appendLine("App in background: $isAppInBackground")
            appendLine("Current private chat peer: $currentPrivateChatPeer")
            appendLine("Current geohash: $currentGeohash")
            appendLine("Pending DM notifications: ${pendingNotifications.size} senders")
            pendingNotifications.forEach { (peerID, notifications) ->
                appendLine("  $peerID: ${notifications.size} messages")
            }
            appendLine("Pending geohash notifications: ${pendingGeohashNotifications.size} geohashes")
            pendingGeohashNotifications.forEach { (geohash, notifications) ->
                val mentions = notifications.count { it.isMention }
                val firstMessages = notifications.count { it.isFirstMessage }
                appendLine("  #$geohash: ${notifications.size} messages ($mentions mentions, $firstMessages first messages)")
            }
        }
    }
}
