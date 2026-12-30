package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.LocusIdCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.service.ConversationNotificationReceiver
import com.bitchat.android.service.notifications.NotificationContract.ACTION_MARK_CONVERSATION_READ
import com.bitchat.android.service.notifications.NotificationContract.ACTION_REPLY_TO_CONVERSATION
import com.bitchat.android.service.notifications.NotificationContract.DM_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_PRIVATE_CHAT
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_PEER_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_SENDER_NICKNAME
import com.bitchat.android.service.notifications.NotificationContract.GROUP_KEY_DM
import com.bitchat.android.service.notifications.NotificationContract.KEY_TEXT_REPLY
import com.bitchat.android.service.notifications.NotificationContract.NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.REPLY_NOT_SENT_NOTIFICATION_REQUEST_CODE

/** Notifies of the messages of direct and private group chats, one notification for each chat. */
internal class ConversationNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus,
    private val unread: MessageNotificationGroup,
    private val shortcuts: ConversationShortcuts,
    private val isConversationMuted: (String) -> Boolean
) {
    private companion object {
        const val TAG = "NotificationManager"
        const val MAX_MESSAGES_IN_NOTIFICATION = 25
    }

    private val pendingNotifications = unread.pendingNotifications

    /**
     * Show a notification for a private message with proper grouping and state awareness
     */
    fun showPrivateMessageNotification(senderPeerID: String, senderNickname: String, messageContent: String) =
        enqueue(senderPeerID, senderNickname, messageContent, groupName = null)

    /**
     * Show a notification for a private group message with per-sender attribution.
     */
    fun showGroupMessageNotification(
        groupPeerID: String,
        groupName: String,
        senderNickname: String,
        messageContent: String
    ) = enqueue(
        groupPeerID, senderNickname, messageContent,
        groupName = PeerNickname.clean(groupName) ?: text(R.string.unknown)
    )

    private fun enqueue(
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
        val shouldNotify = focus.isAppInBackground ||
            (!focus.isAppInBackground && focus.currentPrivateChatPeer != conversationID)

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

        Log.d(TAG, "Showing notification for message from $displaySender (conversationID: $conversationID)")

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
            unread.showSummaryNotification()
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

        // Create person for better notification styling
        val person = Person.Builder()
            .setName(conversationTitle)
            .setKey(senderPeerID)
            .build()
        val shortcutID = shortcuts.idOf(senderPeerID)
        shortcuts.publish(
            shortcutID = shortcutID,
            shortLabel = conversationTitle,
            person = person,
            contentIntent = intent
        )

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

        val builder = NotificationCompat.Builder(context, DM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addPerson(person)
            .setShortcutId(shortcutID)
            .setLocusId(LocusIdCompat(shortcutID))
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
                NotificationCompat.Builder(context, DM_CHANNEL_ID)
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
        poster.notifySafely(notificationId, builder.build())

        Log.d(TAG, "Displayed notification for $contentTitle with ID $notificationId")
    }

    /** Opens the chat, where the reply waits to be sent again. */
    fun showReplyNotSent(conversationID: String, nickname: String?, reply: String) {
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
        val notification = NotificationCompat.Builder(context, DM_CHANNEL_ID)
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
                NotificationCompat.Builder(context, DM_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(text(R.string.group_message_not_delivered))
                    .setContentText(text(R.string.notification_content_hidden))
                    .build()
            )
            .build()
        poster.notifySafely(conversationID.hashCode(), notification)
    }

    /** Forgets the messages of [conversationID] and takes down what was posted for them. */
    fun clear(conversationID: String) {
        val matchingKeys = pendingNotifications.keys.filter { key ->
            ContactDirectory.canonicalConversationId(key) == conversationID
        }
        matchingKeys.forEach { key ->
            pendingNotifications.remove(key)
            poster.cancel(key.hashCode())
        }
    }

    private fun resolvePrivateMessageSender(
        senderPeerID: String,
        conversationID: String,
        senderNickname: String
    ): String =
        PeerNickname.clean(senderNickname)
            ?: senderPeerID.trim().takeIf { it.isNotEmpty() && !ContactDirectory.isContactConversationID(it) }
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(conversationID)?.take(16)
            ?: text(R.string.unknown)
}
