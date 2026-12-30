package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.util.Log
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionManager
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionManagerDelegate
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Turns BLE links coming and going, and what arrives over them, into mesh events. */
internal class BluetoothLinkEvents(
    private val scope: CoroutineScope,
    private val meshCore: MeshCore,
    private val connectionManager: BluetoothConnectionManager,
    private val noiseDirectLink: NoiseDirectLinkCoordinator
) : BluetoothConnectionManagerDelegate {

    override fun onPacketReceived(
        packet: BitchatPacket,
        peerID: String,
        device: BluetoothDevice?,
        ingressLinkID: String
    ) {
        if (!isRunning()) return
        // The only place that counts an incoming packet for the debug graphs.
        try {
            DebugSettingsManager.getInstance().logIncoming(
                packet = packet,
                fromPeerID = peerID,
                fromNickname = null,
                fromDeviceAddress = device?.address,
                myPeerID = meshCore.myPeerID
            )
        } catch (_: Exception) { }
        meshCore.processIncoming(packet, peerID, device?.address, ingressLinkID)
    }

    override fun onDeviceConnected(device: BluetoothDevice, linkID: String?, isClient: Boolean) {
        if (!isRunning()) return
        scope.launch {
            Log.i(TAG, "Device connected: ${device.address}")
            delay(ANNOUNCE_DELAY_MS)
            meshCore.sendBroadcastAnnounce()
        }
        try {
            val address = device.address
            val peerID = linkID?.let { connectionManager.getObservedPeerForLink(address, it) }
                ?: connectionManager.getObservedPeerForAddress(address)
            val nickname = peerID?.let { meshCore.getPeerNickname(it) } ?: "unknown"
            DebugSettingsManager.getInstance()
                .logPeerConnection(peerID ?: "unknown", nickname, address, isInbound = !isClient)
        } catch (_: Exception) { }
    }

    /**
     * The connection tracker forgets the peer only when this exact link is still current, so
     * nothing is removed by address here: this may be the late callback of a replaced connection.
     */
    override fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?) {
        Log.i(TAG, "Device disconnected: ${device.address} (peerID: $peerID)")
        linkID?.let(noiseDirectLink::onLinkDisconnected)
        meshCore.refreshPeerList()
        if (peerID != null) removeUnlessBackSoon(peerID)
    }

    override fun onRSSIUpdated(deviceAddress: String, rssi: Int) {
        connectionManager.getObservedPeerForAddress(deviceAddress)?.let { peerID ->
            meshCore.updatePeerRSSI(peerID, rssi)
        }
    }

    /**
     * Drops the peer and its Noise session when neither a link nor any traffic returns within a
     * short grace period, instead of waiting for the 3-minute sweep of stale peers.
     */
    private fun removeUnlessBackSoon(peerID: String) {
        val disconnectedAt = System.currentTimeMillis()
        scope.launch {
            delay(AppConstants.Mesh.PEER_DISCONNECT_GRACE_MS)
            try {
                val isLinkBack = connectionManager.hasObservedPeer(peerID)
                val lastSeen = meshCore.getPeerInfo(peerID)?.lastSeen ?: 0L
                if (!isLinkBack && lastSeen <= disconnectedAt) {
                    Log.i(TAG, "Peer $peerID did not return after disconnect; removing peer and Noise session")
                    meshCore.removePeer(peerID)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Disconnect grace check failed for $peerID: ${e.message}")
            }
        }
    }

    private fun isRunning(): Boolean = meshCore.isActive && !meshCore.isTerminated

    private companion object {
        const val TAG = "BluetoothLinkEvents"

        /** Lets the services of a new link get ready. */
        const val ANNOUNCE_DELAY_MS = 200L
    }
}
