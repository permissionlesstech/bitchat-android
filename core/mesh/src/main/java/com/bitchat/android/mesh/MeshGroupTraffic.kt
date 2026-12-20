package com.bitchat.android.mesh

import com.bitchat.android.identity.scope.IdentityScoped
import javax.inject.Inject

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

/**
 * Where the mesh transports of one identity hand private-group traffic. The groups runtime of the
 * same identity sets [handler]; the transports take this from the identity graph.
 */
@IdentityScoped
class MeshGroupTraffic @Inject constructor() {
    /** Null until the groups runtime starts, and in apps without private groups, such as Wear. */
    @Volatile
    var handler: MeshGroupTrafficHandler? = null
}
