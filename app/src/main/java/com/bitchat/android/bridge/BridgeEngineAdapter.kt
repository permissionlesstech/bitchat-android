package com.bitchat.android.bridge

import android.content.Context
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.spam.SpamFilter
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/** The rendezvous cell we advertise, valid for as long as its live-location token is. */
internal data class ActiveCellSnapshot(
    val cell: String,
    val liveLocationToken: Long?
)

/** Connects [BridgeEngine] to relays, mesh, timelines and location. */
internal class BridgeEngineAdapter(
    private val appContext: Context,
    private val gate: BridgeGate,
    private val relays: BridgeRelays,
    private val rendezvousSubscription: RendezvousSubscription,
    private val blockList: BridgeBlockList,
    private val activeCellSnapshot: AtomicReference<ActiveCellSnapshot?>,
    private val locationChannels: () -> LocationChannelManager,
    private val localLocationCell: () -> Pair<String, Long?>?,
    private val publishState: (BridgeUiState) -> Unit
) : BridgeEngine.Dependencies {
    override fun publishToCellRelays(
        event: NostrEvent,
        cell: String,
        liveLocationToken: Long?,
        isLocalOutbound: Boolean
    ): Boolean {
        val guard: () -> Boolean = if (isLocalOutbound) {
            {
                !gate.panicQuiesced &&
                    gate.enabled &&
                    gate.outboundPolicy.get() == BridgeOutboundPolicy.ALLOWED
            }
        } else {
            { !gate.panicQuiesced && gate.enabled }
        }
        if (!guard()) return false
        return relays.manager.sendEventToGeohash(
            event = event,
            geohash = cell,
            includeDefaults = false,
            nRelays = BridgeRelays.GEOHASH_RELAY_COUNT,
            liveLocationToken = liveLocationToken,
            fallbackToDefaults = false,
            owner = if (isLocalOutbound) BridgeRelays.OWNER_BRIDGE_OUTBOUND else BridgeRelays.OWNER_BRIDGE,
            deliveryGuard = guard,
            ephemeral = true
        )
    }

    override fun openRendezvousSubscription(
        cells: Set<String>,
        liveLocationToken: Long?
    ): Boolean = rendezvousSubscription.open(cells, liveLocationToken)

    override fun closeRendezvousSubscription() = rendezvousSubscription.close()

    override fun isRelaysConnected(): Boolean = relays.manager.isConnected.value

    override fun ownLocationCell(): Pair<String, Long?>? = localLocationCell()

    override fun requestLocationFix() {
        if (LiveLocationPrivacyGate.isEnabled) {
            runCatching { locationChannels().refreshChannels() }
        }
    }

    override fun meshAdvertisedCell(): String? = BridgeMeshPeers.advertisedBridgeCell()

    override fun availableBridgePeers(): List<String> = BridgeMeshPeers.connectedPeersWith(PeerCapabilities.BRIDGE)

    override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
        if (gate.panicQuiesced || gate.outboundPolicy.get() != BridgeOutboundPolicy.ALLOWED) return false
        return BridgeMeshPeers.currentMesh()?.sendNostrCarrier(payload, recipientPeerID = peerId) == true
    }

    override fun broadcastCarrierToMesh(payload: ByteArray) {
        BridgeMeshPeers.currentMesh()?.sendNostrCarrier(payload, recipientPeerID = null)
    }

    override fun injectInboundBridgeMessage(message: InboundBridgeMessage): Boolean {
        if (gate.panicQuiesced) return false
        val chatMessage = BitchatMessage(
            id = message.messageID,
            sender = message.senderNickname,
            content = message.content,
            timestamp = Date(message.timestampMs),
            senderPeerID = "bridge:${message.senderPubkey.take(16)}",
            senderNostrPubkey = message.senderPubkey,
            isBridged = true,
            bridgeRadioMessageIdHint = message.radioMessageIdHint
        )
        if (SpamFilter.shared.shouldHide(chatMessage, SpamFilter.nostrSenderKey(message.senderPubkey))) {
            return false
        }
        AppStateStore.addPublicMessage(chatMessage)
        return true
    }

    override fun removeInjectedBridgeMessage(eventId: String) {
        AppStateStore.removePublicMessage(eventId)
    }

    override fun isInjectedBridgeMessagePresent(eventId: String): Boolean =
        AppStateStore.hasPublicMessageById(eventId)

    override fun isRadioMessagePresent(stableMessageId: String): Boolean =
        AppStateStore.hasPublicRadioMessage(stableMessageId)

    override fun isSenderBlocked(pubkeyHex: String): Boolean =
        blockList.isNostrSenderBlocked(pubkeyHex)

    override fun deriveBridgeIdentity(cell: String): NostrIdentity? =
        runCatching { NostrIdentityBridge.deriveBridgeIdentity(cell, appContext) }.getOrNull()

    override fun onStateChanged(state: BridgeUiState) = publishState(state)

    override fun onActiveCellChanged(
        cell: String?,
        liveLocationToken: Long?,
        announce: Boolean
    ) {
        val snapshot = if (
            gate.panicQuiesced ||
            cell == null ||
            (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
        ) {
            null
        } else {
            ActiveCellSnapshot(cell, liveLocationToken)
        }
        activeCellSnapshot.set(snapshot)
        if (!gate.panicQuiesced && announce) {
            BridgeMeshPeers.currentMesh()?.sendBroadcastAnnounce()
        }
    }

    override fun liveOutboundPolicy(): BridgeOutboundPolicy =
        if (gate.panicQuiesced) BridgeOutboundPolicy.DENIED else gate.outboundPolicy.get()

    override fun runWithLiveLocationConsent(
        liveLocationToken: Long?,
        action: () -> Boolean
    ): Boolean = gate.runWithLiveConsent(liveLocationToken, action)
}
