package com.bitchat.android.bridge

import android.util.Log
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** The relay subscription for the active rendezvous cells, and the bounded queue its events wait in. */
internal class RendezvousSubscription(
    private val scope: CoroutineScope,
    private val gate: BridgeGate,
    private val relays: BridgeRelays,
    private val handleEvent: (NostrEvent) -> Unit
) {
    private data class PendingRendezvousEvent(
        val event: NostrEvent,
        val liveLocationToken: Long?
    )

    private val slot = RelaySubscriptionSlot("mesh-bridge-rendezvous")
    private val eventQueue = Channel<PendingRendezvousEvent>(
        capacity = BridgeRuntime.MAX_PENDING_RENDEZVOUS_EVENTS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val consumerStarted = AtomicBoolean(false)

    /** Replaces the current subscription. Returns false, with none open, if [cells] have no relay. */
    fun open(
        cells: Set<String>,
        liveLocationToken: Long?
    ): Boolean {
        if (gate.panicQuiesced ||
            !gate.enabled ||
            (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
        ) {
            close()
            return false
        }
        // Close any previous rendezvous subscription BEFORE replacing the relay lease so
        // activeSubscriptions no longer pins relays dropped by a directory refresh or
        // token change when acquireGeohashRelayLease releases unused relays.
        if (slot.isOpen) {
            slot.close(relays.manager::unsubscribe)
        }
        val targetRelays = relays.manager.acquireGeohashRelayLease(
            leaseKey = RENDEZVOUS_RELAY_LEASE_KEY,
            geohashes = cells,
            nRelays = BridgeRelays.GEOHASH_RELAY_COUNT,
            includeDefaults = false,
            liveLocationToken = liveLocationToken
        )
        if (targetRelays.isEmpty()) {
            relays.manager.releaseRelayLease(RENDEZVOUS_RELAY_LEASE_KEY)
            return false
        }
        if (gate.panicQuiesced ||
            !gate.enabled ||
            (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
        ) {
            close()
            return false
        }
        ensureConsumerStarted()
        slot.replace(
            close = relays.manager::unsubscribe,
            open = { subId ->
                relays.manager.subscribe(
                    filter = NostrFilter.bridgeRendezvous(
                        cells = cells,
                        since = System.currentTimeMillis() - BridgeEngine.MAX_EVENT_AGE_MS
                    ),
                    id = subId,
                    handler = { event ->
                        if (!gate.panicQuiesced &&
                            gate.enabled &&
                            (liveLocationToken == null ||
                                LiveLocationPrivacyGate.accepts(liveLocationToken))
                        ) {
                            eventQueue.trySend(
                                PendingRendezvousEvent(event, liveLocationToken)
                            )
                        }
                    },
                    targetRelayUrls = targetRelays,
                    owner = BridgeRelays.OWNER_BRIDGE,
                    liveLocationToken = liveLocationToken,
                    observeOnly = true
                )
            }
        )
        return true
    }

    fun close() {
        clearPendingEvents()
        release()
    }

    /** Like [close], but leaves the events that already arrived in the queue. */
    fun release() {
        if (relays.managerAccessed) {
            slot.close(relays.manager::unsubscribe)
            relays.manager.releaseRelayLease(RENDEZVOUS_RELAY_LEASE_KEY)
        }
    }

    fun ensureConsumerStarted() {
        if (!consumerStarted.compareAndSet(false, true)) return
        // Single bounded consumer for observeOnly rendezvous events; yields between events so
        // carrier verification and control operations are never starved past their timeouts.
        scope.launch {
            for (pending in eventQueue) {
                if (!gate.panicQuiesced &&
                    gate.enabled &&
                    (pending.liveLocationToken == null ||
                        LiveLocationPrivacyGate.accepts(pending.liveLocationToken))
                ) {
                    try {
                        handleEvent(pending.event)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Ignoring malformed rendezvous event: ${t.message}")
                    }
                }
                yield()
            }
        }
    }

    fun clearPendingEvents() {
        while (eventQueue.tryReceive().isSuccess) {
            // Drain buffered rendezvous events.
        }
    }

    private companion object {
        const val TAG = "BridgeRuntime"
        const val RENDEZVOUS_RELAY_LEASE_KEY = "mesh-bridge-rendezvous"
    }
}
