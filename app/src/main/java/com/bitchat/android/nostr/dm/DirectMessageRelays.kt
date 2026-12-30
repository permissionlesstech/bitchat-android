package com.bitchat.android.nostr.dm

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.DEFAULT_RELAYS
import com.bitchat.android.nostr.relay.NostrPendingEventQueue
import com.bitchat.android.nostr.relay.NostrPublishConfirmations
import com.bitchat.android.nostr.relay.RelayConnector
import com.bitchat.android.nostr.relay.RelayLeaseRegistry
import com.bitchat.android.nostr.relay.RelayPublisher
import com.bitchat.android.nostr.relay.UnusedRelayReleaser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sends direct messages to the default relays and to the inbox relays that recipients advertise. */
internal class DirectMessageRelays(
    private val scope: CoroutineScope,
    private val leases: RelayLeaseRegistry,
    private val messageQueue: NostrPendingEventQueue,
    private val connector: RelayConnector,
    private val releaser: UnusedRelayReleaser,
    private val publisher: RelayPublisher,
    private val publishConfirmations: NostrPublishConfirmations
) {
    private companion object {
        const val PUBLISH_CONFIRMATION_TIMEOUT_MS = 10_000L
        const val MAX_DIRECT_MESSAGE_EXTRA_RELAYS = 32
        /** Inbox relays still owed queued events may stay beyond the cap, up to this many. */
        const val MAX_DIRECT_MESSAGE_EXTRA_RELAYS_WITH_PENDING = 2 * MAX_DIRECT_MESSAGE_EXTRA_RELAYS
    }

    /**
     * Validates and ensures connections to extra NIP-17 kind-10050 DM relays via the existing
     * Tor-aware WebSocket factory. Enforces public `wss://` validation and a bounded relay cap.
     *
     * A requested inbox relay always gets a slot: once [MAX_DIRECT_MESSAGE_EXTRA_RELAYS] inbox
     * relays are held, the least recently requested ones are evicted and released, unless a
     * geohash route or subscription still needs them. Relays requested by this call are never
     * evicted, and relays still owed queued events are kept until
     * [MAX_DIRECT_MESSAGE_EXTRA_RELAYS_WITH_PENDING] are held, so a large group send can drain.
     *
     * Returns the normalized public relay URLs that are eligible for DM fan-out.
     */
    fun ensureDirectMessageRelays(relayUrls: List<String>): List<String> {
        val validated = relayUrls
            .mapNotNull(NostrProtocol::normalizeRelayUrl)
            .distinct()
        if (validated.isEmpty()) return emptyList()

        val eligibleExtras = validated
            .filterNot { it in DEFAULT_RELAYS }
            .take(MAX_DIRECT_MESSAGE_EXTRA_RELAYS)
        val evicted = mutableListOf<String>()
        val directMessageExtraRelayUrls = leases.directMessageExtraRelayUrls
        synchronized(directMessageExtraRelayUrls) {
            // put() also marks an already-held relay as most recently used.
            eligibleExtras.forEach { directMessageExtraRelayUrls[it] = Unit }
            val requested = eligibleExtras.toSet()
            val iterator = directMessageExtraRelayUrls.keys.iterator()
            while (directMessageExtraRelayUrls.size > MAX_DIRECT_MESSAGE_EXTRA_RELAYS && iterator.hasNext()) {
                val relayUrl = iterator.next()
                if (relayUrl in requested) continue
                if (directMessageExtraRelayUrls.size <= MAX_DIRECT_MESSAGE_EXTRA_RELAYS_WITH_PENDING &&
                    messageQueue.hasPendingFor(relayUrl)
                ) {
                    continue
                }
                evicted += relayUrl
                iterator.remove()
            }
        }
        if (evicted.isNotEmpty()) releaser.releaseRelays(evicted)

        if (eligibleExtras.isNotEmpty()) {
            val connectable = leases.addNonLiveRelays(eligibleExtras)
            if (connectable.isNotEmpty()) {
                connector.ensureConnectionsFor(connectable)
            }
        }

        return validated.filter { it in DEFAULT_RELAYS || it in eligibleExtras }
    }

    fun sendEventToDirectMessageRelays(
        event: NostrEvent,
        extraRelayUrls: List<String>,
        queueWhenOffline: Boolean,
        deliveryGuard: (() -> Boolean)?,
        owner: String?,
        ttlMs: Long?
    ) {
        val validatedExtra = if (extraRelayUrls.isNotEmpty()) {
            ensureDirectMessageRelays(extraRelayUrls)
        } else {
            emptyList()
        }
        val targets = (DEFAULT_RELAYS + validatedExtra).distinct()
        publisher.sendEvent(
            event = event,
            relayUrls = targets,
            liveLocationToken = null,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs
        )
    }

    fun sendEventToInboxRelays(
        event: NostrEvent,
        inboxRelayUrls: List<String>,
        queueWhenOffline: Boolean,
        deliveryGuard: (() -> Boolean)?,
        owner: String?,
        ttlMs: Long?
    ) {
        val targets = ensureDirectMessageRelays(inboxRelayUrls)
        if (targets.isEmpty()) return
        publisher.sendEvent(
            event = event,
            relayUrls = targets,
            liveLocationToken = null,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs
        )
    }

    fun sendEventConfirmed(
        event: NostrEvent,
        extraRelayUrls: List<String>,
        queueConnectingInboxes: Boolean,
        deliveryGuard: (() -> Boolean)?,
        owner: String?,
        ttlMs: Long?,
        onResult: (Boolean) -> Unit
    ) {
        if (deliveryGuard?.invoke() == false) {
            PendingGiftWraps.consume(event.id)
            return onResult(false)
        }
        val validatedExtra = if (extraRelayUrls.isNotEmpty()) {
            ensureDirectMessageRelays(extraRelayUrls)
        } else {
            emptyList()
        }
        val targetSet = (DEFAULT_RELAYS + validatedExtra).toSet()
        val sockets = publisher.connectedSockets(targetSet)
        if (sockets.isEmpty()) {
            PendingGiftWraps.consume(event.id)
            return onResult(false)
        }
        val connectedUrls = sockets.mapTo(HashSet()) { it.first }
        // An inbox relay requested just now is still connecting, and a default relay's OK ends the
        // caller's retries, so non-ephemeral events wait in the queue for that inbox to connect.
        if (queueConnectingInboxes) {
            val connectingInboxes = validatedExtra.filter { it !in connectedUrls && it !in DEFAULT_RELAYS }
            if (connectingInboxes.isNotEmpty()) {
                publisher.sendEvent(
                    event = event,
                    relayUrls = connectingInboxes,
                    liveLocationToken = null,
                    owner = owner,
                    deliveryGuard = deliveryGuard,
                    queueWhenOffline = true,
                    ttlMs = ttlMs
                )
            }
        }
        publishConfirmations.expect(event.id, connectedUrls, onResult)
        scope.launch {
            sockets.forEach { (relayUrl, webSocket) ->
                if (deliveryGuard?.invoke() == false ||
                    !publisher.sendToRelay(event, webSocket, relayUrl, deliveryGuard = deliveryGuard)
                ) {
                    publishConfirmations.onAnswer(event.id, relayUrl, accepted = false)
                }
            }
            delay(PUBLISH_CONFIRMATION_TIMEOUT_MS)
            PendingGiftWraps.consume(event.id)
            publishConfirmations.onTimeout(event.id)
        }
    }
}
