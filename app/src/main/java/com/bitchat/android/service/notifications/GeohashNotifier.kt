package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_GEOHASH
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_GEOHASH_CHAT
import com.bitchat.android.service.notifications.NotificationContract.GEOHASH_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.GEOHASH_NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.GEOHASH_SUMMARY_NOTIFICATION_ID
import com.bitchat.android.service.notifications.NotificationContract.GROUP_KEY_GEOHASH
import com.bitchat.android.service.notifications.NotificationContract.geohashNotificationId
import java.util.concurrent.ConcurrentHashMap

/** One message of a geohash channel that the user has not seen. */
internal data class GeohashNotification(
    val geohash: String,
    val senderNickname: String,
    val messageContent: String,
    val timestamp: Long,
    val isMention: Boolean,
    val isFirstMessage: Boolean,
    val locationName: String? = null,
    val isReply: Boolean = false
)

/** Notifies of geohash channels, one notification for each channel and one summary for all. */
internal class GeohashNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus
) {
    private companion object {
        const val TAG = "NotificationManager"
    }

    // Track pending notifications per geohash to enable grouping
    val pendingGeohashNotifications = ConcurrentHashMap<String, MutableList<GeohashNotification>>()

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
        val isViewingThisGeohash = !focus.isAppInBackground &&
            focus.isPublicTimelineVisible &&
            focus.currentPrivateChatPeer == null &&
            !focus.isPlaceFeedVisible &&
            focus.currentGeohash == geohash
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
        val notificationId = geohashNotificationId(geohash)
        poster.notifySafely(notificationId, builder.build())

        Log.d(TAG, "Displayed geohash notification for $contentTitle with ID $notificationId")
    }

    fun showGeohashSummaryNotification() {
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

        poster.notifySafely(GEOHASH_SUMMARY_NOTIFICATION_ID, builder.build())

        Log.d(TAG, "Displayed geohash summary notification for $geohashCount locations")
    }

    fun clear(geohash: String) {
        pendingGeohashNotifications.remove(geohash)

        // Cancel the individual notification
        val notificationId = geohashNotificationId(geohash)
        poster.cancel(notificationId)

        Log.d(TAG, "Cleared notifications for geohash")
    }
}
