package com.bitchat.android.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.groups.CrewFindForegroundState
import com.bitchat.android.groups.CrewSharingNotificationState
import com.bitchat.android.groups.CrewSharingSnapshot
import com.bitchat.android.groups.hasPreciseLocationPermission
import com.bitchat.android.language.LocalizedApplication
import com.bitchat.android.language.LocalizedService
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.onboarding.NearbyPermissions
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.service.notifications.AppNotificationChannel
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class MeshForegroundService : LocalizedService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface ServiceEntryPoint {
        fun shutdownCoordinator(): AppShutdownCoordinator
    }

    internal var shutdownCoordinatorOverride: AppShutdownCoordinator? = null

    private fun shutdownCoordinator(): AppShutdownCoordinator? {
        shutdownCoordinatorOverride?.let { return it }
        return try {
            EntryPointAccessors.fromApplication(
                applicationContext,
                ServiceEntryPoint::class.java
            ).shutdownCoordinator()
        } catch (_: IllegalStateException) {
            null
        }
    }

    companion object {
        private val CHANNEL_ID = AppNotificationChannel.MeshService.id
        private const val NOTIFICATION_ID = 10001

        const val ACTION_START = "com.bitchat.android.service.START"
        const val ACTION_STOP = "com.bitchat.android.service.STOP"
        const val ACTION_QUIT = "com.bitchat.android.service.QUIT"
        const val ACTION_UPDATE_NOTIFICATION = "com.bitchat.android.service.UPDATE_NOTIFICATION"
        const val ACTION_STOP_CREW_SHARING = "com.bitchat.android.service.STOP_CREW_SHARING"

        /** Returns true when the service start request was accepted. */
        fun start(context: Context): Boolean {
            if (StartupWipe.isIncompleteOnLaunch) {
                Log.w("MeshForegroundService", "Refusing to start service during incomplete panic wipe")
                return false
            }
            val intent = Intent(context, MeshForegroundService::class.java).apply { action = ACTION_START }

            // Only launch as an FGS when onStartCommand can promote immediately.
            val shouldStartForeground = shouldStartAsForeground(context)

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (shouldStartForeground) {
                    try {
                        context.startForegroundService(intent)
                        true
                    } catch (_: IllegalStateException) {
                        // Boot/background starts can be denied even with permissions.
                        // A later user-visible start can retry; never fall back to an
                        // illegal background service or crash the receiver/activity.
                        Log.i("MeshForegroundService", "Foreground service start deferred by system")
                        false
                    } catch (_: SecurityException) {
                        Log.i("MeshForegroundService", "Foreground service permission no longer available")
                        false
                    }
                } else {
                    android.util.Log.i(
                        "MeshForegroundService",
                        "Not starting service on API>=26 (shouldStartForeground=$shouldStartForeground)"
                    )
                    false
                }
            } else {
                if (hasMeshLease(context) || hasCrewSharingLease(context)) {
                    context.startService(intent)
                    true
                } else {
                    android.util.Log.i("MeshForegroundService", "Background disabled and no active crew share; not starting service (pre-O)")
                    false
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        /**
         * Whether messages can arrive, and so notify, with the app closed. A crew share alone
         * keeps the service running too, but only for as long as it lasts.
         */
        fun hasMeshLease(context: Context): Boolean =
            MeshServicePreferences.isBackgroundEnabled(true) &&
                NearbyPermissions.bluetoothGranted(context)

        private fun hasCrewSharingLease(context: Context): Boolean =
            CrewSharingNotificationState.snapshot.value.isSharing &&
                hasPreciseLocationPermission(context)

        private fun shouldStartAsForeground(context: Context): Boolean =
            hasMeshLease(context) || hasCrewSharingLease(context)
    }

    private lateinit var notificationManager: NotificationManagerCompat
    private lateinit var peerAvailabilityNotifier: PeerAvailabilityNotifier
    private var updateJob: Job? = null
    private var crewSharingJob: Job? = null
    private val meshService: BluetoothMeshService?
        get() = MeshServiceHolder.meshService
    private val unifiedMeshService: com.bitchat.android.mesh.MeshService?
        get() = MeshServiceHolder.unifiedMeshService
    private val serviceJob = Job()
    // Service lifecycle callbacks and notification state are main-thread confined.
    private val scope = CoroutineScope(Dispatchers.Main.immediate + serviceJob)
    private var isInForeground: Boolean = false
    private var isShuttingDown: Boolean = false
    private var lastNotifiedPeerCount: Int? = null
    private var lastNotifiedMeshRunning: Boolean? = null
    private var lastNotifiedSharing: CrewSharingSnapshot =
        CrewSharingSnapshot()
    private var lastNotificationUpdateAtMs: Long = 0L
    private var pendingNotificationJob: Job? = null
    private val minNotificationUpdateIntervalMs = 5_000L

    override fun onCreate() {
        super.onCreate()
        if (StartupWipe.isIncompleteOnLaunch) {
            Log.w("MeshForegroundService", "Blocking service creation during incomplete panic wipe")
            stopSelf()
            return
        }
        notificationManager = NotificationManagerCompat.from(this)
        peerAvailabilityNotifier = PeerAvailabilityNotifier(
            context = applicationContext,
            scope = scope,
            isAppCurrentlyInBackground = {
                !ProcessLifecycleOwner.get()
                    .lifecycle
                    .currentState
                    .isAtLeast(Lifecycle.State.STARTED)
            }
        )
        AppNotificationChannel.MeshService.create(this)
        followTextLanguage()
        ensurePeerCountObserverRunning()
    }

    /** The notification stays for as long as the service runs, so it is written again. */
    private fun followTextLanguage() {
        val app = application as? LocalizedApplication ?: return
        scope.launch {
            app.textLanguage.drop(1).collect {
                lastNotifiedMeshRunning = null
                if (isInForeground) updateNotification(force = true)
            }
        }
    }

    /**
     * Ensures the peer-count observer coroutine is active. Called from both [onCreate] and
     * [onStartCommand] because Android can reuse the same Service instance if `ACTION_START`
     * arrives after `ACTION_STOP` before `onDestroy` completes.
     */
    private fun ensurePeerCountObserverRunning() {
        if (!::peerAvailabilityNotifier.isInitialized) return
        if (updateJob?.isActive != true) {
            updateJob = scope.launch {
                com.bitchat.android.services.AppStateStore.peers
                    .map { peers -> peers.distinct().size }
                    .distinctUntilChanged()
                    .collect { peerCount ->
                        peerAvailabilityNotifier.onPeerCountChanged(
                            peerCount = peerCount,
                            isAppInBackground = !ProcessLifecycleOwner.get()
                                .lifecycle
                                .currentState
                                .isAtLeast(Lifecycle.State.STARTED)
                        )
                        if (isInForeground) updateNotification(force = false)
                    }
            }
        }
        if (crewSharingJob?.isActive != true) {
            crewSharingJob = scope.launch {
                CrewSharingNotificationState.snapshot
                    .collect {
                        if (!isInForeground) return@collect
                        if (!canRunInBackground()) {
                            stopForegroundAndSelf()
                        } else {
                            updateNotification(force = true)
                        }
                    }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (StartupWipe.isIncompleteOnLaunch) {
            Log.w("MeshForegroundService", "Blocking service start command during incomplete panic wipe")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (isShuttingDown || shutdownCoordinator()?.isShuttingDown == true) {
            isShuttingDown = true
            // If started via startForegroundService(ACTION_START) while a quit is finishing,
            // satisfy Android's foreground promotion deadline immediately and ask the shutdown
            // coordinator to restart into a fresh process rather than reviving a half-torn-down one.
            if (intent?.action == ACTION_START) {
                if (!isInForeground && startForegroundCompat(buildNotification(0))) {
                    isInForeground = true
                }
                shutdownCoordinator()?.reopenAfterShutdown()
            }
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                // Stop mesh services cleanly; keep the foreground service alive in location-only
                // mode while Crew Mode live location sharing is still active.
                try { com.bitchat.android.services.MessageRouter.tryGetInstance()?.stopOutboxScheduler() } catch (_: Exception) { }
                try { unifiedMeshService?.stopServices() ?: meshService?.stopServices() } catch (_: Exception) { }
                try { MeshServiceHolder.clear() } catch (_: Exception) { }
                if (hasCrewSharingLease(this) && isInForeground) {
                    ensurePeerCountObserverRunning()
                    updateNotification(force = true)
                    return START_STICKY
                }
                updateJob?.cancel()
                updateJob = null
                crewSharingJob?.cancel()
                crewSharingJob = null
                try { stopForeground(true) } catch (_: Exception) { }
                clearMeshNotifications()
                isInForeground = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_QUIT -> {
                isShuttingDown = true
                com.bitchat.android.groups.GroupRuntime.tryGetInstance()?.stopAllCrewSharing()
                CrewSharingNotificationState.clear()
                updateJob?.cancel()
                updateJob = null
                crewSharingJob?.cancel()
                crewSharingJob = null
                try { com.bitchat.android.services.MessageRouter.tryGetInstance()?.stopOutboxScheduler() } catch (_: Exception) { }
                try { stopForeground(true) } catch (_: Exception) { }
                clearMeshNotifications()
                isInForeground = false
                if (unifiedMeshService == null) {
                    try { meshService?.stopServices() } catch (_: Exception) { }
                }
                // Fully stop all background activity, stop Tor (without changing setting), then kill the app
                shutdownCoordinator()?.requestFullShutdownAndKill(
                    app = application,
                    mesh = unifiedMeshService,
                    notificationManager = notificationManager,
                    stopForeground = {
                        scope.launch {
                            try { stopForeground(true) } catch (_: Exception) { }
                            isInForeground = false
                        }
                    },
                    stopService = {
                        scope.launch { stopSelf() }
                    }
                )
                return START_NOT_STICKY
            }
            ACTION_UPDATE_NOTIFICATION -> {
                if (isInForeground) {
                    updateNotification(force = true)
                }
            }
            ACTION_STOP_CREW_SHARING -> {
                com.bitchat.android.groups.GroupRuntime.tryGetInstance()?.stopAllCrewSharing()
                CrewSharingNotificationState.clear()
                if (isInForeground && hasMeshLease(this)) {
                    updateNotification(force = true)
                    return START_STICKY
                }
                if (isInForeground) {
                    try { stopForeground(true) } catch (_: Exception) { }
                    isInForeground = false
                }
                clearMeshNotifications()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            else -> { /* ACTION_START or null */ }
        }

        // ACTION_START comes from startForegroundService() on supported Android versions.
        // Android still expects promotion if the background preference changed during dispatch.
        val foregroundLaunch = intent?.action == ACTION_START
        val meshActive = hasMeshLease(this)
        // Promote before constructing transports, loading identity storage, or starting
        // mesh work. Android's foreground deadline includes time spent in onCreate().
        // Also when promoted already: a crew share that has just begun adds the location type.
        if (foregroundLaunch || (!isInForeground && canRunInBackground())) {
            val count = getUnifiedActivePeerCount()
            val sharing = CrewSharingNotificationState.snapshot.value
            val notification = buildNotification(count, sharing, meshRunning = meshActive)
            val promoted = startForegroundCompat(notification, sharing)
            if (!promoted && !isInForeground) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            isInForeground = true
            // Only what was actually shown, so that the update below retries what was not.
            if (promoted) {
                lastNotifiedPeerCount = count
                lastNotifiedMeshRunning = meshActive
                lastNotifiedSharing = sharing
            }
        }

        if (!isInForeground || !canRunInBackground()) {
            if (isInForeground) stopForeground(true)
            isInForeground = false
            clearMeshNotifications()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        ensurePeerCountObserverRunning()
        if (meshActive) {
            ensureMeshStarted()
        }
        updateNotification(force = true)
        return START_STICKY
    }

    private fun canRunInBackground(): Boolean =
        hasMeshLease(this) || hasCrewSharingLease(this)

    private fun stopForegroundAndSelf() {
        pendingNotificationJob?.cancel()
        pendingNotificationJob = null
        try { stopForeground(true) } catch (_: Exception) { }
        clearMeshNotifications()
        isInForeground = false
        lastNotifiedPeerCount = null
        lastNotifiedMeshRunning = null
        lastNotifiedSharing = CrewSharingSnapshot()
        lastNotificationUpdateAtMs = 0L
        stopSelf()
    }

    private fun ensureMeshStarted() {
        if (isShuttingDown || MeshServiceHolder.isPanicSuspended()) return
        try {
            com.bitchat.android.wifiaware.WifiAwareController.startIfPossible()
        } catch (e: Exception) {
            android.util.Log.e("MeshForegroundService", "Failed to ensure Wi-Fi Aware transport: ${e.message}")
        }

        try {
            android.util.Log.d("MeshForegroundService", "Ensuring mesh service is started")
            val service = MeshServiceHolder.getUnifiedOrCreate(applicationContext)
            service.startServices()
            try {
                com.bitchat.android.services.ContactDirectory.initialize(applicationContext) { service }
                com.bitchat.android.services.MessageRouter.getInstance(applicationContext, service)
            } catch (e: Exception) {
                android.util.Log.e("MeshForegroundService", "Failed to initialize message router: ${e.message}")
            }
        } catch (e: Exception) {
            android.util.Log.e("MeshForegroundService", "Failed to start mesh service: ${e.message}")
        }
    }

    private fun updateNotification(force: Boolean) {
        if (isShuttingDown) {
            clearMeshNotifications()
            return
        }
        val count = getUnifiedActivePeerCount()
        val meshActive = hasMeshLease(this)
        val sharing = CrewSharingNotificationState.snapshot.value
        val sharingChanged = sharing != lastNotifiedSharing
        val meshStateChanged = meshActive != lastNotifiedMeshRunning
        if (canRunInBackground()) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val peerCountChanged = meshActive && lastNotifiedPeerCount != count
            val peerCountShouldUpdate = meshActive &&
                shouldUpdateNotification(lastNotifiedPeerCount, count, nowMs, lastNotificationUpdateAtMs, minNotificationUpdateIntervalMs, force)
            if (sharingChanged || meshStateChanged || peerCountShouldUpdate) {
                pendingNotificationJob?.cancel()
                pendingNotificationJob = null
                if (startForegroundCompat(buildNotification(count, sharing, meshRunning = meshActive), sharing)) {
                    lastNotifiedPeerCount = count
                    lastNotifiedMeshRunning = meshActive
                    lastNotifiedSharing = sharing
                    lastNotificationUpdateAtMs = nowMs
                }
            } else if (peerCountChanged) {
                val remainingMs = (minNotificationUpdateIntervalMs - (nowMs - lastNotificationUpdateAtMs)).coerceAtLeast(1L)
                pendingNotificationJob?.cancel()
                pendingNotificationJob = scope.launch {
                    kotlinx.coroutines.delay(remainingMs)
                    if (isInForeground && !isShuttingDown) {
                        updateNotification(force = true)
                    }
                }
            }
        } else if (force) {
            // Nothing is left that keeps the service running.
            stopForegroundAndSelf()
        }
    }

    private fun clearMeshNotifications() {
        if (::notificationManager.isInitialized) {
            notificationManager.cancel(NOTIFICATION_ID)
        }
        if (::peerAvailabilityNotifier.isInitialized) {
            peerAvailabilityNotifier.clear()
        }
    }

    private fun getUnifiedActivePeerCount(): Int {
        return try {
            unifiedMeshService?.getActivePeerCount() ?: meshService?.getActivePeerCount() ?: 0
        } catch (_: Exception) {
            0
        }
    }

    internal fun buildNotification(
        activePeers: Int,
        sharing: CrewSharingSnapshot =
            CrewSharingNotificationState.snapshot.value,
        meshRunning: Boolean = true
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        // Action: Quit Bitchat
        val quitIntent = Intent(this, MeshForegroundService::class.java).apply { action = ACTION_QUIT }
        val quitPendingIntent = PendingIntent.getService(
            this, 1, quitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val title = getString(R.string.app_name)
        val baseContent = if (meshRunning || !sharing.isSharing) {
            getString(R.string.mesh_service_notification_content, activePeers)
        } else {
            getString(R.string.crew_service_notification_redacted)
        }
        val content = when {
            !sharing.isSharing -> baseContent
            meshRunning && sharing.activeCount == 1 && sharing.groupNames.size == 1 ->
                getString(R.string.mesh_service_notification_sharing_one, activePeers, sharing.groupNames.single())
            meshRunning && sharing.activeCount > 1 ->
                getString(R.string.mesh_service_notification_sharing_many, activePeers, sharing.activeCount)
            meshRunning ->
                getString(R.string.mesh_service_notification_sharing_generic, activePeers)
            sharing.activeCount == 1 && sharing.groupNames.size == 1 ->
                getString(R.string.crew_service_notification_sharing_one, sharing.groupNames.single())
            sharing.activeCount > 1 ->
                getString(R.string.crew_service_notification_sharing_many, sharing.activeCount)
            else ->
                getString(R.string.crew_service_notification_sharing_generic)
        }

        val publicVersion = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(baseContent)
            .setSmallIcon(R.drawable.ic_notification)
            .build()

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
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
            val stopSharingIntent = Intent(this, MeshForegroundService::class.java).apply {
                action = ACTION_STOP_CREW_SHARING
            }
            val stopSharingPendingIntent = PendingIntent.getService(
                this, 2, stopSharingIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_mylocation,
                getString(R.string.notification_action_stop_sharing),
                stopSharingPendingIntent
            )
        }

        return builder
            // Add an action button that appears when notification is expanded
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_action_quit_bitchat),
                quitPendingIntent
            )
            .build()
    }

    private fun startForegroundCompat(notification: Notification): Boolean =
        startForegroundCompat(
            notification,
            CrewSharingNotificationState.snapshot.value
        )

    private fun startForegroundCompat(
        notification: Notification,
        sharing: CrewSharingSnapshot
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = foregroundServiceTypes(
                meshActive = hasMeshLease(this),
                locationGranted = hasPreciseLocationPermission(this),
                isSharingLocation = sharing.isSharing || CrewFindForegroundState.usesLocation.value
            )
            try {
                startForeground(NOTIFICATION_ID, notification, type)
            } catch (e: SecurityException) {
                // Location cannot be added from the background; the mesh still can run without it.
                if ((type and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) != 0 &&
                    (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) != 0
                ) {
                    Log.i("MeshForegroundService", "Location foreground type unavailable; trying connected device")
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                } else {
                    throw e
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (_: SecurityException) {
        Log.i("MeshForegroundService", "Foreground promotion permission no longer available")
        false
    } catch (_: IllegalStateException) {
        Log.i("MeshForegroundService", "Foreground promotion deferred by system")
        false
    }

    override fun onDestroy() {
        pendingNotificationJob?.cancel()
        pendingNotificationJob = null
        updateJob?.cancel()
        updateJob = null
        crewSharingJob?.cancel()
        crewSharingJob = null
        // Cancel the service coroutine scope to prevent leaks
        try { serviceJob.cancel() } catch (_: Exception) { }
        // Best-effort ensure we are not marked foreground
        if (isInForeground) {
            try { stopForeground(true) } catch (_: Exception) { }
            isInForeground = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

internal fun shouldUpdateNotification(
    lastNotifiedCount: Int?,
    currentCount: Int,
    nowMs: Long,
    lastUpdatedAtMs: Long,
    minIntervalMs: Long,
    force: Boolean
): Boolean {
    if (lastNotifiedCount == currentCount) return false
    if (force || lastNotifiedCount == null) return true
    return (nowMs - lastUpdatedAtMs) >= minIntervalMs
}

/**
 * What the service tells Android it is doing. Location is part of it only while a crew share runs,
 * or the user lets a crew find them or helps others be found, so that nothing else can read it in
 * the background; Android 11 and older also need it to find peers there.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun foregroundServiceTypes(
    meshActive: Boolean,
    locationGranted: Boolean,
    isSharingLocation: Boolean,
    scanNeedsLocation: Boolean = NearbyPermissions.scanNeedsLocation
): Int {
    val location = if (locationGranted && (isSharingLocation || scanNeedsLocation)) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
    } else {
        0
    }
    // With neither, the service was started for something that has just ended; it still has to
    // promote itself once before it stops.
    val connectedDevice = if (meshActive || location == 0) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    } else {
        0
    }
    return connectedDevice or location
}
