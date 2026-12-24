package com.bitchat.android.mesh.peer

import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.PeerInfo

/** Identity and capabilities to apply to a live peer. */
internal class PeerIdentityUpdate(
    val peerID: String,
    val nickname: String,
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
    val isVerified: Boolean,
    val capabilities: PeerCapabilities?,
    val hasVerifiedAnnouncement: Boolean,
    val verifiedAnnouncementNoisePublicKey: ByteArray?,
    val bridgeGeohash: String?,
    val verifiedAnnouncementAtMs: Long
) {
    /** The peer after this update. Signed state from an older announcement never replaces newer state. */
    fun applyTo(existing: PeerInfo?, now: Long): PeerInfo {
        val newerState = existing?.takeIf(::isOlderThanAnnouncementOf)
        return PeerInfo(
            id = peerID,
            nickname = if (newerState != null) newerState.nickname else nickname,
            isConnected = true,
            isDirectConnection = existing?.isDirectConnection ?: false,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingPublicKey,
            isVerifiedNickname = isVerified,
            lastSeen = now,
            capabilities = if (newerState != null) newerState.capabilities else capabilities,
            hasVerifiedAnnouncement = hasVerifiedAnnouncement,
            verifiedAnnouncementNoisePublicKey = verifiedAnnouncementNoisePublicKey?.copyOf(),
            bridgeGeohash = if (newerState != null) newerState.bridgeGeohash else bridgeGeohash,
            verifiedAnnouncementAtMs = newerState?.verifiedAnnouncementAtMs ?: verifiedAnnouncementAtMs
        )
    }

    private fun isOlderThanAnnouncementOf(existing: PeerInfo): Boolean =
        hasVerifiedAnnouncement &&
            existing.hasVerifiedAnnouncement &&
            existing.noisePublicKey.contentEquals(noisePublicKey) &&
            existing.signingPublicKey.contentEquals(signingPublicKey) &&
            verifiedAnnouncementAtMs > 0L &&
            verifiedAnnouncementAtMs < existing.verifiedAnnouncementAtMs
}

/** Whether replacing [existing] with [updated] is worth a peer list update. */
internal fun peerListChanges(existing: PeerInfo?, updated: PeerInfo): Boolean {
    if ((existing?.isVerifiedNickname == true) != updated.isVerifiedNickname) return true
    if (existing == null) return false
    return existing.nickname != updated.nickname ||
        !existing.noisePublicKey.contentEquals(updated.noisePublicKey) ||
        !existing.signingPublicKey.contentEquals(updated.signingPublicKey) ||
        !existing.isConnected ||
        existing.capabilities != updated.capabilities ||
        existing.hasVerifiedAnnouncement != updated.hasVerifiedAnnouncement ||
        existing.bridgeGeohash != updated.bridgeGeohash
}

/** The peer after its Noise session proved [state]; only a matching announcement keeps its fields. */
internal fun authenticatedPeerInfo(
    peerID: String,
    authenticatedNoisePublicKey: ByteArray,
    state: AuthenticatedPeerState,
    existing: PeerInfo?,
    now: Long
): PeerInfo {
    val announcementMatchesAuthenticatedState = existing?.hasVerifiedAnnouncement == true &&
        existing.verifiedAnnouncementNoisePublicKey?.contentEquals(authenticatedNoisePublicKey) == true &&
        existing.signingPublicKey?.contentEquals(state.signingPublicKey) == true
    val effectiveCapabilities = if (announcementMatchesAuthenticatedState) {
        // Static capabilities come authoritatively from authenticated Noise PEER_STATE, while
        // dynamic runtime capabilities (GATEWAY | BRIDGE) already signed in a matching
        // verified ANNOUNCE are preserved when PEER_STATE omits them (e.g. cross-platform
        // peers or runtime toggles occurring around session establishment).
        state.capabilities.withDynamicRuntimeFrom(existing.capabilities)
    } else {
        state.capabilities
    }
    return PeerInfo(
        id = peerID,
        // A copied-static preannouncement cannot retain its attacker-chosen display name once
        // authenticated peer state proves a different Ed key.
        nickname = existing?.nickname?.takeIf { announcementMatchesAuthenticatedState } ?: peerID,
        isConnected = true,
        isDirectConnection = existing?.isDirectConnection ?: false,
        noisePublicKey = authenticatedNoisePublicKey.copyOf(),
        signingPublicKey = state.signingPublicKey.copyOf(),
        isVerifiedNickname = existing?.isVerifiedNickname == true && announcementMatchesAuthenticatedState,
        lastSeen = now,
        capabilities = effectiveCapabilities,
        hasVerifiedAnnouncement = announcementMatchesAuthenticatedState,
        verifiedAnnouncementNoisePublicKey = authenticatedNoisePublicKey.copyOf()
            .takeIf { announcementMatchesAuthenticatedState },
        bridgeGeohash = existing?.bridgeGeohash?.takeIf { announcementMatchesAuthenticatedState },
        verifiedAnnouncementAtMs = existing?.verifiedAnnouncementAtMs
            ?.takeIf { announcementMatchesAuthenticatedState } ?: 0L
    )
}
