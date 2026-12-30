package com.bitchat.android.mesh.peer

import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.PeerInfo

/**
 * Reconciles peer state across BLE and Wi-Fi Aware when both transports know the same peer.
 *
 * [primary] keeps ownership of static/Noise-authenticated capabilities and connection preference.
 * When [secondary] is connected and holds a verified announcement proving the exact same Noise
 * and Ed25519 keys, fresher dynamic bridge/gateway state (GATEWAY | BRIDGE bits and TLV 0x06
 * rendezvous cell) is folded into the returned [PeerInfo] so neither transport silently hides
 * runtime bridge/gateway toggles.
 */
fun mergeTransportPeerInfo(primary: PeerInfo?, secondary: PeerInfo?): PeerInfo? {
    if (primary == null) return secondary
    if (secondary == null || !secondary.isConnected || !secondary.hasVerifiedAnnouncement) {
        return primary
    }
    val primaryNoise = primary.noisePublicKey
    val secondaryNoise = secondary.noisePublicKey
    val primarySigning = primary.signingPublicKey
    val secondarySigning = secondary.signingPublicKey
    val sameVerifiedIdentity =
        primaryNoise != null && secondaryNoise != null && primaryNoise.contentEquals(secondaryNoise) &&
            primarySigning != null && secondarySigning != null && primarySigning.contentEquals(secondarySigning)
    if (!sameVerifiedIdentity) return primary

    // Primary only has Noise PEER_STATE so far, while secondary already verified a matching ANNOUNCE.
    if (!primary.hasVerifiedAnnouncement) {
        val primaryCaps = primary.capabilities
        val secondaryCaps = secondary.capabilities
        val mergedCaps = when {
            primaryCaps == null && secondaryCaps == null -> null
            else -> (primaryCaps ?: PeerCapabilities.NONE)
                .withDynamicRuntimeFrom(secondaryCaps)
        }
        return primary.copy(
            nickname = if (primary.isVerifiedNickname) primary.nickname else secondary.nickname,
            isVerifiedNickname = primary.isVerifiedNickname || secondary.isVerifiedNickname,
            capabilities = mergedCaps,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementNoisePublicKey = secondary.verifiedAnnouncementNoisePublicKey?.copyOf(),
            bridgeGeohash = secondary.bridgeGeohash,
            verifiedAnnouncementAtMs = secondary.verifiedAnnouncementAtMs
        )
    }

    // Both transports have verified announcements for the same identity: prefer the fresher
    // announcement's dynamic runtime bridge/gateway bits and rendezvous cell (supports both ON and OFF).
    if (secondary.verifiedAnnouncementAtMs > primary.verifiedAnnouncementAtMs) {
        val primaryCaps = primary.capabilities
        val secondaryCaps = secondary.capabilities
        val mergedCaps = when {
            primaryCaps == null && secondaryCaps == null -> null
            else -> (primaryCaps ?: PeerCapabilities.NONE)
                .replacingDynamicRuntimeFrom(secondaryCaps)
        }
        return primary.copy(
            capabilities = mergedCaps,
            bridgeGeohash = secondary.bridgeGeohash,
            verifiedAnnouncementAtMs = secondary.verifiedAnnouncementAtMs
        )
    }

    // Equal/unset timestamps (e.g. legacy callers): preserve dynamic runtime bits and cell if primary lacks them.
    if (primary.verifiedAnnouncementAtMs == 0L && secondary.verifiedAnnouncementAtMs == 0L) {
        val primaryCaps = primary.capabilities
        val mergedCaps = primaryCaps?.withDynamicRuntimeFrom(secondary.capabilities)
            ?: secondary.capabilities
        val mergedCell = primary.bridgeGeohash ?: secondary.bridgeGeohash
        if (mergedCaps != primaryCaps || mergedCell != primary.bridgeGeohash) {
            return primary.copy(
                capabilities = mergedCaps,
                bridgeGeohash = mergedCell
            )
        }
    }

    return primary
}
