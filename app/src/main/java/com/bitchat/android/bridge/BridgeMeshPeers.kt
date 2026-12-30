package com.bitchat.android.bridge

import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.service.MeshServiceHolder

/** Mesh peers that can act as a gateway or bridge for us. */
internal object BridgeMeshPeers {
    fun currentMesh(): MeshService? = MeshServiceHolder.unifiedMeshService

    fun connectedPeersWith(capability: PeerCapabilities): List<String> {
        val mesh = currentMesh() ?: return emptyList()
        return mesh.getPeerNicknames().keys
            .asSequence()
            .mapNotNull { mesh.getPeerInfo(it) }
            .filter {
                it.isConnected &&
                    it.hasVerifiedAnnouncement &&
                    it.capabilities?.contains(capability) == true
            }
            .map { it.id }
            .toList()
    }

    /** Precision-6 cell advertised by a reachable bridge peer. */
    fun advertisedBridgeCell(): String? {
        val mesh = currentMesh() ?: return null
        return mesh.getPeerNicknames().keys
            .asSequence()
            .mapNotNull { mesh.getPeerInfo(it) }
            .filter {
                it.isConnected &&
                    it.hasVerifiedAnnouncement &&
                    it.capabilities?.contains(PeerCapabilities.BRIDGE) == true
            }
            .mapNotNull { GeohashValidation.canonicalBridgeCell(it.bridgeGeohash) }
            .firstOrNull()
    }
}
