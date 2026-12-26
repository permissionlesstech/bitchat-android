package com.bitchat.watch.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.bitchat.android.groups.CrewFindForegroundState
import com.bitchat.android.groups.CrewSharingNotificationState
import com.bitchat.android.groups.hasPreciseLocationPermission
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.services.ReactionNotificationPolicy
import com.bitchat.android.service.notifications.NotificationTextUtils
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.MainActivity
import com.bitchat.watch.R
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.notification.WearNotificationPolicy
import com.bitchat.watch.ui.WearChatState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the BLE mesh (scan + advertise + GATT) alive while the app is backgrounded or the watch
 * goes ambient. Bluetooth mesh only; no internet connectivity is used or declared.
 */
@AndroidEntryPoint
class WearMeshForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "bitchat_mesh"
        const val NOTIFICATION_ID = 1
        internal const val ACTION_STOP_CREW_SHARING = "com.bitchat.watch.service.STOP_CREW_SHARING"

        /** Starts the service from the app in front, or lets it take up what has changed. */
        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, WearMeshForegroundService::class.java))
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notificationBuilder: NotificationCompat.Builder
    private lateinit var ongoingActivity: OngoingActivity
    private lateinit var notificationCoordinator: WearNotificationCoordinator
    private lateinit var mesh: WearMeshService
    private var peerCountJob: Job? = null
    private var isInForeground = false

    override fun onCreate() {
        super.onCreate()
        notificationCoordinator = WearNotificationCoordinator.getInstance(applicationContext)
        mesh = WearMeshService.getOrCreate(applicationContext)
        createChannel()
        startForeground(WearNotificationPolicy.activePeerCount(AppStateStore.peers.value))
        observePeerCount()
        mesh.onPrivateMessage = ::handlePrivateMessage
        WearGroupRuntime.getInstance(applicationContext).start()
        mesh.startServices()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_CREW_SHARING) {
            WearGroupRuntime.getInstance(applicationContext).stopAllCrewSharing()
        }
        // Again each time: only with the location type does sharing go on in the background.
        startForeground(WearNotificationPolicy.activePeerCount(AppStateStore.peers.value))
        if (!isInForeground) {
            // Started from the background, where the system does not let it run. The app starts it again.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        peerCountJob?.cancel()
        peerCountJob = null
        // Without the mesh nobody hears of our location, so it is not read either.
        WearGroupRuntime.peek()?.stopAllCrewSharing()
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

    /** Shows the notification with the types that hold now. A refusal leaves the service as it was. */
    internal fun startForeground(activePeers: Int) {
        val notification = buildNotification(activePeers)
        val connectedDevice = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val usesLocation = CrewSharingNotificationState.snapshot.value.isSharing ||
            CrewFindForegroundState.usesLocation.value
        if (usesLocation && hasPreciseLocationPermission(this)) {
            // The system refuses the type unless the app is in front. The mesh goes on without it.
            if (promote(notification, connectedDevice or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)) return
        }
        promote(notification, connectedDevice)
    }

    private fun promote(notification: Notification, types: Int): Boolean = try {
        startForeground(NOTIFICATION_ID, notification, types)
        isInForeground = true
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

    private fun observePeerCount() {
        peerCountJob = serviceScope.launch {
            var wasSharing = false
            combine(
                AppStateStore.peers.map(WearNotificationPolicy::activePeerCount),
                CrewSharingNotificationState.snapshot,
                ::Pair
            ).distinctUntilChanged().collect { (activePeers, sharing) ->
                // The end of sharing also ends the location type.
                if (wasSharing && !sharing.isSharing) startForeground(activePeers)
                else updateForegroundNotification(activePeers)
                wasSharing = sharing.isSharing
            }
        }
    }

    internal fun updateForegroundNotification(activePeers: Int) {
        if (!canPostNotifications()) return
        try {
            val text = meshStatusText(activePeers)
            notificationBuilder.setContentText(text)
            applySharing(notificationBuilder)
            ongoingActivity.update(this, Status.forPart(Status.TextPart(text)))
        } catch (_: SecurityException) {
            // Permission can be revoked between the preflight check and notify().
        }
    }

    private fun handlePrivateMessage(message: BitchatMessage) {
        val senderPeerID = message.senderPeerID ?: return
        if (message.isAppNotice) return

        if (!ReactionNotificationPolicy.shouldNotify(message, mesh.myPeerID)) return

        if (!MessageReactionCodec.isReaction(message)) {
            WearChatState.onPrivateMessageArrived(senderPeerID)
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
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        applySharing(notificationBuilder)
        // setOngoing(true) alone does not create Wear's watch-face return affordance.
        // Retain the activity and builder so peer changes update the same session.
        ongoingActivity = OngoingActivity.Builder(this, NOTIFICATION_ID, notificationBuilder)
            .setStaticIcon(R.drawable.ic_notification)
            .setTouchIntent(launchIntent)
            .build()
        ongoingActivity.apply(this)
        return notificationBuilder.build()
    }

    /** While we share our location: a way to stop from here, and no group names on a locked watch. */
    private fun applySharing(builder: NotificationCompat.Builder) {
        builder.clearActions()
        if (!CrewSharingNotificationState.snapshot.value.isSharing) {
            builder.setPublicVersion(null)
            return
        }
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, WearMeshForegroundService::class.java).setAction(ACTION_STOP_CREW_SHARING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(
            android.R.drawable.ic_menu_mylocation,
            getString(R.string.notification_action_stop_sharing),
            stop
        )
        builder.setPublicVersion(
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.crew_service_sharing_redacted))
                .build()
        )
    }

    private fun meshStatusText(activePeers: Int): String {
        val sharing = CrewSharingNotificationState.snapshot.value
        return when {
            sharing.isSharing && sharing.groupNames.size == 1 ->
                getString(R.string.crew_service_sharing_one, sharing.groupNames.single())
            sharing.isSharing -> getString(R.string.crew_service_sharing_many, sharing.activeCount)
            activePeers == 0 -> getString(R.string.mesh_notification_no_peers)
            else -> resources.getQuantityString(R.plurals.mesh_notification_text, activePeers, activePeers)
        }
    }

    private fun canPostNotifications(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }
}
