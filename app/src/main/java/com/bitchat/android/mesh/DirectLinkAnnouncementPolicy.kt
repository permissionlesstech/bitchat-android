package com.bitchat.android.mesh

import com.bitchat.android.model.RoutedPacket

/**
 * Describes transport reachability learned from an already-validated ANNOUNCE.
 *
 * This is deliberately only a routing observation. Noise authenticates the peer independently and
 * is not restarted merely to associate the current transport link with that peer. The one
 * exception is [NoiseLinkAuthState]: a cached session that no current direct link has
 * authenticated is revalidated, at most once per link per minute.
 */
internal object DirectLinkAnnouncementPolicy {
    data class Observation(
        val peerID: String,
        val relayAddress: String,
        val ingressLinkID: String
    )

    fun observationFor(routed: RoutedPacket, maxTtl: UByte): Observation? {
        if (routed.packet.ttl != maxTtl) return null
        return Observation(
            peerID = routed.peerID ?: return null,
            relayAddress = routed.relayAddress ?: return null,
            ingressLinkID = routed.ingressLinkID ?: return null
        )
    }
}
