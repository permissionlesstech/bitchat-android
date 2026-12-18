package com.bitchat.android.mesh

/**
 * Receives private-group traffic from every mesh transport.
 *
 * Registered for the whole process rather than through [MeshDelegate], which is detached while
 * the app is in the background. Group keys and messages must not be lost then.
 */
interface MeshGroupTrafficHandler {
    /** [remoteStaticKey] is the Noise key that authenticated the session. */
    fun onGroupInvite(remoteStaticKey: ByteArray, payload: ByteArray)
    fun onGroupKeyUpdate(remoteStaticKey: ByteArray, payload: ByteArray)
    fun onGroupMessage(payload: ByteArray)
    /** A Noise session with this peer is up and their capabilities are settled. */
    fun onPeerReady(peerID: String)
}

object MeshGroupTraffic {
    /** Null in apps without private groups, such as Wear, which only relay group messages. */
    @Volatile
    var handler: MeshGroupTrafficHandler? = null
}
