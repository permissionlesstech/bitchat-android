package com.bitchat.android.bridge

import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.protocol.NostrEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hands geohash events to [GatewayEngine] on the bridge dispatcher. Consent is checked before and
 * after the switch, because it can be withdrawn while an event waits.
 */
internal class GatewayTraffic(
    private val scope: CoroutineScope,
    private val serialDispatcher: CoroutineDispatcher,
    private val gate: BridgeGate,
    private val relays: BridgeRelays,
    private val gatewayEngine: GatewayEngine
) {
    fun canUplinkViaGateway(): Boolean =
        !gate.panicQuiesced &&
            !relays.manager.isConnected.value &&
            BridgeMeshPeers.connectedPeersWith(PeerCapabilities.GATEWAY).isNotEmpty()

    fun uplink(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long?
    ) {
        if (gate.panicQuiesced) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (gate.panicQuiesced) return@launch
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@launch
            }
            gatewayEngine.uplinkViaMesh(event, geohash, liveLocationToken)
        }
    }

    /** Waits for the result. Returns true only when the carrier was handed off to a gateway peer. */
    suspend fun uplinkAndWait(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long?
    ): Boolean {
        if (gate.panicQuiesced) return false
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
            return false
        }
        return withContext(serialDispatcher) {
            if (gate.panicQuiesced) return@withContext false
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@withContext false
            }
            gatewayEngine.uplinkViaMesh(event, geohash, liveLocationToken)
        }
    }

    fun onRelayGeohashEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long?
    ) {
        if (gate.panicQuiesced || !gate.enabled) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (gate.panicQuiesced || !gate.enabled) return@launch
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@launch
            }
            gatewayEngine.rebroadcastRelayEvent(
                event = event,
                geohash = geohash,
                liveLocationToken = liveLocationToken
            )
        }
    }

    fun onRelayPlaceFeedEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long?
    ) {
        if (gate.panicQuiesced || !gate.enabled) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (gate.panicQuiesced || !gate.enabled) return@launch
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@launch
            }
            gatewayEngine.rebroadcastRelayEvent(
                event = event,
                geohash = geohash,
                signatureAlreadyVerified = true,
                liveLocationToken = liveLocationToken
            )
        }
    }
}
