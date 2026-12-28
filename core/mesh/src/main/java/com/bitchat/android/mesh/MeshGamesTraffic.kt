package com.bitchat.android.mesh

import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities

/**
 * Process-wide hook between mesh transports and the phone's Mesh Games runtime.
 *
 * Mirrors [MeshGroupTraffic] and [MeshBridgeTraffic]: Wear OS leaves [handler] null in v1 so
 * watches never advertise `MPM_GAMES` while still relaying valid `GAME_BROADCAST` frames.
 */
interface MeshGamesTrafficHandler {
    /** Extra runtime capability bit ([PeerCapabilities.MPM_GAMES]) when games runtime is active. */
    fun runtimeCapabilities(): PeerCapabilities = PeerCapabilities.MPM_GAMES

    /** Called when an authenticated Noise `GAME_SIGNAL` (`0x22`) payload arrives from [peerID]. */
    fun onGameSignal(
        peerID: String,
        remoteStaticKey: ByteArray,
        payload: ByteArray,
        timestampMs: Long
    )

    /**
     * Called when a verified signed `GAME_BROADCAST` (`0x2E`) packet arrives.
     * [hopCount] is `MAX_TTL - packet.ttl`, clamped to `>= 0`.
     */
    fun onGameBroadcast(
        peerID: String,
        payload: ByteArray,
        hopCount: Int,
        timestampMs: Long
    ): Boolean

    /** Called after a peer's Noise session is established and authenticated capabilities settle. */
    fun onPeerReady(peerID: String)

    /** Called after a peer's signed identity announcement has been verified and applied. */
    fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement)
}

object MeshGamesTraffic {
    /** Null on builds without Mesh Games runtime (such as Wear OS in v1). */
    @Volatile
    var handler: MeshGamesTrafficHandler? = null

    /** Merges static/bridge capabilities with `MPM_GAMES` when the games runtime is registered. */
    fun effectiveCapabilities(base: PeerCapabilities): PeerCapabilities {
        val extra = handler?.runtimeCapabilities() ?: PeerCapabilities.NONE
        return if (extra.rawValue == 0L) base else PeerCapabilities(base.rawValue or extra.rawValue)
    }
}
