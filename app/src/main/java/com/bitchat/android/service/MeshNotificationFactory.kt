package com.bitchat.android.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.groups.crew.CrewSharingSnapshot
import com.bitchat.android.service.notifications.AppNotificationChannel

/** Builds the notification that stays for as long as [MeshForegroundService] runs. */
internal class MeshNotificationFactory(private val service: MeshForegroundService) {
    private companion object {
        val CHANNEL_ID = AppNotificationChannel.MeshService.id
    }

    fun build(activePeers: Int, sharing: CrewSharingSnapshot, meshRunning: Boolean): Notification {
        val openIntent = Intent(service, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            service, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        // Action: Quit Bitchat
        val quitIntent = Intent(service, MeshForegroundService::class.java).apply { action = MeshForegroundService.ACTION_QUIT }
        val quitPendingIntent = PendingIntent.getService(
            service, 1, quitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val title = service.getString(R.string.app_name)
        val baseContent = if (meshRunning || !sharing.isSharing) {
            service.getString(R.string.mesh_service_notification_content, activePeers)
        } else {
            service.getString(R.string.crew_service_notification_redacted)
        }
        val content = when {
            !sharing.isSharing -> baseContent
            meshRunning && sharing.activeCount == 1 && sharing.groupNames.size == 1 ->
                service.getString(R.string.mesh_service_notification_sharing_one, activePeers, sharing.groupNames.single())
            meshRunning && sharing.activeCount > 1 ->
                service.getString(R.string.mesh_service_notification_sharing_many, activePeers, sharing.activeCount)
            meshRunning ->
                service.getString(R.string.mesh_service_notification_sharing_generic, activePeers)
            sharing.activeCount == 1 && sharing.groupNames.size == 1 ->
                service.getString(R.string.crew_service_notification_sharing_one, sharing.groupNames.single())
            sharing.activeCount > 1 ->
                service.getString(R.string.crew_service_notification_sharing_many, sharing.activeCount)
            else ->
                service.getString(R.string.crew_service_notification_sharing_generic)
        }

        val publicVersion = NotificationCompat.Builder(service, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(baseContent)
            .setSmallIcon(R.drawable.ic_notification)
            .build()

        val builder = NotificationCompat.Builder(service, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setContentIntent(pendingIntent)

        if (sharing.isSharing) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(content))
            val stopSharingIntent = Intent(service, MeshForegroundService::class.java).apply {
                action = MeshForegroundService.ACTION_STOP_CREW_SHARING
            }
            val stopSharingPendingIntent = PendingIntent.getService(
                service, 2, stopSharingIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_mylocation,
                service.getString(R.string.notification_action_stop_sharing),
                stopSharingPendingIntent
            )
        }

        return builder
            // Add an action button that appears when notification is expanded
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                service.getString(R.string.notification_action_quit_bitchat),
                quitPendingIntent
            )
            .build()
    }
}
