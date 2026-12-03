package com.bitchat.android.service

import android.app.Application
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.identity.scope.CurrentIdentity
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.services.AppStateStore
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Coordinates a full application shutdown:
 * - Stop mesh cleanly
 * - Stop Tor without changing persistent setting
 * - Clear in-memory AppState
 * - Stop foreground service/notification
 * - End the process after completion or after a 5s timeout
 *
 * A shutdown that has started always ends the process. The teardown cannot be taken back (the
 * power manager refuses to start again, Tor is off while its setting says on, the relays are
 * disconnected, the timelines are gone), so the app being opened during the wait does not keep
 * this process: [reopenAfterShutdown] makes the shutdown end in a restart, and the app comes up in
 * a new process that starts everything from the stored settings.
 */
@Singleton
class AppShutdownCoordinator internal constructor(
    // Lazy or Provider: shutdown is the only place any is touched, so building the coordinator constructs none.
    private val relayManager: Lazy<NostrRelayManager>,
    private val torManager: Lazy<ArtiTorManager>,
    private val powerManager: Lazy<PowerManager>,
    private val appStateStore: Provider<AppStateStore>,
    private val restarter: Lazy<ProcessRestarter>,
    private val scope: CoroutineScope,
    private val killProcess: () -> Unit,
) {
    @Inject
    constructor(
        relayManager: Lazy<NostrRelayManager>,
        torManager: Lazy<ArtiTorManager>,
        powerManager: Lazy<PowerManager>,
        @CurrentIdentity appStateStore: Provider<AppStateStore>,
        restarter: Lazy<ProcessRestarter>,
    ) : this(
        relayManager = relayManager,
        torManager = torManager,
        powerManager = powerManager,
        appStateStore = appStateStore,
        restarter = restarter,
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
        killProcess = {
            try { Process.killProcess(Process.myPid()) } catch (_: Exception) { }
            try { System.exit(0) } catch (_: Exception) { }
        },
    )

    private val lock = Any()

    // Set once and never cleared: this process does not come back from a shutdown.
    private var shuttingDown = false

    // How the shutdown ends, fixed under the lock when its wait is over.
    private var endDecided = false
    private val reopened = CompletableDeferred<Unit>()

    /**
     * Called when the app is opened or its service is started. Returns false when no shutdown is
     * under way. Otherwise returns true: the process is ending, the caller starts nothing on it,
     * and the shutdown ends by starting the app again instead of only killing the process.
     *
     * A call after the shutdown has already chosen to kill still returns true; the process is gone
     * a moment later and the next open is a normal cold start.
     */
    fun reopenAfterShutdown(): Boolean = synchronized(lock) {
        if (!shuttingDown) return false
        if (!endDecided) reopened.complete(Unit)
        true
    }

    fun requestFullShutdownAndKill(
        app: Application,
        mesh: MeshService?,
        notificationManager: NotificationManagerCompat,
        stopForeground: () -> Unit,
        stopService: () -> Unit
    ) {
        synchronized(lock) {
            if (shuttingDown) return
            shuttingDown = true
        }
        scope.launch {
            // Signal UI to finish gracefully before the process ends
            try {
                val intent = android.content.Intent(com.bitchat.android.util.AppConstants.UI.ACTION_FORCE_FINISH)
                    .setPackage(app.packageName)
                app.sendBroadcast(intent, com.bitchat.android.util.AppConstants.UI.PERMISSION_FORCE_FINISH)
            } catch (_: Exception) { }

            // Stop mesh (best-effort)
            try { mesh?.stopServices() } catch (_: Exception) { }
            try { relayManager.get().disconnect() } catch (_: Exception) { }
            try { powerManager.get().shutdown() } catch (_: Exception) { }

            // Stop Tor temporarily (do not change user setting)
            val torProvider = torManager.get()
            val torStop = async {
                try { torProvider.applyMode(app, TorMode.OFF) } catch (_: Exception) { }
            }
            val conversationFlush = async {
                try {
                    appStateStore.get().awaitConversationPersistence()
                } catch (_: Exception) { }
            }

            // Clear AppState in-memory store
            try { appStateStore.get().clear() } catch (_: Exception) { }

            // Stop foreground and clear notification
            try { stopForeground() } catch (_: Exception) { }
            try { notificationManager.cancel(10001) } catch (_: Exception) { }

            // Wait up to 5 seconds for shutdown tasks. The pending writes are always waited for.
            // Tor's stop is not when the app is waiting to start again: the process exit ends it.
            withTimeoutOrNull(5000) {
                try { conversationFlush.await() } catch (_: Exception) { }
                select {
                    torStop.onJoin { }
                    reopened.onJoin { }
                }
                delay(100)
            }

            val restart = synchronized(lock) {
                endDecided = true
                reopened.isCompleted
            }
            if (restart) {
                // The service is left to die with the process: a start that arrived during the
                // shutdown was not promoted, and stopping such a service is an error to the system.
                // The app was just opened, so it is wanted back whatever is in front right now.
                restarter.get().restart(reopenOnlyIfInFront = false)
            } else {
                try { stopService() } catch (_: Exception) { }
                killProcess()
            }
        }
    }
}
