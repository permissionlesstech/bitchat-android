package com.bitchat.android.services.routing

import com.bitchat.android.mesh.MeshService

/** Answers whether a peer is blocked and which transports can reach it right now. */
internal class PeerReachability(
    private val nostrReadyProvider: () -> Boolean,
    private val blockedPeerChecker: (peerID: String, mesh: MeshService) -> Boolean
) {
    fun isNostrReady(): Boolean = runCatching {
        nostrReadyProvider()
    }.getOrDefault(false)

    fun isPeerBlocked(peerID: String, currentMesh: MeshService): Boolean = runCatching {
        blockedPeerChecker(peerID, currentMesh)
    }.getOrDefault(false)

    fun isConnected(service: MeshService, peerID: String): Boolean {
        return try {
            service.getPeerInfo(peerID)?.isConnected == true
        } catch (_: Exception) {
            false
        }
    }

    fun isReady(service: MeshService, peerID: String): Boolean {
        return try {
            service.getPeerInfo(peerID)?.isConnected == true &&
                service.hasEstablishedSession(peerID)
        } catch (_: Exception) {
            false
        }
    }
}
