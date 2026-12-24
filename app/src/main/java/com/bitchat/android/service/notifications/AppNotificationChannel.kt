package com.bitchat.android.service.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.StringRes
import com.bitchat.android.R

/**
 * Every notification channel of the app. Android keeps the name a channel was created with, so all
 * of them are listed here to be named again when the language changes.
 */
internal enum class AppNotificationChannel(
    val id: String,
    @param:StringRes private val nameRes: Int,
    @param:StringRes private val descriptionRes: Int?,
    private val importance: Int,
    private val vibrates: Boolean = false,
    private val showsBadge: Boolean = true,
) {
    DirectMessages(
        id = "bitchat_dm_notifications",
        nameRes = R.string.notification_channel_direct_messages,
        descriptionRes = R.string.notification_channel_direct_messages_description,
        importance = NotificationManager.IMPORTANCE_HIGH,
        vibrates = true,
    ),
    Geohash(
        id = "bitchat_geohash_notifications",
        nameRes = R.string.notification_channel_geohash,
        descriptionRes = R.string.notification_channel_geohash_description,
        importance = NotificationManager.IMPORTANCE_HIGH,
        vibrates = true,
    ),
    CrewCheckIns(
        id = "bitchat_crew_checkin_notifications",
        nameRes = R.string.notification_channel_crew_check_ins,
        descriptionRes = R.string.notification_channel_crew_check_ins_description,
        importance = NotificationManager.IMPORTANCE_HIGH,
        vibrates = true,
    ),
    PlaceFeed(
        id = "bitchat_place_feed_notifications",
        nameRes = R.string.notification_channel_place_feed,
        descriptionRes = R.string.notification_channel_place_feed_description,
        importance = NotificationManager.IMPORTANCE_DEFAULT,
        vibrates = true,
    ),
    PeersNearby(
        id = "bitchat_peer_availability_notifications",
        nameRes = R.string.notification_active_peers_title,
        descriptionRes = null,
        importance = NotificationManager.IMPORTANCE_HIGH,
        vibrates = true,
        showsBadge = false,
    ),
    MeshService(
        id = "bitchat_mesh_service",
        nameRes = R.string.mesh_service_channel_name,
        descriptionRes = R.string.mesh_service_channel_desc,
        importance = NotificationManager.IMPORTANCE_LOW,
        showsBadge = false,
    ),
    ApkDownload(
        id = "apk_download",
        nameRes = R.string.apk_download_channel_name,
        descriptionRes = null,
        importance = NotificationManager.IMPORTANCE_LOW,
    );

    /** Creates the channel, or only renames it if it is there already. */
    fun create(context: Context, text: (Int) -> String = { context.getString(it) }) {
        val channel = NotificationChannel(id, text(nameRes), importance)
        descriptionRes?.let { channel.description = text(it) }
        if (vibrates) channel.enableVibration(true)
        channel.setShowBadge(showsBadge)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        /** Names the channels there are again, in the language the texts are in now. */
        fun renameExisting(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            entries.filter { manager.getNotificationChannel(it.id) != null }
                .forEach { it.create(context) }
        }
    }
}
