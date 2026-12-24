package com.bitchat.android.service

import android.app.Application
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.services.routing.MessageRouterAccess
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates a full application shutdown:
 * - Broadcasts force-finish to UI
 * - Stops mesh, relays, power manager, and Tor (without changing persisted setting)
 * - Flushes persistent gossip archive, conversations, and outbox, then clears in-memory AppState
 * - Terminates the process
 *
 * A shutdown that has started always ends the process because its teardown (PowerManager shutdown,
 * Tor off, disconnected relays) is irreversible. If the user reopens the app during the shutdown
 * window, [reopenAfterShutdown] records that intent so the shutdown finishes by cleanly restarting
 * the app in a fresh process via [ProcessRestarter] instead of leaving the old process half-dead.
 */
@Singleton
class AppShutdownCoordinator internal constructor(
    private val relayManager: Lazy<NostrRelayManager>,
    private val powerManager: Lazy<PowerManager>,
    private val restarter: Lazy<ProcessRestarter>,
    private val stopTor: suspend (Application) -> Unit,
    private val awaitConversations: suspend () -> Unit,
    private val clearAppState: () -> Unit,
    private val scope: CoroutineScope,
    private val killProcess: () -> Unit,
) {
    @Inject
    constructor(
        relayManager: Lazy<NostrRelayManager>,
        torManager: Lazy<ArtiTorManager>,
        powerManager: Lazy<PowerManager>,
        restarter: Lazy<ProcessRestarter>,
        routerAccess: MessageRouterAccess,
        appStateStore: Lazy<AppStateStore>,
    ) : this(
        relayManager = relayManager,
        powerManager = powerManager,
        restarter = restarter,
        stopTor = { _ -> torManager.get().shutdownForExit() },
        awaitConversations = {
            flushPersistentStateBeforeKill(routerAccess)
            try {
                appStateStore.get().awaitConversationPersistence()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
        },
        clearAppState = { appStateStore.get().clear() },
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
        killProcess = {
            try { Process.killProcess(Process.myPid()) } catch (_: Exception) { }
            try { Runtime.getRuntime().exit(0) } catch (_: Exception) { }
        },
    )

    private val lock = Any()
    private var shuttingDown = false
    private var endDecided = false
    private val reopened = CompletableDeferred<Unit>()

    val isShuttingDown: Boolean
        get() = synchronized(lock) { shuttingDown }

    /**
     * Called when the UI or service is opened. Returns false when no shutdown is in flight.
     * Otherwise marks that the user wants the app back and returns true so the caller does not
     * start work on the dying process; the shutdown will finish by restarting into a fresh process.
     */
    fun reopenAfterShutdown(): Boolean = synchronized(lock) {
        if (!shuttingDown) return false
        if (!endDecided) reopened.complete(Unit)
        true
    }

    internal companion object {
        internal suspend fun flushPersistentStateBeforeKill(routerAccess: MessageRouterAccess) {
            try {
                MeshServiceHolder.sharedGossipSyncManager?.persistNow()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
            try {
                MeshServiceHolder.awaitArchiveIdle()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
            currentCoroutineContext().ensureActive()
            try {
                routerAccess.current?.let { router ->
                    router.stopOutboxScheduler()
                    router.awaitPersistenceIdle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
        }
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
            try {
                val intent = android.content.Intent(com.bitchat.android.util.AppConstants.UI.ACTION_FORCE_FINISH)
                    .setPackage(app.packageName)
                app.sendBroadcast(intent, com.bitchat.android.util.AppConstants.UI.PERMISSION_FORCE_FINISH)
            } catch (_: Exception) { }

            // Schedule an immediate archive flush before tearing down transports so recent <60s
            // public #mesh messages are never lost on clean quit.
            try { MeshServiceHolder.sharedGossipSyncManager?.persistNow() } catch (_: Exception) { }

            try { mesh?.stopServices() } catch (_: Exception) { }
            try { relayManager.get().disconnect() } catch (_: Exception) { }
            try { powerManager.get().shutdown() } catch (_: Exception) { }

            val torStop = async {
                try {
                    stopTor(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { }
            }
            val conversationFlush = async {
                try {
                    awaitConversations()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { }
            }

            try { clearAppState() } catch (_: Exception) { }
            try { stopForeground() } catch (_: Exception) { }
            try { notificationManager.cancel(10001) } catch (_: Exception) { }

            // Always wait for pending conversation, gossip archive, and outbox writes. If the user
            // already reopened the app, do not stall up to 5s waiting for Tor's shutdown — process
            // exit stops Arti cleanly.
            withTimeoutOrNull(5_000) {
                try {
                    conversationFlush.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { }
                select {
                    torStop.onJoin { }
                    reopened.onJoin { }
                }
                delay(100)
            }

            val shouldRestart = synchronized(lock) {
                endDecided = true
                reopened.isCompleted
            }
            if (shouldRestart) {
                restarter.get().restart(reopenOnlyIfInFront = false)
            } else {
                try { stopService() } catch (_: Exception) { }
                killProcess()
            }
        }
    }
}
