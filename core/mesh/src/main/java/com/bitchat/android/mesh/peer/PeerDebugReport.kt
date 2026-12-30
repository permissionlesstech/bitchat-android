package com.bitchat.android.mesh.peer

import com.bitchat.android.model.PeerInfo

/** Human-readable dump of the peers [PeerManager] currently tracks. */
internal class PeerDebugReport(
    private val peers: Map<String, PeerInfo>,
    private val activePeerIDs: () -> List<String>,
    private val isPeerDirectlyConnected: (peerID: String) -> Boolean,
    private val rssi: Map<String, Int>,
    private val announcedPeers: List<String>,
    private val announcedToPeers: List<String>
) {
    fun peers(addressPeerMap: Map<String, String>?): String {
        val now = System.currentTimeMillis()
        val activeIds = activePeerIDs().toSet()
        return buildString {
            appendLine("=== Peer Manager Debug Info ===")
            appendLine("Active Peers: ${activeIds.size}")
            peers.forEach { (peerID, storedInfo) ->
                // Use dynamic direct status for debug log accuracy
                val isDirect = isPeerDirectlyConnected(peerID)
                val info = if (storedInfo.isDirectConnection != isDirect) storedInfo.copy(isDirectConnection = isDirect) else storedInfo

                val timeSince = (now - info.lastSeen) / 1000
                val rssi = rssi[peerID]?.let { "${it} dBm" } ?: "No RSSI"
                val deviceAddress = addressPeerMap?.entries?.find { it.value == peerID }?.key
                val addressInfo = deviceAddress?.let { " [Device: $it]" } ?: " [Device: Unknown]"
                val status = if (activeIds.contains(peerID)) "ACTIVE" else "INACTIVE"
                val direct = if (info.isDirectConnection) "DIRECT" else "ROUTED"
                appendLine("  - $peerID (${info.nickname})$addressInfo - $status/$direct, last seen ${timeSince}s ago, RSSI: $rssi")
            }
            appendLine("Announced Peers: ${announcedPeers.size}")
            appendLine("Announced To Peers: ${announcedToPeers.size}")
        }
    }

    fun deviceAddressesAndPeers(addressPeerMap: Map<String, String>): String {
        return buildString {
            appendLine("=== Device Address to Peer Mapping ===")
            if (addressPeerMap.isEmpty()) {
                appendLine("No device address mappings available")
            } else {
                addressPeerMap.forEach { (deviceAddress, peerID) ->
                    val info = peers[peerID]
                    val nickname = info?.nickname ?: "Unknown"
                    val status = if (info?.isConnected == true) "ACTIVE" else "INACTIVE"
                    appendLine("  Device: $deviceAddress -> Peer: $peerID ($nickname) [$status]")
                }
            }
            appendLine()
            appendLine(peers(addressPeerMap))
        }
    }
}
