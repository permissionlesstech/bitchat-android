package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.service.notifications.NotificationContract.DM_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_PRIVATE_CHAT
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_PEER_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_SENDER_NICKNAME
import com.bitchat.android.service.notifications.NotificationContract.FAVORITE_NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.favoriteNotificationId

/** Notifies of what a contact did: adding the user as a favorite, or verifying them. */
internal class ContactNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus,
    private val isConversationMuted: (String) -> Boolean
) {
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
        val shouldNotify = focus.isAppInBackground || focus.currentPrivateChatPeer != canonicalID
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
        val publicVersion = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(R.string.notification_favorite_redacted_title))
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
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        poster.notifySafely(favoriteNotificationId(canonicalID), builder.build())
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

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())

        poster.notifySafely(
            (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
            builder.build()
        )
    }
}
