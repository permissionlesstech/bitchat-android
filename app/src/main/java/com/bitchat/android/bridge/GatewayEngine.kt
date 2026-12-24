package com.bitchat.android.bridge

import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlin.math.abs

/**
 * Pure, testable policy engine for Internet Gateway mode (`TO_GATEWAY=0x01`, `FROM_GATEWAY=0x02`,
 * capability bit 2).
 *
 * Roles:
 * - **Gateway (requires `isEnabled == true`):** accepts directed `TO_GATEWAY` signed geohash
 *   events from mesh-only peers and publishes them to geo relays; rebroadcasts inbound relay
 *   events for the active geohash channel onto the mesh as `FROM_GATEWAY` broadcasts.
 * - **Mesh-only sender (always active when relays are offline):** hands locally signed geohash
 *   events to a reachable mesh peer advertising `PeerCapabilities.GATEWAY`.
 * - **Receiver (always active, passive):** verifies and injects `FROM_GATEWAY` broadcasts for
 *   the geohash channel currently viewed on this device.
 *
 * All external I/O is injected via [Dependencies] so tests run deterministically with zero Android
 * or network dependencies.
 */
internal class GatewayEngine(
    private val deps: Dependencies,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val verifySignature: (NostrEvent) -> Boolean = { it.isValidSignature() },
    scheduleTimer: (delayMs: Long, action: () -> Unit) -> Unit = { _, _ -> }
) {
    interface Dependencies {
        fun publishToGeohashRelays(event: NostrEvent, geohash: String): Boolean
        fun broadcastCarrierToMesh(payload: ByteArray)
        fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean
        fun availableGatewayPeers(): List<String>
        fun isRelaysConnected(): Boolean
        fun currentGeohash(): String?
        fun injectInboundGeohashEvent(event: NostrEvent, geohash: String)
        /**
         * Canonical lowercase geohash cells currently open in Place Feed (empty when closed or
         * when live-location consent has been revoked).
         */
        fun activePlaceFeedGeohashes(): Set<String> = emptySet()
        /**
         * Injects a verified Place Feed event (`kind 1`, `7`, `5`) into the active Place Feed
         * session through the same validation, dedup, expiration, and deletion pipeline as relays.
         */
        fun injectInboundPlaceFeedEvent(event: NostrEvent, geohash: String) {}
        fun acceptsLiveLocationToken(token: Long): Boolean = true
        fun runWithLiveLocationConsent(
            liveLocationToken: Long?,
            action: () -> Boolean
        ): Boolean {
            if (liveLocationToken != null && !acceptsLiveLocationToken(liveLocationToken)) {
                return false
            }
            return action()
        }
    }

    private val relay = CarrierRelayEngine(
        config = CarrierRelayEngine.Config(
            maxQueuedUplinks = 20,
            maxQueuedUplinksPerDepositor = 5,
            uplinkEventsPerMinutePerDepositor = 10,
            downlinkEventsPerMinute = 30,
            maxPendingDownlinks = 30,
            maxEventAgeMs = MAX_EVENT_AGE_MS,
            maxTrackedEventIds = 512,
            signatureAttemptsPerMinute = 720
        ),
        nowMs = nowMs,
        scheduleTimer = scheduleTimer,
        isUplinkFresh = ::isFreshForUplink,
        isDownlinkFresh = ::isFreshForDownlink
    )

    var isEnabled: Boolean = false
        private set

    var uplinksSent: Long = 0L
        private set
    var uplinksAccepted: Long = 0L
        private set
    var downlinksSent: Long = 0L
        private set
    var downlinksReceived: Long = 0L
        private set

    fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        isEnabled = enabled
        if (!enabled) {
            relay.clearQueuesAndRateState()
        }
    }

    /**
     * Handles an incoming `NOSTR_CARRIER` packet for gateway directions.
     *
     * Returns true only after addressing, structural, freshness, kind, geohash-tag, and Schnorr
     * signature checks succeed so malformed or forged carriers never refresh peer liveness or
     * get relayed across the mesh.
     */
    fun handleMeshCarrier(
        carrier: NostrCarrierPacket,
        fromPeerId: String,
        directedToUs: Boolean
    ): Boolean = when (carrier.direction) {
        NostrCarrierPacket.Direction.TO_GATEWAY -> {
            if (!directedToUs) false else handleUplinkDeposit(carrier, fromPeerId)
        }
        NostrCarrierPacket.Direction.FROM_GATEWAY -> {
            if (directedToUs) false else handleDownlinkBroadcast(carrier)
        }
        NostrCarrierPacket.Direction.TO_BRIDGE,
        NostrCarrierPacket.Direction.FROM_BRIDGE -> false
    }

    /**
     * Verifies a directed `TO_GATEWAY` carrier addressed to another gateway peer before relaying.
     *
     * Deliberately NOT gated on [isEnabled]: relay phones with Mesh Bridge off still forward valid
     * uplinks toward a reachable gateway while failing closed on malformed framing, unsupported
     * kinds, mismatched `#g` tags, stale timestamps, or invalid Schnorr signatures without
     * depositing, publishing, or injecting locally.
     */
    fun verifyDirectedCarrierForRelay(carrier: NostrCarrierPacket): Boolean {
        if (carrier.direction != NostrCarrierPacket.Direction.TO_GATEWAY) return false
        val (_, event) = structurallyValidEvent(carrier) ?: return false
        if (relay.relayedDirectedEventIds.contains(event.id) ||
            relay.meshBroadcastEventIds.contains(event.id) ||
            relay.publishedEventIds.contains(event.id)
        ) {
            return false
        }
        if (!relay.allowSignatureAttempt() || !verifySignature(event)) return false
        return relay.relayedDirectedEventIds.add(event.id)
    }

    /**
     * Hands a locally signed geohash event to a reachable mesh gateway peer when no Nostr relay
     * connection is available. Returns true when handed to a gateway peer.
     */
    fun uplinkViaMesh(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ): Boolean {
        if (liveLocationToken != null && !deps.acceptsLiveLocationToken(liveLocationToken)) {
            return false
        }
        if (deps.isRelaysConnected()) return false
        val canonical = GeohashValidation.canonicalize(geohash) ?: return false
        if (event.kind !in SUPPORTED_CARRIED_KINDS) return false
        if (!hasMatchingGeohashTag(event, canonical) ||
            !isKindStructurallyValid(event) ||
            !relay.isFreshForUplink(event)
        ) {
            return false
        }
        if (relay.meshBroadcastEventIds.contains(event.id) ||
            relay.publishedEventIds.contains(event.id)
        ) {
            return false
        }
        val gatewayPeer = deps.availableGatewayPeers().firstOrNull() ?: return false
        val carrier = NostrCarrierPacket.fromNostrEvent(
            NostrCarrierPacket.Direction.TO_GATEWAY,
            canonical,
            event
        ) ?: return false
        val encoded = carrier.encode()
        val sent = deps.runWithLiveLocationConsent(liveLocationToken) {
            deps.sendCarrierToPeer(encoded, gatewayPeer)
        }
        if (!sent) return false
        relay.publishedEventIds.add(event.id)
        uplinksSent++
        return true
    }

    /**
     * Rebroadcasts an inbound relay event for [geohash] onto the mesh as a `FROM_GATEWAY` carrier
     * within the downlink airtime budget.
     */
    fun rebroadcastRelayEvent(
        event: NostrEvent,
        geohash: String,
        signatureAlreadyVerified: Boolean = false,
        liveLocationToken: Long? = null
    ) {
        if (!isEnabled) return
        if (liveLocationToken != null && !deps.acceptsLiveLocationToken(liveLocationToken)) return
        val canonical = GeohashValidation.canonicalize(geohash) ?: return
        if (event.kind !in SUPPORTED_CARRIED_KINDS) return
        if (!hasMatchingGeohashTag(event, canonical) ||
            !isKindStructurallyValid(event) ||
            !relay.isFreshForDownlink(event)
        ) {
            return
        }
        if (relay.isAlreadyHandledForDownlink(event.id)) return
        if (!signatureAlreadyVerified) {
            if (!relay.allowSignatureAttempt() || !verifySignature(event)) return
        }
        relay.enqueueDownlink(
            scope = canonical,
            event = event,
            useJitter = false,
            liveLocationToken = liveLocationToken,
            emitBroadcast = ::emitDownlinkBroadcast
        )
    }

    /** Flushes uplink deposits queued while relays were temporarily unreachable. */
    fun flushQueuedUplinks() {
        if (!isEnabled || !deps.isRelaysConnected()) return
        relay.drainQueuedUplinks { item ->
            publishUplink(item.event, item.scope)
        }
    }

    fun wipe() {
        isEnabled = false
        relay.resetAll()
    }

    internal val queuedUplinkCount: Int get() = relay.queuedUplinks.size
    internal val pendingDownlinkCount: Int get() = relay.pendingDownlinks.size

    private fun handleUplinkDeposit(carrier: NostrCarrierPacket, depositor: String): Boolean {
        if (!isEnabled) return false
        // Cheap structural checks first, then dedup, then Schnorr, then per-depositor rate limit
        // so spoofed unsigned senderIDs with invalid signatures cannot exhaust a victim's quota.
        val (canonical, event) = structurallyValidEvent(carrier) ?: return false
        if (relay.isAlreadyHandledForUplink(event.id)) return false
        if (!relay.allowSignatureAttempt() || !verifySignature(event)) return false
        if (!relay.allowUplinkDeposit(depositor)) return false

        val accepted = if (deps.isRelaysConnected()) {
            publishUplink(event, canonical) ||
                relay.enqueueUplink(CarrierRelayEngine.QueuedUplink(depositor, canonical, event))
        } else {
            relay.enqueueUplink(CarrierRelayEngine.QueuedUplink(depositor, canonical, event))
        }

        if (accepted) {
            uplinksAccepted++
            // Only inject into our own view when accepted and we are viewing a matching channel/place.
            injectIfRelevant(event, canonical)
            // Broadcast once to other offline mesh peers in the same geohash channel/place while
            // still respecting the downlink airtime budget and relay-echo loop suppression.
            relay.enqueueDownlink(
                scope = canonical,
                event = event,
                useJitter = false,
                allowPublishedEvent = true,
                emitBroadcast = ::emitDownlinkBroadcast
            )
        }
        return true
    }

    private fun publishUplink(event: NostrEvent, geohash: String): Boolean {
        if (!deps.publishToGeohashRelays(event, geohash)) return false
        relay.publishedEventIds.add(event.id)
        return true
    }

    private fun handleDownlinkBroadcast(carrier: NostrCarrierPacket): Boolean {
        val (canonical, event) = structurallyValidEvent(carrier) ?: return false
        if (!relay.allowSignatureAttempt() || !verifySignature(event)) return false
        // Mark AFTER signature verification so a forged packet cannot poison the loop cache.
        val newlySeen = relay.meshBroadcastEventIds.add(event.id)
        if (newlySeen) {
            downlinksReceived++
        }
        // Keep meshBroadcastEventIds strictly for loop prevention; Place Feed sessions clear
        // their timeline on close/reopen and rely on their own per-session dedup sets.
        if (newlySeen || event.kind in PLACE_FEED_CARRIED_KINDS) {
            injectIfRelevant(event, canonical)
        }
        return true
    }

    private fun injectIfRelevant(event: NostrEvent, canonicalGeohash: String) {
        if (event.kind in PLACE_FEED_CARRIED_KINDS) {
            if (canonicalGeohash in deps.activePlaceFeedGeohashes()) {
                deps.injectInboundPlaceFeedEvent(event, canonicalGeohash)
            }
        } else if (deps.currentGeohash()?.equals(canonicalGeohash, ignoreCase = true) == true) {
            deps.injectInboundGeohashEvent(event, canonicalGeohash)
        }
    }

    private fun emitDownlinkBroadcast(item: CarrierRelayEngine.PendingDownlink): Boolean {
        val carrier = NostrCarrierPacket.fromNostrEvent(
            NostrCarrierPacket.Direction.FROM_GATEWAY,
            item.scope,
            item.event
        ) ?: return false
        val encoded = carrier.encode()
        val sent = deps.runWithLiveLocationConsent(item.liveLocationToken) {
            deps.broadcastCarrierToMesh(encoded)
            true
        }
        if (!sent) return false
        downlinksSent++
        return true
    }

    private fun structurallyValidEvent(carrier: NostrCarrierPacket): Pair<String, NostrEvent>? {
        if (carrier.eventJson.size > NostrCarrierPacket.MAX_EVENT_JSON_BYTES) return null
        val canonical = GeohashValidation.canonicalize(carrier.geohash) ?: return null
        // Wire geohash must already be lowercase canonical to prevent tag-case spoofing.
        if (canonical != carrier.geohash) return null
        val event = carrier.toNostrEvent() ?: return null
        if (event.kind !in SUPPORTED_CARRIED_KINDS) return null
        if (!hasMatchingGeohashTag(event, canonical)) return null
        if (!isKindStructurallyValid(event)) return null
        val fresh = when (carrier.direction) {
            NostrCarrierPacket.Direction.TO_GATEWAY -> relay.isFreshForUplink(event)
            NostrCarrierPacket.Direction.FROM_GATEWAY -> relay.isFreshForDownlink(event)
            NostrCarrierPacket.Direction.TO_BRIDGE,
            NostrCarrierPacket.Direction.FROM_BRIDGE -> false
        }
        if (!fresh) return null
        return canonical to event
    }

    private fun isFreshForUplink(event: NostrEvent, nowMs: Long): Boolean {
        if (isNip40Expired(event, nowMs)) return false
        val eventMs = event.createdAt.toLong() * 1000L
        return abs(nowMs - eventMs) <= MAX_EVENT_AGE_MS
    }

    private fun isFreshForDownlink(event: NostrEvent, nowMs: Long): Boolean {
        if (isNip40Expired(event, nowMs)) return false
        val eventMs = event.createdAt.toLong() * 1000L
        if (event.kind in PLACE_FEED_CARRIED_KINDS) {
            val deltaMs = nowMs - eventMs
            return deltaMs <= PLACE_FEED_MAX_DOWNLINK_AGE_MS && deltaMs >= -MAX_EVENT_AGE_MS
        }
        return abs(nowMs - eventMs) <= MAX_EVENT_AGE_MS
    }

    private fun isNip40Expired(event: NostrEvent, nowMs: Long): Boolean {
        val nowSeconds = nowMs / 1000L
        for (tag in event.tags) {
            if (tag.size >= 2 && tag[0].equals("expiration", ignoreCase = true)) {
                val expiresAt = NostrProtocol.parseExpirationEpochSeconds(tag[1])
                if (expiresAt != null && expiresAt <= nowSeconds) {
                    return true
                }
            }
        }
        return false
    }

    private fun isKindStructurallyValid(event: NostrEvent): Boolean = when (event.kind) {
        NostrKind.EPHEMERAL_EVENT -> true
        NostrKind.TEXT_NOTE -> event.content.length <= PlaceFeedValidation.MAX_CONTENT_CHARS
        NostrKind.REACTION -> NostrProtocol.parseReactionTarget(event) != null
        NostrKind.DELETION -> hasValidDeletionTargetTag(event)
        else -> false
    }

    private fun hasValidDeletionTargetTag(event: NostrEvent): Boolean =
        event.tags.any { tag ->
            if (tag.size < 2 || !tag[0].equals("e", ignoreCase = true)) return@any false
            val targetId = tag[1].trim().lowercase()
            targetId.length == 64 && NostrProtocol.isValidHexIdentifier(targetId)
        }

    private fun hasMatchingGeohashTag(event: NostrEvent, geohash: String): Boolean =
        event.tags.any { it.size >= 2 && it[0] == "g" && it[1] == geohash }

    companion object {
        /** Freshness window for ephemeral geohash chat (`kind 20000`) and all `TO_GATEWAY` uplinks. */
        const val MAX_EVENT_AGE_MS = 15L * 60 * 1000

        /**
         * Past-age freshness window for persistent Place Feed downlinks (`FROM_GATEWAY`).
         * Future clock skew remains bounded by [MAX_EVENT_AGE_MS], and expired NIP-40 events
         * are always rejected regardless of `created_at`.
         */
        const val PLACE_FEED_MAX_DOWNLINK_AGE_MS = 24L * 60 * 60 * 1000

        /** Place Feed event kinds carried over the BLE <-> Nostr internet gateway. */
        val PLACE_FEED_CARRIED_KINDS: Set<Int> = setOf(
            NostrKind.TEXT_NOTE,
            NostrKind.REACTION,
            NostrKind.DELETION
        )

        /**
         * Event kinds permitted across the BLE <-> Nostr gateway carrier (`TO_GATEWAY` / `FROM_GATEWAY`):
         * - `EPHEMERAL_EVENT` (20000): geohash channel chat
         * - `TEXT_NOTE` (1): Place Feed posts and NIP-10 replies
         * - `REACTION` (7): Place Feed NIP-25 emoji reactions
         * - `DELETION` (5): Place Feed geohash-tagged NIP-09 deletions
         */
        val SUPPORTED_CARRIED_KINDS: Set<Int> = setOf(
            NostrKind.EPHEMERAL_EVENT,
            NostrKind.TEXT_NOTE,
            NostrKind.REACTION,
            NostrKind.DELETION
        )
    }
}
