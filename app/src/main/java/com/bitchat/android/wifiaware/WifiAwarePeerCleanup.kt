package com.bitchat.android.wifiaware

import com.bitchat.android.mesh.MeshCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Drops a peer when no data path to it came up, or when its socket is gone. */
internal class WifiAwarePeerCleanup(
    private val scope: CoroutineScope,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val meshCore: MeshCore,
    private val publishSnapshot: () -> Unit
) {
    fun handleNetworkFailure(peerId: String) {
        scope.launch {
            if (!connectionTracker.isConnected(peerId)) {
                val canonicalPeerId = connectionTracker.canonicalPeerId(peerId)
                connectionTracker.disconnect(peerId)
                meshCore.removePeer(canonicalPeerId)
                if (canonicalPeerId != peerId) {
                    meshCore.removePeer(peerId)
                }
            }
        }
    }

    fun handlePeerDisconnection(initialId: String, socket: SyncedSocket?) {
        scope.launch {
            // Check if this socket is the current active one before nuking the session
            val currentSocket = connectionTracker.getSocketForPeer(initialId)
            val canonicalPeerId = connectionTracker.canonicalPeerId(initialId)
            if (currentSocket === socket) {
                connectionTracker.disconnect(initialId)
                meshCore.removePeer(canonicalPeerId)
                if (canonicalPeerId != initialId) {
                    meshCore.removePeer(initialId)
                }
            } else if (socket == null && currentSocket == null) {
                // Fallback: If we don't have a specific socket context but we are already disconnected, ensure cleanup
                connectionTracker.disconnect(initialId)
                meshCore.removePeer(canonicalPeerId)
                if (canonicalPeerId != initialId) {
                    meshCore.removePeer(initialId)
                }
            }
            // Else: socket replaced or inactive; do not remove peer/session, as a new socket has likely taken over
            publishSnapshot()
        }
    }
}
