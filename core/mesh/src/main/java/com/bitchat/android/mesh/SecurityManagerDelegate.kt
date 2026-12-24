package com.bitchat.android.mesh

import com.bitchat.android.mesh.peer.PeerInfo

/**
 * Delegate interface for security manager callbacks
 */
interface SecurityManagerDelegate {
    fun onKeyExchangeCompleted(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        authenticatedSessionToken: ByteArray,
        directRelayAddress: String?,
        ingressLinkID: String?
    )
    fun sendHandshakeResponse(peerID: String, response: ByteArray)
    fun getPeerInfo(peerID: String): PeerInfo? // NEW: For signature verification
    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = null
    fun onHistoricalPeerMessageVerified(peerID: String) {}
    fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? = null
}
