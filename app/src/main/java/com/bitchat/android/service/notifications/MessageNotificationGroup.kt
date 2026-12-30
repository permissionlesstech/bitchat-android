package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.service.notifications.NotificationContract.DM_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.GROUP_KEY_DM
import com.bitchat.android.service.notifications.NotificationContract.NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.SUMMARY_NOTIFICATION_ID
import java.util.concurrent.ConcurrentHashMap

/** One message of a conversation or mesh mention that the user has not seen. */
internal data class PendingNotification(
    val senderPeerID: String,
    val senderNickname: String,
    val messageContent: String,
    val timestamp: Long,
    val isReply: Boolean = false,
    /** Set for messages of a private group, whose senders differ. */
    val groupName: String? = null
)

/**
 * The unread messages of conversations and of mesh mentions. Their notifications are one group with
 * one summary, so they are counted together.
 */
internal class MessageNotificationGroup(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText
) {
    private companion object {
        const val TAG = "NotificationManager"
    }

    // Track pending notifications per sender to enable grouping
    val pendingNotifications = ConcurrentHashMap<String, MutableList<PendingNotification>>()

    fun showSummaryNotification() {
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

        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_new_messages))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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
                val message = "${latestNotif.senderNickname}: ${latestNotif.messageContent}"
                if (groupName != null) "$groupName: $message" else message
            } else {
                "${groupName ?: latestNotif.senderNickname}: $count messages"
            }
            style.addLine(line)
        }

        if (pendingNotifications.size > 5) {
            style.setSummaryText(text(R.string.notification_more_conversations, pendingNotifications.size - 5))
        }

        builder.setStyle(style)

        poster.notifySafely(SUMMARY_NOTIFICATION_ID, builder.build())

        Log.d(TAG, "Displayed summary notification for $senderCount senders")
    }
}
