package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_PLACE_FEED
import com.bitchat.android.service.notifications.NotificationContract.PLACE_FEED_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.PLACE_FEED_NOTIFICATION_ID
import com.bitchat.android.service.notifications.NotificationContract.PLACE_FEED_NOTIFICATION_REQUEST_CODE

/** Notifies of replies and reactions to the user's Place Feed posts. */
internal class PlaceFeedNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus
) {
    private companion object {
        const val TAG = "NotificationManager"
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
        val shouldNotify = focus.isAppInBackground || !focus.isPlaceFeedVisible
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

        poster.notifySafely(PLACE_FEED_NOTIFICATION_ID, builder.build())
    }

    fun clear() {
        poster.cancel(PLACE_FEED_NOTIFICATION_ID)
    }
}
