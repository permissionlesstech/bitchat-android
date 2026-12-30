package com.bitchat.android.mesh

import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.sync.GossipSyncManager

/** Where a [MeshCore] gets its gossip manager from, and who starts and stops it. */
sealed interface MeshGossipSource {
    /** The core creates the manager and runs it. */
    class Owned(val config: GossipSyncManager.ConfigProvider) : MeshGossipSource

    /** The manager belongs to another transport, which runs it. */
    class Shared(val manager: GossipSyncManager) : MeshGossipSource

    /** The manager is built from the core's own peers, and the caller runs it. */
    class Built(val create: (Peers) -> GossipSyncManager) : MeshGossipSource

    /** The peer knowledge a gossip manager may need. */
    class Peers internal constructor(
        val peerManager: PeerManager,
        /** The Ed25519 key a peer proved for a Noise static key, across restarts. */
        val authenticatedSigningKey: (noisePublicKey: ByteArray) -> ByteArray?
    )
}
