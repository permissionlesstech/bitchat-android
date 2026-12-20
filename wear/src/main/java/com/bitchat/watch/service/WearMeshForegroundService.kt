package com.bitchat.watch.service

import dagger.hilt.android.AndroidEntryPoint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.bitchat.android.identity.scope.CurrentIdentity
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.services.ReactionNotificationPolicy
import com.bitchat.android.ui.NotificationTextUtils
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.MainActivity
import com.bitchat.watch.R
import com.bitchat.watch.mesh.WearMeshHolder
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.notification.WearNotificationPolicy
import com.bitchat.watch.ui.WearChatState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

/**
 * Keeps the BLE mesh (scan + advertise + GATT) alive while the app is backgrounded or the watch
 * goes ambient. Bluetooth mesh only; no internet connectivity is used or declared.
 */
@AndroidEntryPoint
class WearMeshForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "bitchat_mesh"
        const val NOTIFICATION_ID = 1
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notificationBuilder: NotificationCompat.Builder
    private lateinit var ongoingActivity: OngoingActivity
    @Inject lateinit var notificationCoordinator: WearNotificationCoordinator
    @Inject @CurrentIdentity lateinit var appStateStore: Provider<AppStateStore>
    @Inject @CurrentIdentity lateinit var chatState: Provider<WearChatState>
    @Inject @CurrentIdentity lateinit var meshHolder: Provider<WearMeshHolder>
    private lateinit var mesh: WearMeshService
    private var peerCountJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        mesh = meshHolder.get().getOrCreate()
        createChannel()
        startForeground(WearNotificationPolicy.activePeerCount(appStateStore.get().peers.value))
        observePeerCount()
        mesh.onPrivateMessage = ::handlePrivateMessage
        mesh.startServices()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateForegroundNotification(
            WearNotificationPolicy.activePeerCount(appStateStore.get().peers.value)
        )
        return START_STICKY
    }

    override fun onDestroy() {
        peerCountJob?.cancel()
        peerCountJob = null
        if (::mesh.isInitialized) {
            mesh.onPrivateMessage = null
            mesh.stopServices()
        }
        serviceScope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.mesh_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.mesh_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun startForeground(activePeers: Int) {
        val notification = buildNotification(activePeers)
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
    }

    private fun observePeerCount() {
        peerCountJob = serviceScope.launch {
            appStateStore.get().peers
                .map(WearNotificationPolicy::activePeerCount)
                .distinctUntilChanged()
                .collect(::updateForegroundNotification)
        }
    }

    internal fun updateForegroundNotification(activePeers: Int) {
        if (!canPostNotifications()) return
        try {
            val text = meshStatusText(activePeers)
            notificationBuilder.setContentText(text)
            ongoingActivity.update(this, Status.forPart(Status.TextPart(text)))
        } catch (_: SecurityException) {
            // Permission can be revoked between the preflight check and notify().
        }
    }

    private fun handlePrivateMessage(message: BitchatMessage) {
        val senderPeerID = message.senderPeerID ?: return
        if (message.sender == "system") return

        if (!ReactionNotificationPolicy.shouldNotify(message, mesh.myPeerID, appStateStore.get())) return

        if (!MessageReactionCodec.isReaction(message)) {
            chatState.get().onPrivateMessageArrived(senderPeerID)
        }
        val senderNickname = mesh.getPeerNickname(senderPeerID)
            ?: message.sender.takeIf { it.isNotBlank() && it != senderPeerID }
            ?: senderPeerID.take(8)
        notificationCoordinator.onPrivateMessage(
            message = message,
            senderPeerID = senderPeerID,
            senderNickname = senderNickname
        )
    }

    internal fun buildNotification(activePeers: Int): Notification {
        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        notificationBuilder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(meshStatusText(activePeers))
            .setContentIntent(launchIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        // setOngoing(true) alone does not create Wear's watch-face return affordance.
        // Retain the activity and builder so peer changes update the same session.
        ongoingActivity = OngoingActivity.Builder(this, NOTIFICATION_ID, notificationBuilder)
            .setStaticIcon(R.drawable.ic_notification)
            .setTouchIntent(launchIntent)
            .build()
        ongoingActivity.apply(this)
        return notificationBuilder.build()
    }

    private fun meshStatusText(activePeers: Int): String =
        if (activePeers == 0) {
            getString(R.string.mesh_notification_no_peers)
        } else {
            resources.getQuantityString(R.plurals.mesh_notification_text, activePeers, activePeers)
        }

    private fun canPostNotifications(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }
}
