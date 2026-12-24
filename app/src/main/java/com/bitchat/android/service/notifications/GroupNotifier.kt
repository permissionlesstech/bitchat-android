package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.service.notifications.NotificationContract.DM_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_PRIVATE_CHAT
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_PEER_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_SENDER_NICKNAME
import com.bitchat.android.service.notifications.NotificationContract.GROUP_EVENT_NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.GROUP_INVITE_NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.groupAdminNotificationId
import com.bitchat.android.service.notifications.NotificationContract.groupInviteNotificationId
import com.bitchat.android.service.notifications.NotificationContract.groupRemovedNotificationId

/** Notifies of changes to the user's own place in a private group. */
internal class GroupNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus,
    private val isConversationMuted: (String) -> Boolean
) {
    private companion object {
        const val TAG = "NotificationManager"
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
        val shouldNotify = focus.isAppInBackground || focus.currentPrivateChatPeer != conversationID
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
        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_invite_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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

        poster.cancel(groupRemovedNotificationId(conversationID))
        val notificationId = groupInviteNotificationId(conversationID)
        poster.notifySafely(notificationId, builder.build())
        Log.d(TAG, "Displayed group invite notification with ID $notificationId")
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
        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_update_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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

        poster.notifySafely(groupRemovedNotificationId(conversationID), builder.build())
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
        val shouldNotify = focus.isAppInBackground || focus.currentPrivateChatPeer != conversationID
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
        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_group_update_redacted_title))
            .setContentText(text(R.string.notification_content_hidden))
            .build()

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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

        poster.notifySafely(groupAdminNotificationId(conversationID), builder.build())
    }
}
