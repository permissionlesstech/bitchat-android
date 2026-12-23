package com.bitchat.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.panic.StartupWipe
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MeshForegroundService : Service() {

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
        private const val CHANNEL_ID = "bitchat_mesh_service"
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

        private fun hasMeshLease(context: Context): Boolean =
            MeshServicePreferences.isBackgroundEnabled(true) &&
                hasBluetoothPermissionsStatic(context)

        private fun hasCrewSharingLease(context: Context): Boolean =
            com.bitchat.android.groups.CrewSharingNotificationState.snapshot.value.isSharing &&
                hasLocationPermissionStatic(context)

        private fun shouldStartAsForeground(context: Context): Boolean =
            hasMeshLease(context) || hasCrewSharingLease(context)

        private fun hasLocationPermissionStatic(ctx: Context): Boolean {
            val fine = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarse = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }

        private fun hasBluetoothPermissionsStatic(ctx: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.BLUETOOTH_ADVERTISE) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.BLUETOOTH_SCAN) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else {
                val fine = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val coarse = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                fine || coarse
            }
        }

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
    private var lastNotifiedSharing: com.bitchat.android.groups.CrewSharingSnapshot =
        com.bitchat.android.groups.CrewSharingSnapshot()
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
        createChannel()
        ensurePeerCountObserverRunning()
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
                com.bitchat.android.groups.CrewSharingNotificationState.snapshot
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
                com.bitchat.android.groups.CrewSharingNotificationState.clear()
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
                com.bitchat.android.groups.CrewSharingNotificationState.clear()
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
        if (!isInForeground && (foregroundLaunch || canRunInBackground())) {
            val count = getUnifiedActivePeerCount()
            val sharing = com.bitchat.android.groups.CrewSharingNotificationState.snapshot.value
            val notification = buildNotification(count, sharing, meshRunning = meshActive)
            if (!startForegroundCompat(notification, sharing)) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            isInForeground = true
            lastNotifiedPeerCount = count
            lastNotifiedMeshRunning = meshActive
            lastNotifiedSharing = sharing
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
        lastNotifiedSharing = com.bitchat.android.groups.CrewSharingSnapshot()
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
        val sharing = com.bitchat.android.groups.CrewSharingNotificationState.snapshot.value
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
                startForegroundCompat(buildNotification(count, sharing, meshRunning = meshActive), sharing)
                lastNotifiedPeerCount = count
                lastNotifiedMeshRunning = meshActive
                lastNotifiedSharing = sharing
                lastNotificationUpdateAtMs = nowMs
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
            pendingNotificationJob?.cancel()
            pendingNotificationJob = null
            // If disabled and forced, make sure to remove any prior foreground state
            try { stopForeground(false) } catch (_: Exception) { }
            clearMeshNotifications()
            isInForeground = false
            lastNotifiedPeerCount = null
            lastNotifiedMeshRunning = null
            lastNotifiedSharing = com.bitchat.android.groups.CrewSharingSnapshot()
            lastNotificationUpdateAtMs = 0L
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

    private fun hasAllRequiredPermissions(): Boolean {
        // For starting FGS with connectedDevice|dataSync, we need:
        // - Foreground service permissions (declared in manifest)
        // - One of the device-related permissions (we request BL perms at runtime)
        // POST_NOTIFICATIONS controls notification-drawer visibility, not FGS eligibility.
        return hasBluetoothPermissions()
    }

    private fun getUnifiedActivePeerCount(): Int {
        return try {
            unifiedMeshService?.getActivePeerCount() ?: meshService?.getActivePeerCount() ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_ADVERTISE) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_SCAN) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            // Prior to S, scanning requires location permissions
            val fine = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarse = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            fine || coarse
        }
    }

    internal fun buildNotification(
        activePeers: Int,
        sharing: com.bitchat.android.groups.CrewSharingSnapshot =
            com.bitchat.android.groups.CrewSharingNotificationState.snapshot.value,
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

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.mesh_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.mesh_service_channel_desc)
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun hasLocationPermission(): Boolean = hasLocationPermissionStatic(this)

    @android.annotation.SuppressLint("InlinedApi")
    internal fun foregroundServiceTypeForApi34(
        meshActive: Boolean,
        sharingActive: Boolean,
        hasBluetooth: Boolean,
        hasLocation: Boolean
    ): Int {
        var type = 0
        if (meshActive && hasBluetooth) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            // BLUETOOTH_SCAN is declared without neverForLocation, so Android 14+ requires
            // LOCATION alongside CONNECTED_DEVICE for background BLE scanning when location
            // permission is held (with SecurityException fallback to CONNECTED_DEVICE below).
            if (hasLocation) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        if (sharingActive && hasLocation) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        if (type == 0) {
            // Emergency promotion path when startForegroundService() was dispatched just before
            // a preference toggled off.
            type = when {
                hasBluetooth -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                hasLocation -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                else -> 0
            }
        }
        return type
    }

    private fun startForegroundCompat(notification: Notification): Boolean =
        startForegroundCompat(
            notification,
            com.bitchat.android.groups.CrewSharingNotificationState.snapshot.value
        )

    private fun startForegroundCompat(
        notification: Notification,
        sharing: com.bitchat.android.groups.CrewSharingSnapshot
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            val meshActive = hasMeshLease(this)
            val type = foregroundServiceTypeForApi34(
                meshActive = meshActive,
                sharingActive = sharing.isSharing,
                hasBluetooth = hasBluetoothPermissions(),
                hasLocation = hasLocationPermission()
            )
            if (type == 0) return false
            try {
                startForeground(NOTIFICATION_ID, notification, type)
            } catch (e: SecurityException) {
                // Fallback for cases where "While In Use" permission exists but background start is restricted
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
