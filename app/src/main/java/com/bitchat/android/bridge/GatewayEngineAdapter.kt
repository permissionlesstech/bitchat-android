package com.bitchat.android.bridge

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.protocol.NostrEvent

/** Connects [GatewayEngine] to relays, mesh, location channels and Place Feed. */
internal class GatewayEngineAdapter(
    private val gate: BridgeGate,
    private val relays: BridgeRelays,
    private val locationChannels: () -> LocationChannelManager
) : GatewayEngine.Dependencies {
    override fun publishToGeohashRelays(event: NostrEvent, geohash: String): Boolean {
        if (gate.panicQuiesced || !gate.enabled) return false
        return relays.manager.sendEventToGeohash(
            event = event,
            geohash = geohash,
            includeDefaults = false,
            nRelays = BridgeRelays.GEOHASH_RELAY_COUNT,
            liveLocationToken = null,
            fallbackToDefaults = false,
            owner = BridgeRelays.OWNER_BRIDGE,
            deliveryGuard = { !gate.panicQuiesced && gate.enabled },
            ephemeral = true
        )
    }

    override fun broadcastCarrierToMesh(payload: ByteArray) {
        BridgeMeshPeers.currentMesh()?.sendNostrCarrier(payload, recipientPeerID = null)
    }

    override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
        if (gate.panicQuiesced) return false
        return BridgeMeshPeers.currentMesh()?.sendNostrCarrier(payload, recipientPeerID = peerId) == true
    }

    override fun availableGatewayPeers(): List<String> = BridgeMeshPeers.connectedPeersWith(PeerCapabilities.GATEWAY)

    override fun isRelaysConnected(): Boolean = relays.manager.isConnected.value

    override fun currentGeohash(): String? = runCatching {
        (locationChannels().selectedChannel.value as? ChannelID.Location)?.channel?.geohash
    }.getOrNull()

    override fun injectInboundGeohashEvent(event: NostrEvent, geohash: String) {
        NostrBackgroundRuntime.injectGatewayGeohashEvent(event, geohash)
    }

    override fun activePlaceFeedGeohashes(): Set<String> =
        PlaceFeedManager.tryGetInstance()?.activeGatewayGeohashes().orEmpty()

    override fun injectInboundPlaceFeedEvent(event: NostrEvent, geohash: String) {
        PlaceFeedManager.tryGetInstance()?.injectGatewayEvent(
            event = event,
            geohash = geohash,
            signatureAlreadyVerified = true
        )
    }

    override fun acceptsLiveLocationToken(token: Long): Boolean =
        LiveLocationPrivacyGate.accepts(token)

    override fun runWithLiveLocationConsent(
        liveLocationToken: Long?,
        action: () -> Boolean
    ): Boolean = gate.runWithLiveConsent(liveLocationToken, action)
}
