package com.bitchat.android.wifiaware

import android.os.SystemClock
import com.bitchat.android.mesh.bluetooth.PowerManager
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the socket and the discovery handle of each connected peer alive. */
internal class WifiAwareKeepAlive(
    private val scope: CoroutineScope,
    private val powerManager: PowerManager,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val peerCleanup: WifiAwarePeerCleanup
) {
    /**
     * One coroutine per peer schedules both TCP and discovery deadlines. This avoids two
     * independently waking jobs while still adapting after every send to the latest profile.
     */
    fun start(
        socket: SyncedSocket,
        peerId: String,
        sendDiscovery: (Int) -> Unit
    ) {
        scope.launch {
            var discoveryMessageId = 0
            var nextTcpAt = 0L
            var nextDiscoveryAt = 0L
            while (connectionTracker.isConnected(peerId)) {
                val now = SystemClock.elapsedRealtime()
                val schedule = powerManager.profile.value.wifiAware

                if (now >= nextTcpAt) {
                    try {
                        socket.write(ByteArray(0))
                    } catch (_: IOException) {
                        peerCleanup.handlePeerDisconnection(peerId, socket)
                        break
                    }
                    nextTcpAt = now + schedule.tcpKeepAliveMs
                }

                if (now >= nextDiscoveryAt) {
                    try {
                        sendDiscovery(discoveryMessageId++)
                    } catch (_: Exception) {
                        // The TCP data path remains usable; discovery maintenance will recover its
                        // session independently without dropping this idle connection.
                    }
                    nextDiscoveryAt = now + schedule.discoveryKeepAliveMs
                }

                val nextWakeAt = minOf(nextTcpAt, nextDiscoveryAt)
                delay((nextWakeAt - SystemClock.elapsedRealtime()).coerceAtLeast(250L))
            }
        }
    }
}
