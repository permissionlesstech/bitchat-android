package com.bitchat.android.mesh

import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.diagnostics.DebugSettingsManager

/** The local transports, and which of them reaches a peer right now. */
internal class MeshTransports(
    val bluetooth: BluetoothMeshService,
    /** The Wi-Fi Aware service while it runs. */
    val wifi: () -> MeshService?
) {
    fun isBleEnabled(): Boolean {
        return try {
            DebugSettingsManager.getInstance().bleEnabled.value
        } catch (_: Exception) {
            try { DebugPreferenceManager.getBleEnabled(true) } catch (_: Exception) { true }
        }
    }

    fun isBleConnected(peerID: String): Boolean {
        return try { bluetooth.getPeerInfo(peerID)?.isConnected == true } catch (_: Exception) { false }
    }

    fun isWifiConnected(peerID: String): Boolean {
        return try { wifi()?.getPeerInfo(peerID)?.isConnected == true } catch (_: Exception) { false }
    }

    fun isBleReady(peerID: String): Boolean {
        return isBleConnected(peerID) && hasEstablishedSessionOnBluetooth(peerID)
    }

    fun isWifiReady(peerID: String): Boolean {
        return try {
            val wifi = wifi()
            wifi?.getPeerInfo(peerID)?.isConnected == true && wifi.hasEstablishedSession(peerID)
        } catch (_: Exception) {
            false
        }
    }

    fun hasEstablishedSessionOnBluetooth(peerID: String): Boolean {
        return try { bluetooth.hasEstablishedSession(peerID) } catch (_: Exception) { false }
    }

    fun hasWifiConnectedPeers(): Boolean {
        return try {
            val wifi = wifi() ?: return false
            wifi.getActivePeerCount() > 0
        } catch (_: Exception) {
            false
        }
    }
}
