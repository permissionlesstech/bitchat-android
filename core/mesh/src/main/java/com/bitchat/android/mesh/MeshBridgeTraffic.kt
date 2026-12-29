package com.bitchat.android.mesh

import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities

/**
 * Send-time privacy policy snapshot captured synchronously when a public mesh message is accepted.
 *
 * Carrying this snapshot across asynchronous send coroutines guarantees that enabling the bridge
 * later cannot authorize an earlier nearby-only message, while disabling it later still blocks
 * publication.
 */
enum class BridgeOutboundPolicy {
    ALLOWED,
    DENIED;

    fun permitsPublication(current: BridgeOutboundPolicy): Boolean =
        this == ALLOWED && current == ALLOWED

    companion object {
        fun capture(enabled: Boolean, nearbyOnly: Boolean): BridgeOutboundPolicy =
            if (enabled && !nearbyOnly) ALLOWED else DENIED
    }
}

/**
 * Process-wide hook between mesh transports and the phone's bridge/gateway runtime.
 *
 * Mirrors [MeshGroupTraffic]: Wear OS leaves [handler] null so watches never advertise gateway or
 * bridge capabilities while still relaying unknown/broadcast carriers normally.
 */
interface MeshBridgeTrafficHandler {
    /** Extra runtime capability bits (e.g. GATEWAY | BRIDGE) to OR into local announcements. */
    fun runtimeCapabilities(): PeerCapabilities

    /** Active precision-6 bridge rendezvous cell for announcement TLV 0x06, or null when inactive. */
    fun advertisedBridgeCell(): String?

    /** Captures the current outbound bridge policy synchronously at send time. */
    fun captureOutboundPolicy(): BridgeOutboundPolicy

    /** Called when this device broadcasts a plain public `#mesh` message over radio. */
    fun onOutgoingPublicMeshMessage(
        content: String,
        senderPeerID: String,
        timestampMs: Long,
        nickname: String?,
        policyAtSend: BridgeOutboundPolicy
    )

    /** Called only after a public broadcast radio message's Ed25519 signature has been verified. */
    fun onAuthenticatedRadioMessage(stableMessageID: String)

    /** Called after a peer's signed identity announcement has been verified and applied. */
    fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement)

    /**
     * Verifies and handles an incoming `NOSTR_CARRIER` (0x28) payload.
     *
     * Suspends through bounded structural, kind, canonical geohash, freshness, and Schnorr
     * signature verification and returns true only when verification succeeds so the packet
     * processor never relays forged/malformed carriers.
     */
    suspend fun onNostrCarrier(payload: ByteArray, fromPeerID: String, directedToUs: Boolean): Boolean

    /**
     * Verifies a directed `NOSTR_CARRIER` (0x28) addressed to another peer before mesh relay.
     *
     * Suspends through the same bounded queue, structural, kind, canonical geohash, freshness,
     * tag-matching, and Schnorr verification checks as [onNostrCarrier], without depositing,
     * publishing, or injecting locally.
     */
    suspend fun verifyDirectedNostrCarrierForRelay(payload: ByteArray, fromPeerID: String): Boolean
}

object MeshBridgeTraffic {
    /** Null on builds without bridge/gateway support (such as Wear OS). */
    @Volatile
    var handler: MeshBridgeTrafficHandler? = null

    /** Merges static [base] capabilities with any active runtime bridge/gateway bits. */
    fun effectiveCapabilities(base: PeerCapabilities): PeerCapabilities {
        val extra = handler?.runtimeCapabilities() ?: PeerCapabilities.NONE
        return if (extra.rawValue == 0L) base else PeerCapabilities(base.rawValue or extra.rawValue)
    }
}
