package com.bitchat.android.service.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.crew.CrewCheckInPayload
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.service.notifications.NotificationContract.CREW_CHECK_IN_CHANNEL_ID
import com.bitchat.android.service.notifications.NotificationContract.CREW_CHECK_IN_NOTIFICATION_REQUEST_CODE
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_CREW_RADAR
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_OPEN_PRIVATE_CHAT
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_PEER_ID
import com.bitchat.android.service.notifications.NotificationContract.EXTRA_SENDER_NICKNAME
import com.bitchat.android.service.notifications.NotificationContract.crewCheckInNotificationId
import com.bitchat.android.service.notifications.NotificationContract.crewCheckInNotificationTag

/** Notifies of the check-ins that members of a private group send. */
internal class CrewCheckInNotifier(
    private val context: Context,
    private val poster: NotificationPoster,
    private val text: NotificationText,
    private val focus: ScreenFocus,
    private val isConversationMuted: (String) -> Boolean
) {
    companion object {
        private const val TAG = "NotificationManager"

        /** Takes down every check-in of [conversationID], whoever sent it. */
        fun cancelAll(compat: NotificationManagerCompat, conversationID: String) {
            if (!GroupIds.isGroup(conversationID)) return
            val tag = crewCheckInNotificationTag(conversationID)
            compat.activeNotifications.filter { it.tag == tag }.forEach { compat.cancel(tag, it.id) }
        }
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
        val isRadarVisible = !focus.isAppInBackground && NotificationFocusState.visibleCrewRadar == conversationID
        val isChatVisible = !focus.isAppInBackground && focus.currentPrivateChatPeer == conversationID
        // A call for help breaks through soft mute and an open chat, where it is easily missed
        // between messages. Only the radar itself makes it plain enough.
        val isSuppressed = isRadarVisible ||
            (!isUrgent && (isChatVisible || isConversationMuted(conversationID)))
        if (isSuppressed) {
            Log.d(TAG, "Skipping crew check-in notification - muted or viewing group")
            poster.cancel(notificationTag, notificationId)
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

        poster.notifySafely(notificationId, builder.build(), notificationTag)
        Log.d(TAG, "Displayed crew check-in notification (urgent=$isUrgent)")
    }

    private fun crewCheckInStatusLabelRes(status: CrewCheckInStatus): Int = when (status) {
        CrewCheckInStatus.SAFE -> R.string.crew_status_safe
        CrewCheckInStatus.MOVING -> R.string.crew_status_moving
        CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
        CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
        CrewCheckInStatus.SOS -> R.string.crew_status_sos
    }
}
