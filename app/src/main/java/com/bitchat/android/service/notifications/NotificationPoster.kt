package com.bitchat.android.service.notifications

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Posts and cancels notifications. Posting does nothing as long as Android does not allow it. */
internal class NotificationPoster(
    private val context: Context,
    private val notificationManager: NotificationManagerCompat
) {
    private companion object {
        const val TAG = "NotificationManager"
    }

    fun notifySafely(
        notificationID: Int,
        notification: android.app.Notification,
        tag: String? = null
    ) {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            notificationManager.notify(tag, notificationID, notification)
        } catch (error: SecurityException) {
            Log.w(TAG, "Notification permission was revoked: ${error.message}")
        }
    }

    fun cancel(notificationID: Int) = notificationManager.cancel(notificationID)

    fun cancel(tag: String?, notificationID: Int) = notificationManager.cancel(tag, notificationID)
}
