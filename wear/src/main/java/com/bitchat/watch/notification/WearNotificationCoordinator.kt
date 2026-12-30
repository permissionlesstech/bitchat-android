package com.bitchat.watch.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.bitchat.android.conversations.NotificationTextUtils
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.crew.CrewCheckInPayload
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.model.BitchatMessage
import com.bitchat.watch.MainActivity
import com.bitchat.watch.R
import com.bitchat.watch.ui.WearHaptics
import com.bitchat.watch.ui.chat.WearChatState
import com.bitchat.watch.ui.crew.label
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide owner for local Wear notifications.
 *
 * Mesh delivery must not depend on an Activity being alive, so the foreground service invokes this
 * coordinator directly. UI state is consulted only to suppress an alert for the exact DM that is
 * currently visible while the app is resumed.
 */
class WearNotificationCoordinator internal constructor(context: Context) {

    companion object {
        const val EXTRA_OPEN_DM = "com.bitchat.watch.extra.OPEN_DM"
        const val EXTRA_PEER_ID = "com.bitchat.watch.extra.PEER_ID"

        /** With [EXTRA_PEER_ID] a group: opens its crew radar rather than its chat. */
        const val EXTRA_OPEN_CREW_RADAR = "com.bitchat.watch.extra.OPEN_CREW_RADAR"

        private const val MESSAGE_CHANNEL_ID = "bitchat_watch_messages"
        private const val CREW_CHANNEL_ID = "bitchat_watch_crew_check_ins"
        private const val GROUP_EVENT_TAG = "group"
        private const val CONVERSATION_NOTIFICATION_ID_BASE = 10_000

        @Volatile
        private var instance: WearNotificationCoordinator? = null

        fun getInstance(context: Context): WearNotificationCoordinator {
            return instance ?: synchronized(this) {
                instance ?: WearNotificationCoordinator(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }

    private data class PendingMessage(
        val senderNickname: String,
        val preview: String,
        val timestamp: Long
    )

    private val appContext = context.applicationContext
    private val notificationManager = NotificationManagerCompat.from(appContext)
    private val pendingMessages = ConcurrentHashMap<String, MutableList<PendingMessage>>()

    init {
        createMessageChannel()
        createCrewChannel()
    }

    @Synchronized
    fun onPrivateMessage(
        message: BitchatMessage,
        senderPeerID: String,
        senderNickname: String
    ) {
        val shouldNotify = WearNotificationPolicy.shouldNotifyPrivateMessage(
            senderPeerID = senderPeerID,
            isAppNotice = message.isAppNotice,
            appInForeground = WearChatState.appInForeground,
            openDmPeer = WearChatState.openDmPeer
        )
        if (!shouldNotify || !canPostNotifications()) return

        pendingMessages.getOrPut(senderPeerID) { mutableListOf() }.add(
            PendingMessage(
                senderNickname = senderNickname,
                preview = NotificationTextUtils.buildPrivateMessagePreview(message),
                timestamp = message.timestamp.time
            )
        )

        postConversationNotification(senderPeerID)
    }

    /** A message in a private group that is not on screen. [title] names its author and the group. */
    @Synchronized
    fun onGroupMessage(conversationID: String, title: String, preview: String) {
        if (!canPostNotifications()) return
        pendingMessages.getOrPut(conversationID) { mutableListOf() }
            .add(PendingMessage(title, preview, System.currentTimeMillis()))
        postConversationNotification(conversationID)
    }

    /** We were added to a group or removed from it. */
    fun onGroupEvent(conversationID: String, title: String, text: String, opensGroup: Boolean = true) {
        if (!canPostNotifications()) return
        val id = conversationNotificationId(conversationID)
        val notification = NotificationCompat.Builder(appContext, MESSAGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent(id, conversationID.takeIf { opensGroup }))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(redacted(MESSAGE_CHANNEL_ID, R.string.notification_group_redacted))
            .setAutoCancel(true)
            .build()
        post(GROUP_EVENT_TAG, id, notification)
    }

    /**
     * A member checked in. Each member has one notification per group, which their next check-in
     * replaces or, where that needs none, takes away. Opens the crew radar.
     */
    fun onCrewCheckIn(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) {
        val isUrgent = checkIn.status.isUrgent
        val tag = crewTag(conversationID)
        val id = conversationNotificationId(senderFingerprint)
        val shouldNotify = WearNotificationPolicy.shouldNotifyCrewCheckIn(
            isUrgent = isUrgent,
            isChatVisible = WearChatState.isViewing(conversationID),
            isRadarVisible = WearChatState.isViewingRadar(conversationID)
        )
        if (!shouldNotify || !canPostNotifications()) {
            notificationManager.cancel(tag, id)
            return
        }
        val title = when (checkIn.status) {
            CrewCheckInStatus.SOS -> appContext.getString(R.string.notification_crew_sos, senderNickname)
            CrewCheckInStatus.NEED_HELP ->
                appContext.getString(R.string.notification_crew_need_help, senderNickname)
            else -> "$senderNickname · ${checkIn.status.label}"
        }
        val text = listOfNotNull(
            groupName,
            appContext.getString(R.string.notification_crew_location_shared).takeIf { hasLocation },
            checkIn.batteryPercent?.let { "$it%" }
        ).joinToString(" · ")
        val notification = NotificationCompat.Builder(appContext, CREW_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent(id, conversationID, opensRadar = true))
            .setCategory(
                if (isUrgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS
            )
            .setPriority(if (isUrgent) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                redacted(
                    CREW_CHANNEL_ID,
                    if (isUrgent) R.string.notification_crew_urgent_redacted
                    else R.string.notification_crew_redacted
                )
            )
            .setAutoCancel(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .build()
        post(tag, id, notification)
    }

    /** The radar shows who checked in, so their notifications are no longer needed. */
    fun clearCrewCheckIns(conversationID: String) {
        val tag = crewTag(conversationID)
        notificationManager.activeNotifications
            .filter { it.tag == tag }
            .forEach { notificationManager.cancel(it.tag, it.id) }
    }

    @Synchronized
    fun clearConversation(peerID: String) {
        pendingMessages.remove(peerID)
        notificationManager.cancel(conversationNotificationId(peerID))
        notificationManager.cancel(GROUP_EVENT_TAG, conversationNotificationId(peerID))
    }

    /** Takes away everything about a group that is gone. */
    fun clearGroup(conversationID: String) {
        clearConversation(conversationID)
        clearCrewCheckIns(conversationID)
    }

    private fun crewTag(conversationID: String) = "crew:$conversationID"

    /** Opens the chat or crew radar of [conversationID], or just the app. */
    private fun contentIntent(
        requestCode: Int,
        conversationID: String?,
        opensRadar: Boolean = false
    ): PendingIntent = PendingIntent.getActivity(
        appContext,
        requestCode,
        Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            // Intents that differ only in their extras would share one PendingIntent.
            action = if (opensRadar) "crew:$conversationID" else "open:${conversationID.orEmpty()}"
            if (conversationID != null) {
                putExtra(EXTRA_OPEN_DM, true)
                putExtra(EXTRA_PEER_ID, conversationID)
                putExtra(EXTRA_OPEN_CREW_RADAR, opensRadar)
            }
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** What a locked watch shows: that there is something, but not from whom. */
    private fun redacted(channelID: String, @StringRes title: Int): Notification =
        NotificationCompat.Builder(appContext, channelID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(appContext.getString(title))
            .setContentText(appContext.getString(R.string.notification_private_message_hidden))
            .build()

    private fun post(tag: String?, id: Int, notification: Notification) {
        try {
            notificationManager.notify(tag, id, notification)
        } catch (_: SecurityException) {
            // Permission can be revoked between the preflight check and notify().
        }
    }

    private fun postConversationNotification(peerID: String) {
        val messages = pendingMessages[peerID] ?: return
        val latest = messages.lastOrNull() ?: return
        val user = Person.Builder()
            .setName(appContext.getString(R.string.app_name))
            .build()
        val style = NotificationCompat.MessagingStyle(user)
        messages.takeLast(5).forEach { pending ->
            // In a group each message may be from someone else.
            val sender = Person.Builder()
                .setName(pending.senderNickname)
                .setKey(if (GroupIds.isGroup(peerID)) "$peerID:${pending.senderNickname}" else peerID)
                .build()
            style.addMessage(pending.preview, pending.timestamp, sender)
        }

        val notification = NotificationCompat.Builder(appContext, MESSAGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(latest.senderNickname)
            .setContentText(latest.preview)
            .setContentIntent(contentIntent(conversationNotificationId(peerID), peerID))
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(redacted(MESSAGE_CHANNEL_ID, R.string.notification_new_private_message))
            .setAutoCancel(true)
            .setWhen(latest.timestamp)
            .setShowWhen(true)
            .build()

        post(tag = null, conversationNotificationId(peerID), notification)
    }

    private fun createMessageChannel() {
        val channel = NotificationChannel(
            MESSAGE_CHANNEL_ID,
            appContext.getString(R.string.message_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.message_channel_description)
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
        }
        appContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    private fun createCrewChannel() {
        val channel = NotificationChannel(
            CREW_CHANNEL_ID,
            appContext.getString(R.string.crew_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.crew_channel_description)
            enableVibration(true)
            vibrationPattern = WearHaptics.ALARM_MS
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
        }
        appContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    private fun canPostNotifications(): Boolean {
        val permissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        return permissionGranted && notificationManager.areNotificationsEnabled()
    }

    private fun conversationNotificationId(peerID: String): Int {
        return CONVERSATION_NOTIFICATION_ID_BASE + (peerID.hashCode() and 0x3FFFFFFF)
    }
}
