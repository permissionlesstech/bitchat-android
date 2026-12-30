package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.service.notifications.NotificationContract.DM_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.GROUP_KEY_DM
import com.bitchat.android.service.notifications.NotificationContract.MESH_MENTIONS_KEY
import com.bitchat.android.service.notifications.NotificationContract.MESH_MENTION_NOTIFICATION_ID
import com.bitchat.android.service.notifications.NotificationContract.NOTIFICATION_REQUEST_CODE

/** Notifies of mentions of the user and replies to them in the mesh chat, all in one notification. */
internal class MeshMentionNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus,
    private val unread: MessageNotificationGroup
) {
    private companion object {
        const val TAG = "NotificationManager"
    }

    private val pendingNotifications = unread.pendingNotifications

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
        val isViewingMeshChat = focus.isPublicTimelineVisible &&
            focus.currentPrivateChatPeer == null && focus.currentGeohash == null && !focus.isPlaceFeedVisible
        val shouldNotify = focus.isAppInBackground || !isViewingMeshChat

        if (!shouldNotify) {
            Log.d(TAG, "Skipping mesh mention notification - app in foreground and viewing mesh chat")
            return
        }

        Log.d(TAG, "Showing mesh notification (reply=$isReply) from $senderNickname")

        val notification = PendingNotification(
            senderPeerID = senderPeerID ?: MESH_MENTIONS_KEY,
            senderNickname = senderNickname,
            messageContent = MessageReplyCodec.bodyOf(messageContent),
            timestamp = System.currentTimeMillis(),
            isReply = isReply
        )

        // Add to pending notifications for mesh mentions
        pendingNotifications.computeIfAbsent(MESH_MENTIONS_KEY) { mutableListOf() }.add(notification)

        // Create or update notification for mesh mentions
        showNotificationForMeshMentions()

        // Update summary notification if we have multiple senders
        if (pendingNotifications.size > 1) {
            unread.showSummaryNotification()
        }
    }

    private fun showNotificationForMeshMentions() {
        val notifications = pendingNotifications[MESH_MENTIONS_KEY] ?: return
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
            NOTIFICATION_REQUEST_CODE + MESH_MENTIONS_KEY.hashCode(),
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

        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_mesh_mention_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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

        poster.notifySafely(MESH_MENTION_NOTIFICATION_ID, builder.build())

        Log.d(TAG, "Displayed mesh mention notification: $contentTitle")
    }

    fun clear() {
        pendingNotifications.remove(MESH_MENTIONS_KEY)

        // Cancel the mesh mention notification
        poster.cancel(MESH_MENTION_NOTIFICATION_ID)

        Log.d(TAG, "Cleared mesh mention notifications")
    }
}
