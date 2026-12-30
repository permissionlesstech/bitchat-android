package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorCircuits
import com.bitchat.android.nostr.dm.PendingGiftWraps
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import okhttp3.WebSocket

/**
 * Manages WebSocket connections to Nostr relays
 * Compatible with iOS implementation with Android-specific optimizations
 *
 * This is the entry point for the rest of the app. [RelaySession] holds the parts that do the work.
 */
class NostrRelayManager internal constructor(
    webSocketFactory: () -> WebSocket.Factory,
    scope: CoroutineScope,
    monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    awaitTorRoute: suspend (Long) -> Boolean = { timeoutMs ->
        val tor = ArtiTorManager.getInstance()
        if (tor.currentSocksAddress() != null && !tor.isProxyEnabled()) {
            tor.awaitSelectedRoute(timeoutMs)
        } else {
            true
        }
    },
    torCircuits: Flow<TorCircuits> =
        ArtiTorManager.getInstance().statusFlow.map { it.circuits },
    tryTorCircuit: suspend (host: String, port: Int) -> Unit = { host, port ->
        ArtiTorManager.getInstance().tryCircuit(host, port)
    },
    backgroundStateFlow: StateFlow<Boolean>? = null,
    closestRelaysForGeohash: (String, Int) -> List<String> = RelayDirectory::closestRelaysForGeohash,
    ephemeralUplinkIdleTimeoutMs: Long = EPHEMERAL_UPLINK_IDLE_RELEASE_MS
) {

    private constructor() : this(
        webSocketFactory = { com.bitchat.android.net.OkHttpProvider.webSocketClient() },
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    )

    companion object {
        @JvmStatic
        val shared = NostrRelayManager()

        private const val TAG = "NostrRelayManager"
        internal const val MAX_EPHEMERAL_UPLINK_RELAYS = 16
        /** Ephemeral uplink relays still owed queued events may stay beyond the cap, up to this many. */
        internal const val MAX_EPHEMERAL_UPLINK_RELAYS_WITH_PENDING = 2 * MAX_EPHEMERAL_UPLINK_RELAYS
        internal const val EPHEMERAL_UPLINK_IDLE_RELEASE_MS = 30_000L
        internal const val MAX_PENDING_GIFT_WRAP_IDS = PendingGiftWraps.MAX_PENDING_GIFT_WRAP_IDS
        const val OWNER_LEGACY = "legacy"
        const val OWNER_BACKGROUND = "background"

        /**
         * Get instance for Android compatibility (context-aware calls)
         */
        fun getInstance(context: android.content.Context): NostrRelayManager {
            shared.session.attach(context)
            return shared
        }

        fun registerPendingGiftWrap(id: String) = PendingGiftWraps.register(id)

        internal fun clearPendingGiftWraps() = PendingGiftWraps.clear()

        internal fun pendingGiftWrapCount(): Int = PendingGiftWraps.count()

        fun defaultRelays(): List<String> = DEFAULT_RELAYS

        /** Relays that carry location-channel DMs. */
        fun geohashDmRelays(): List<String> = DEFAULT_RELAYS + LEGACY_GEOHASH_DM_RELAY
    }

    /**
     * Relay status information
     */
    data class Relay(
        val url: String,
        var isConnected: Boolean = false,
        var lastError: Throwable? = null,
        var lastConnectedAt: Long? = null,
        var lastConnectedMonoMs: Long? = null,
        var messagesSent: Int = 0,
        var messagesReceived: Int = 0,
        var reconnectAttempts: Int = 0,
        var lastDisconnectedAt: Long? = null,
        var nextReconnectTime: Long? = null
    )

    /**
     * Information about an active subscription that needs to be maintained across reconnections
     */
    data class SubscriptionInfo(
        val id: String,
        val filter: NostrFilter,
        val handler: (NostrEvent) -> Unit,
        val targetRelayUrls: Set<String>? = null, // null means all relays
        val createdAt: Long = System.currentTimeMillis(),
        val originGeohash: String? = null,
        val owner: String = OWNER_LEGACY,
        val liveLocationToken: Long? = null,
        /**
         * Deliver every matching event straight to [handler] on the socket thread, bypassing the
         * shared deduplicator. For observers that must not consume events other subscriptions
         * still need (the globe activity sweep overlaps the open chat's subscription).
         */
        val observeOnly: Boolean = false,
        /** Optional callback invoked when a relay emits EOSE for this subscription. */
        val onEose: (() -> Unit)? = null
    )

    data class SubscriptionConsistencyReport(
        val isConsistent: Boolean,
        val inconsistencies: List<String>,
        val totalActiveSubscriptions: Int,
        val connectedRelayCount: Int
    )

    private val session = RelaySession(
        webSocketFactory,
        scope,
        monotonicClockMs,
        awaitTorRoute,
        torCircuits,
        tryTorCircuit,
        backgroundStateFlow,
        closestRelaysForGeohash,
        ephemeralUplinkIdleTimeoutMs
    )

    val relays: StateFlow<List<Relay>> = session.statuses.relays
    val isConnected: StateFlow<Boolean> = session.statuses.isConnected

    // --- Public API for geohash-specific operation ---

    /**
     * Compute and connect to relays for a given geohash (nearest + optional defaults), cache the mapping.
     */
    fun ensureGeohashRelaysConnected(
        geohash: String,
        nRelays: Int = 5,
        includeDefaults: Boolean = false,
        liveLocationToken: Long? = null
    ) {
        session.geohashRelays.ensureGeohashRelaysConnected(geohash, nRelays, includeDefaults, liveLocationToken)
    }

    /**
     * Connect to an explicit relay set that carries no location meaning, such as the globe
     * picker's worldwide activity sweep. Pair with [releaseRelays].
     */
    fun connectToRelays(relayUrls: Collection<String>) {
        val urls = relayUrls.filter { it.isNotBlank() }.toSet()
        if (urls.isEmpty()) return
        session.connector.ensureConnectionsFor(session.leases.addNonLiveRelays(urls))
    }

    /**
     * Disconnect relays from [connectToRelays] that nothing else needs: not a default relay,
     * not routed for a geohash, not leased/ephemeral, and not targeted by any remaining subscription.
     */
    fun releaseRelays(relayUrls: Collection<String>) = session.releaser.releaseRelays(relayUrls)

    /**
     * Acquires or replaces an owner-scoped geohash relay lease (e.g. for Mesh Bridge rendezvous)
     * without mutating persistent user geohash routing.
     * Relays dropped from a replaced lease are released immediately if nothing else needs them.
     */
    fun acquireGeohashRelayLease(
        leaseKey: String,
        geohashes: Collection<String>,
        nRelays: Int = 5,
        includeDefaults: Boolean = false,
        liveLocationToken: Long? = null
    ): List<String> = session.geohashRelays.acquireGeohashRelayLease(
        leaseKey, geohashes, nRelays, includeDefaults, liveLocationToken
    )

    /** Releases an owner-scoped relay lease and disconnects relays no longer needed elsewhere. */
    fun releaseRelayLease(leaseKey: String) = session.geohashRelays.releaseRelayLease(leaseKey)

    /** Immediately releases ephemeral uplink relays owned solely by [owner]. */
    fun releaseEphemeralRelays(owner: String) = session.ephemeralUplinks.releaseEphemeralRelays(owner)

    /**
     * Get relays mapped to a geohash (empty list if none configured).
     */
    fun getRelaysForGeohash(geohash: String): List<String> = session.leases.getRelaysForGeohash(geohash)

    /**
     * Subscribe with explicit geohash routing; ensures connections exist, then targets only those relays.
     */
    fun subscribeForGeohash(
        geohash: String,
        filter: NostrFilter,
        id: String = generateSubscriptionId(),
        handler: (NostrEvent) -> Unit,
        includeDefaults: Boolean = false,
        nRelays: Int = 5,
        owner: String = OWNER_LEGACY,
        liveLocationToken: Long? = null,
        /**
         * Bypass the process-wide deduplicator and invoke [handler] synchronously on the socket
         * thread. For callers that keep their own per-session id sets and must see relay replays
         * after re-subscribing (the deduplicator never forgets an id it has seen).
         */
        observeOnly: Boolean = false,
        onEose: (() -> Unit)? = null
    ): String {
        if (!isNetworkActionAllowed(liveLocationToken)) return id
        ensureGeohashRelaysConnected(
            geohash,
            nRelays,
            includeDefaults,
            liveLocationToken
        )
        if (!isNetworkActionAllowed(liveLocationToken)) return id
        val relayUrls = getRelaysForGeohash(geohash)
        return subscribe(
            filter = filter,
            id = id,
            handler = handler,
            targetRelayUrls = relayUrls,
            owner = owner,
            liveLocationToken = liveLocationToken,
            observeOnly = observeOnly,
            onEose = onEose
        ).also { subscriptionId -> session.subscriptions.setOriginGeohash(subscriptionId, geohash) }
    }

    /**
     * Send an event specifically to a geohash's relays (+ optional defaults).
     *
     * Set [fallbackToDefaults] to false for bridge/gateway traffic so empty geo-relay lookups
     * never leak cell-scoped events onto default DM relays.
     *
     * Set [ephemeral] to true for one-shot bridge/gateway uplinks so peer-deposited geohashes
     * never overwrite persistent user geohash routing, never promote live-location relays into
     * relays that need no consent, and stay bounded with automatic idle release.
     *
     * Returns true when at least one target relay accepted the event for delivery.
     */
    fun sendEventToGeohash(
        event: NostrEvent,
        geohash: String,
        includeDefaults: Boolean = false,
        nRelays: Int = 5,
        liveLocationToken: Long? = null,
        fallbackToDefaults: Boolean = true,
        owner: String? = null,
        deliveryGuard: (() -> Boolean)? = null,
        ephemeral: Boolean = false,
        queueWhenOffline: Boolean = true,
        ttlMs: Long? = null
    ): Boolean {
        if (!isNetworkActionAllowed(liveLocationToken)) return false
        if (deliveryGuard?.invoke() == false) return false
        val relayUrls = if (ephemeral) {
            session.ephemeralUplinks.acquireEphemeralGeohashRelays(
                geohash = geohash,
                nRelays = nRelays,
                includeDefaults = includeDefaults,
                liveLocationToken = liveLocationToken,
                owner = owner
            )
        } else {
            ensureGeohashRelaysConnected(
                geohash,
                nRelays,
                includeDefaults,
                liveLocationToken
            )
            getRelaysForGeohash(geohash)
        }
        if (!isNetworkActionAllowed(liveLocationToken)) return false
        if (deliveryGuard?.invoke() == false) return false
        if (relayUrls.isEmpty()) {
            if (!fallbackToDefaults) {
                Log.w(TAG, "No target geo relays available; skipping publish without default fallback")
                return false
            }
            Log.w(TAG, "No target relays for geohash event; falling back to defaults")
        }
        return sendEvent(
            event = event,
            relayUrls = relayUrls.ifEmpty { DEFAULT_RELAYS },
            liveLocationToken = liveLocationToken,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs
        )
    }

    // --- Connecting ---

    /**
     * Connect to all configured relays
     */
    fun connect() = session.connect()

    /**
     * Disconnect from all relays
     */
    fun disconnect() = session.disconnect()

    /**
     * Manually retry connection to a specific relay
     */
    fun retryConnection(relayUrl: String) = session.retryConnection(relayUrl)

    internal fun reconnectDisconnectedRelays(resetBackoff: Boolean) =
        session.reconnectDisconnectedRelays(resetBackoff)

    /**
     * Reset all relay connections
     * This will automatically restore all subscriptions when reconnected
     */
    fun resetAllConnections() = session.resetAllConnections()

    // --- Publishing ---

    /**
     * Send an event to specified relays (or all if none specified).
     * Returns true when accepted for delivery, or false when rejected by consent or empty targets.
     */
    fun sendEvent(
        event: NostrEvent,
        relayUrls: List<String>? = null,
        liveLocationToken: Long? = null,
        owner: String? = null,
        deliveryGuard: (() -> Boolean)? = null,
        queueWhenOffline: Boolean = true,
        ttlMs: Long? = null
    ): Boolean = session.publisher.sendEvent(
        event, relayUrls, liveLocationToken, owner, deliveryGuard, queueWhenOffline, ttlMs
    )

    /** Cancels all queued unsent relay publications associated with [owner]. */
    fun cancelPendingEvents(owner: String) {
        session.messageQueue.removeByOwner(owner)
    }

    /**
     * Validates and ensures connections to extra NIP-17 kind-10050 DM relays, evicting the least
     * recently requested ones beyond a cap. Returns the normalized public relay URLs that are
     * eligible for DM fan-out.
     */
    fun ensureDirectMessageRelays(relayUrls: List<String>): List<String> =
        session.directMessages.ensureDirectMessageRelays(relayUrls)

    /**
     * Sends a direct-message event to the default relays plus any validated recipient kind-10050
     * relay hints. Connections always traverse the existing Tor-aware WebSocket client.
     */
    fun sendEventToDirectMessageRelays(
        event: NostrEvent,
        extraRelayUrls: List<String> = emptyList(),
        queueWhenOffline: Boolean = true,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        ttlMs: Long? = null
    ) = session.directMessages.sendEventToDirectMessageRelays(
        event, extraRelayUrls, queueWhenOffline, deliveryGuard, owner, ttlMs
    )

    /**
     * Sends an event that already went to the default DM relays to the validated recipient
     * inbox relays in [inboxRelayUrls] only, e.g. once a kind-10050 lookup completes.
     */
    fun sendEventToInboxRelays(
        event: NostrEvent,
        inboxRelayUrls: List<String>,
        queueWhenOffline: Boolean = true,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        ttlMs: Long? = null
    ) = session.directMessages.sendEventToInboxRelays(
        event, inboxRelayUrls, queueWhenOffline, deliveryGuard, owner, ttlMs
    )

    /** Whether a relay that carries direct messages is connected. */
    val isDirectMessageRelayConnected: Boolean
        get() = isDirectMessageRelayConnected(relays.value)

    fun isDirectMessageRelayConnected(relays: List<Relay>): Boolean =
        relays.any { it.isConnected && it.url in DEFAULT_RELAYS }

    /**
     * Publishes [event] to the connected default DM relays (plus any validated [extraRelayUrls])
     * and reports whether at least one connected relay accepted it via NIP-01 `OK`.
     * Unlike [sendEvent], nothing is queued for the default relays: the caller keeps the message
     * and retries. When [queueConnectingInboxes] is true, requested inbox relays that are still
     * connecting get the event queued, since the caller stops retrying once a default relay accepts
     * it. Ephemeral payloads (such as Crew live location pins) pass `queueConnectingInboxes = false`
     * so stale coordinates are never held in the queue.
     */
    fun sendEventConfirmed(
        event: NostrEvent,
        extraRelayUrls: List<String> = emptyList(),
        queueConnectingInboxes: Boolean = true,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        ttlMs: Long? = null,
        onResult: (Boolean) -> Unit
    ) = session.directMessages.sendEventConfirmed(
        event, extraRelayUrls, queueConnectingInboxes, deliveryGuard, owner, ttlMs, onResult
    )

    /** Whether any of the target relay URLs currently has an active connection. */
    fun isAnyRelayConnected(relayUrls: Collection<String>): Boolean =
        session.statuses.isAnyRelayConnected(relayUrls)

    /** Publish an event to the built-in default relay set (e.g., for opt-in public identity posts). */
    fun sendEventToDefaultRelays(event: NostrEvent, liveLocationToken: Long? = null) {
        sendEvent(event, DEFAULT_RELAYS, liveLocationToken)
    }

    // --- Subscriptions ---

    /**
     * Subscribe to events matching a filter
     * The subscription will be automatically re-established on reconnection
     */
    fun subscribe(
        filter: NostrFilter,
        id: String = generateSubscriptionId(),
        handler: (NostrEvent) -> Unit,
        targetRelayUrls: List<String>? = null,
        owner: String = OWNER_LEGACY,
        liveLocationToken: Long? = null,
        observeOnly: Boolean = false,
        onEose: (() -> Unit)? = null
    ): String {
        session.subscriptions.subscribe(
            SubscriptionInfo(
                id = id,
                filter = filter,
                handler = handler,
                targetRelayUrls = targetRelayUrls?.toSet(),
                owner = owner,
                liveLocationToken = liveLocationToken,
                observeOnly = observeOnly,
                onEose = onEose
            )
        )
        return id
    }

    private fun generateSubscriptionId(): String {
        return "sub-${UUID.randomUUID()}"
    }

    /**
     * Unsubscribe from a subscription
     */
    fun unsubscribe(id: String) = session.subscriptions.unsubscribe(id)

    fun unsubscribeOwner(owner: String) = session.subscriptions.unsubscribeOwner(owner)

    /**
     * Get the count of active subscriptions
     */
    fun getActiveSubscriptionCount(): Int = session.activeSubscriptions.size

    /**
     * Get information about all active subscriptions (for debugging)
     */
    fun getActiveSubscriptions(): Map<String, SubscriptionInfo> = session.activeSubscriptions.toMap()

    /**
     * Validate subscription consistency across all relays
     * Returns a report of any inconsistencies found
     */
    fun validateSubscriptionConsistency(): SubscriptionConsistencyReport =
        session.subscriptionValidator.validateSubscriptionConsistency()

    /**
     * Get detailed status for all relays (immutable snapshots with live message counters).
     */
    fun getRelayStatuses(): List<Relay> = session.statuses.getRelayStatuses()

    // --- Teardown ---

    /**
     * Clear all subscription tracking, message handlers, routing caches, and queued messages.
     * Intended for panic/reset flows prior to reconnecting and re-subscribing from scratch.
     */
    fun clearAllSubscriptions() = session.clearAllSubscriptions()

    /**
     * Clear the event deduplication cache (useful for testing or debugging)
     */
    fun clearDeduplicationCache() = session.clearDeduplicationCache()

    /**
     * Clear all subscription tracking, deduplication cache, message queue, and connections for panic mode.
     *
     * When [reconnect] is true and connectivity was desired, comes back online from scratch on the
     * default relays. Pass false to stay offline when the wipe could not be confirmed.
     */
    fun clearAllOnPanic(reconnect: Boolean) = session.clearAllOnPanic(reconnect)
}
