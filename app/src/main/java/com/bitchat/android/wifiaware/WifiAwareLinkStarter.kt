package com.bitchat.android.wifiaware

import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.MeshGroupTraffic
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Brings the mesh up on a freshly connected socket, whichever side opened the data path. */
internal class WifiAwareLinkStarter(
    private val myPeerID: String,
    private val scope: CoroutineScope,
    private val listenerExec: ExecutorService,
    private val meshCore: MeshCore,
    private val ingress: WifiAwareIngress,
    private val keepAlive: WifiAwareKeepAlive
) {
    /** [sendDiscovery] sends an empty discovery message with the given ID to the peer. */
    fun start(socket: SyncedSocket, peerId: String, sendDiscovery: (Int) -> Unit) {
        try { meshCore.addOrUpdatePeer(peerId, peerId) } catch (_: Exception) {}
        listenerExec.execute { ingress.listenToPeer(socket, peerId) }
        keepAlive.start(socket, peerId, sendDiscovery)

        // Kick off Noise handshake for this logical peer
        if (myPeerID < peerId) {
            meshCore.initiateNoiseHandshake(peerId)
        }
        // Ensure fast presence even before handshake settles
        scope.launch {
            delay(150)
            meshCore.sendBroadcastAnnounce()
            MeshGroupTraffic.handler?.onLinkReady()
        }
    }
}
