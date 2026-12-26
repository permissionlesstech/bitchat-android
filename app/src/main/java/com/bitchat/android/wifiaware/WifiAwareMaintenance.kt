package com.bitchat.android.wifiaware

import android.os.Build
import android.util.Log
import com.bitchat.android.mesh.bluetooth.PowerManager
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Reconnects to discovered peers, and restarts discovery sessions that stopped finding any. */
internal class WifiAwareMaintenance(
    private val state: WifiAwareServiceState,
    private val powerManager: PowerManager,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val directory: WifiAwarePeerDirectory,
    private val roles: WifiAwarePeerRoles,
    private val serverDataPath: WifiAwareServerDataPath,
    private val restartSession: (generation: Int) -> Unit
) {
    private val lastDiscoveryRefreshAt = AtomicLong(0L)

    fun onDiscoveryStarted(now: Long) = lastDiscoveryRefreshAt.set(now)

    /**
     * Periodic active maintenance: retries connections to discovered but unconnected peers.
     */
    suspend fun run(generation: Int) {
        // Scoped to the session: a restart can finish while this loop is in delay(), and
        // an isActive check alone would leave it running next to the new session's loop.
        while (state.isCurrentSession(generation)) {
            try {
                val schedule = powerManager.profile.value.wifiAware
                delay(schedule.connectionMaintenanceMs)
                if (!state.isCurrentSession(generation)) break

                maintain(schedule)
            } catch (e: CancellationException) {
                break
            } catch (e: Exception) {
                Log.e(TAG, "Error in connection maintenance: ${e.message}")
            }
        }
    }

    private fun maintain(schedule: PowerManager.WifiAwareSchedule) {
        val now = System.currentTimeMillis()
        directory.forgetStale(schedule.discoveryStaleMs, now, connectionTracker::isConnected)

        val recentDiscovered = directory.seenWithin(schedule.discoveryStaleMs, now)
        val disconnectedPeers = recentDiscovered.filter { peerId ->
            !connectionTracker.isConnected(peerId)
        }
        val reconnects = disconnectedPeers.map(::reconnect)

        val noActiveDataPath = connectionTracker.getConnectionCount() == 0 &&
            !connectionTracker.hasPendingDataPathRequest()
        if (noActiveDataPath) {
            val idleFor = now - directory.lastActivityAt
            when {
                Reconnect.NO_HANDLE in reconnects && Reconnect.ATTEMPTED !in reconnects -> {
                    refreshDiscoverySessions("missing peer handle", now)
                }
                recentDiscovered.isEmpty() && idleFor >= schedule.discoveryIdleRefreshMs -> {
                    refreshDiscoverySessions("idle discovery", now)
                }
            }
        }
    }

    private enum class Reconnect { ATTEMPTED, NO_HANDLE, NOT_NOW }

    /**
     * Aware discovery is not always symmetrical: subscribe handles can disappear while publish
     * handles still see the peer.
     */
    private fun reconnect(peerId: String): Reconnect {
        if (roles.amIServerFor(peerId)) {
            val handle = directory.publishHandleOf(peerId) ?: return Reconnect.NO_HANDLE
            if (!connectionTracker.isConnectionAttemptAllowed(peerId)) return Reconnect.NOT_NOW
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Reconnect.NOT_NOW
            serverDataPath.offerServerPathIfAppropriate(peerId, handle)
            return Reconnect.ATTEMPTED
        }

        // Use a subscribe-session-scoped handle. A publish-scoped handle would be
        // invalid for subscribeSession.sendMessage() and silently fail.
        val handle = directory.subscribeHandleOf(peerId) ?: return Reconnect.NO_HANDLE
        if (!connectionTracker.isConnectionAttemptAllowed(peerId)) return Reconnect.NOT_NOW
        roles.sendSubscribePing(peerId, handle, "maintenance")
        return Reconnect.ATTEMPTED
    }

    private fun refreshDiscoverySessions(reason: String, now: Long) {
        if (!state.isActive || state.isRecovering) return
        if (!WifiAwareController.enabled.value) return

        val lastRefresh = lastDiscoveryRefreshAt.get()
        val minRefreshMs = powerManager.profile.value.wifiAware.discoverySessionRefreshMinMs
        if ((now - lastRefresh) < minRefreshMs) return
        if (!lastDiscoveryRefreshAt.compareAndSet(lastRefresh, now)) return

        Log.i(TAG, "Refreshing Wi-Fi Aware discovery sessions ($reason)")
        restartSession(state.generation)
    }

    private companion object {
        const val TAG = "WifiAwareMaintenance"
    }
}
