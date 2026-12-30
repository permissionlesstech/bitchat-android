package com.bitchat.android.nostr

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorCircuitHealth
import com.bitchat.android.net.TorCircuits
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import okhttp3.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages WebSocket connections to Nostr relays
 * Compatible with iOS implementation with Android-specific optimizations
 */
class NostrRelayManager internal constructor(
    private val webSocketFactory: () -> WebSocket.Factory,
    private val scope: CoroutineScope,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val awaitTorRoute: suspend (Long) -> Boolean = { timeoutMs ->
        val tor = ArtiTorManager.getInstance()
        if (tor.currentSocksAddress() != null && !tor.isProxyEnabled()) {
            tor.awaitSelectedRoute(timeoutMs)
        } else {
            true
        }
    },
    private val torCircuits: Flow<TorCircuits> =
        ArtiTorManager.getInstance().statusFlow.map { it.circuits },
    private val tryTorCircuit: suspend (host: String, port: Int) -> Unit = { host, port ->
        ArtiTorManager.getInstance().tryCircuit(host, port)
    },
    private val backgroundStateFlow: StateFlow<Boolean>? = null,
    private val closestRelaysForGeohash: (String, Int) -> List<String> = RelayDirectory::closestRelaysForGeohash,
    private val ephemeralUplinkIdleTimeoutMs: Long = EPHEMERAL_UPLINK_IDLE_RELEASE_MS
) {

    private constructor() : this(
        webSocketFactory = { com.bitchat.android.net.OkHttpProvider.webSocketClient() },
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    )

    companion object {
        /**
         * Relays that carry private messages, the same set as iOS `builtInRelays`.
         *
         * A relay belongs here only if it returns the NIP-59 gift wraps (kind 1059) it accepts,
         * without NIP-42 AUTH, and works over Tor. An `OK` alone is not enough: relay.damus.io
         * acknowledges gift wraps and then never serves them.
         *
         * Declared before [shared], whose `init` block reads it.
         */
        private val DEFAULT_RELAYS = listOf(
            "wss://relay.primal.net",
            "wss://relay.ditto.pub",
            "wss://nostr.bitcoiner.social",
            "wss://nostr.data.haus"
        )

        /**
         * Default relay of v2.2.0 that still delivers private messages, though it refuses Tor.
         * Without it, location-channel DMs with that version share only relay.primal.net.
         * The other two defaults of v2.2.0 no longer deliver. Remove once v2.2.0 is rare.
         */
        private const val LEGACY_GEOHASH_DM_RELAY = "wss://offchain.pub"

        @JvmStatic
        val shared = NostrRelayManager()
        
        private const val TAG = "NostrRelayManager"
        private const val MAX_QUEUED_EVENTS = 500
        // Only reset exponential reconnect backoff if a relay stayed connected at least this long.
        // Prevents flapping relays that accept WebSocket upgrade and immediately close from
        // spinning at INITIAL_BACKOFF_INTERVAL_MS (1s) forever through Tor.
        private const val STABLE_CONNECTION_RESET_MS = 30_000L
        // When the app is in the background and at least one other relay is already healthy,
        // throttle persistently failing relays so dead endpoints stop waking Tor/TLS every 5m.
        private const val BACKGROUND_DEAD_RELAY_BACKOFF_MS = 15 * 60_000L
        private const val BACKGROUND_DEAD_RELAY_MIN_ATTEMPTS = 4
        private const val PUBLISH_CONFIRMATION_TIMEOUT_MS = 10_000L
        /** A caller that waits for a confirmation gets to try again after this long in line. */
        private const val MAX_CONFIRMED_WAIT_MS = 60_000L
        /** What is only true right now is not sent much later. */
        private const val MAX_EPHEMERAL_WAIT_MS = 10_000L
        private const val MAX_RATE_LIMITED_ATTEMPTS = 4
        private const val MAX_DIRECT_MESSAGE_EXTRA_RELAYS = 32
        /** Inbox relays still owed queued events may stay beyond the cap, up to this many. */
        private const val MAX_DIRECT_MESSAGE_EXTRA_RELAYS_WITH_PENDING = 2 * MAX_DIRECT_MESSAGE_EXTRA_RELAYS
        internal const val MAX_EPHEMERAL_UPLINK_RELAYS = 16
        /** Ephemeral uplink relays still owed queued events may stay beyond the cap, up to this many. */
        internal const val MAX_EPHEMERAL_UPLINK_RELAYS_WITH_PENDING = 2 * MAX_EPHEMERAL_UPLINK_RELAYS
        internal const val EPHEMERAL_UPLINK_IDLE_RELEASE_MS = 30_000L
        const val OWNER_LEGACY = "legacy"
        const val OWNER_BACKGROUND = "background"
        
        /**
         * Get instance for Android compatibility (context-aware calls)
         */
        fun getInstance(context: android.content.Context): NostrRelayManager {
            shared.appContext = context.applicationContext
            shared.ensureNetworkCallbackRegistered()
            shared.ensureBackgroundObserverRegistered()
            return shared
        }

        // Reconnect backoff lives in RelayReconnectPolicy.

        // Track gift-wraps we initiated for logging (bounded so unacknowledged/timed-out publishes
        // can never leak memory and cleared on panic wipe).
        internal const val MAX_PENDING_GIFT_WRAP_IDS = 2_048
        private val pendingGiftWrapIDs = LinkedHashSet<String>()

        fun registerPendingGiftWrap(id: String) {
            synchronized(pendingGiftWrapIDs) {
                pendingGiftWrapIDs.remove(id)
                if (pendingGiftWrapIDs.size >= MAX_PENDING_GIFT_WRAP_IDS) {
                    val iterator = pendingGiftWrapIDs.iterator()
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    }
                }
                pendingGiftWrapIDs.add(id)
            }
        }

        internal fun consumePendingGiftWrap(id: String): Boolean =
            synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.remove(id) }

        internal fun clearPendingGiftWraps() {
            synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.clear() }
        }

        internal fun pendingGiftWrapCount(): Int =
            synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.size }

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
    
    // Published state
    private val _relays = MutableStateFlow<List<Relay>>(emptyList())
    val relays: StateFlow<List<Relay>> = _relays.asStateFlow()
    
    private val _isConnected = MutableStateFlow<Boolean>(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    
    // Internal state
    private val sessionLock = Any()
    private val relaysList = mutableListOf<Relay>()
    private val connections = ConcurrentHashMap<String, WebSocket>()
    private val socketRoutes = ConcurrentHashMap<WebSocket, Long>()
    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private val backgroundThrottledRelays = ConcurrentHashMap.newKeySet<String>()
    private val desiredConnected = AtomicBoolean(false)
    private val panicReconnectWithheld = AtomicBoolean(false)
    private val subscriptions = ConcurrentHashMap<String, Set<String>>() // relay URL -> subscription IDs
    private val messageHandlers = ConcurrentHashMap<String, (NostrEvent) -> Unit>()
    
    // Persistent subscription tracking for robust reconnection
    private val activeSubscriptions = ConcurrentHashMap<String, SubscriptionInfo>() // subscription ID -> info
    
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
    
    // Event deduplication system
    private val eventDeduplicator = NostrEventDeduplicator.getInstance()
    
    // Bounded per-relay delivery queue for reconnect reliability.
    private val messageQueue = NostrPendingEventQueue(MAX_QUEUED_EVENTS, monotonicClockMs)
    private val publishConfirmations = NostrPublishConfirmations()
    private val pacer = RelaySendPacer(scope, monotonicClockMs)
    private val unansweredEvents = NostrUnansweredEvents()

    private data class QueuedDelivery(val queueId: Long, val relayUrl: String, val webSocket: WebSocket)

    /** What is being delivered, as a socket takes events before it is open and asks for them once it is. */
    private val activeDeliveries = ConcurrentHashMap.newKeySet<QueuedDelivery>()
    
    // Subscription validation timer
    private var subscriptionValidationJob: Job? = null
    private val powerManager: com.bitchat.android.mesh.PowerManager?
        get() = appContext?.let { com.bitchat.android.mesh.PowerManager.getInstance(it) }
    @Volatile private var appContext: android.content.Context? = null

    // Network connectivity awareness: pause reconnect churn when offline and heal immediately on return.
    private val networkAvailable = AtomicBoolean(true)
    private val networkCallbackRegistered = AtomicBoolean(false)
    private val backgroundObserverStarted = AtomicBoolean(false)
    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null

    private fun isAppBackgrounded(): Boolean =
        backgroundStateFlow?.value ?: (powerManager?.profile?.value?.isBackground == true)

    private fun ensureBackgroundObserverRegistered() {
        val bgFlow = backgroundStateFlow
            ?: powerManager?.profile?.map { it.isBackground }?.distinctUntilChanged()
            ?: return
        if (!backgroundObserverStarted.compareAndSet(false, true)) return
        scope.launch {
            var wasBackground = isAppBackgrounded()
            bgFlow.collect { nowBackground ->
                if (wasBackground && !nowBackground && desiredConnected.get() && networkAvailable.get()) {
                    // Cancel long background backoff timers and recover disconnected relays immediately on foregrounding.
                    backgroundThrottledRelays.clear()
                    reconnectJobs.values.forEach(Job::cancel)
                    reconnectJobs.clear()
                    reconnectDisconnectedRelays(resetBackoff = true)
                }
                wasBackground = nowBackground
            }
        }
    }

    private fun ensureNetworkCallbackRegistered() {
        val ctx = appContext ?: return
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: run {
                networkCallbackRegistered.set(false)
                return
            }
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            networkAvailable.set(
                activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
            )
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    onNetworkAvailable()
                }

                override fun onLost(network: Network) {
                    val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (_: Exception) { null }
                    val stillOnline = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                    if (!stillOnline) onNetworkLost()
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            connectivityCallback = callback
        } catch (e: Exception) {
            networkCallbackRegistered.set(false)
            networkAvailable.set(true)
        }
    }

    internal fun onNetworkAvailable() {
        val wasOffline = !networkAvailable.getAndSet(true)
        if (desiredConnected.get() && wasOffline) {
            Log.i(TAG, "Network restored; reconnecting disconnected Nostr relays")
            reconnectDisconnectedRelays(resetBackoff = true)
        }
    }

    /**
     * Pauses reconnecting while there is no network at all. Sockets do not outlive the network, but
     * without this only a missed ping would tell, up to 90 seconds later. Until then messages would go
     * nowhere, and the relays would not reconnect when the network returns.
     */
    internal fun onNetworkLost() {
        networkAvailable.set(false)
        // Pause reconnect timers while completely offline to avoid burning Tor/CPU.
        backgroundThrottledRelays.clear()
        reconnectJobs.values.forEach(Job::cancel)
        reconnectJobs.clear()
        // Not a copy: making one of a map that changes meanwhile can fail.
        connections.forEach { (relayUrl, webSocket) ->
            socketRoutes.remove(webSocket)
            webSocket.cancel()
            handleDisconnection(relayUrl, webSocket, IOException("No network"))
        }
    }

    /** Tries one relay after another for as long as [health] leaves a question open. */
    private suspend fun probeTor(health: TorCircuitHealth) {
        val probed = mutableListOf<String>()
        var probes = 0
        var elapsedMs = 0L
        while (true) {
            val delayMs = TorProbePolicy.nextDelayMs(health, probes, elapsedMs, isAppBackgrounded())
                ?: return
            delay(delayMs)
            elapsedMs += delayMs
            if (!desiredConnected.get() || !networkAvailable.get()) continue
            val relay = nextRelayToProbe(probed) ?: continue
            probes++
            probed.remove(relay.url)
            probed.add(relay.url)
            // Not children of this coroutine: an answer ends the probing, but not the connect.
            if (relay.isConnected) {
                scope.launchIfAllowed(relay.url) { tryOpenRelay(relay.url) }
            } else {
                backgroundThrottledRelays.remove(relay.url)
                reconnectJobs.remove(relay.url)?.cancel()
                scope.launchIfAllowed(relay.url) { connectToRelay(relay.url, it) }
            }
        }
    }

    /** An open socket reveals nothing by itself: it may be idle, or dead unnoticed. */
    private suspend fun tryOpenRelay(url: String) {
        val job = currentCoroutineContext().job
        openRelayTries.add(job)
        try {
            if (!desiredConnected.get() || !networkAvailable.get()) return
            val address = Request.Builder().url(url).build().url
            tryTorCircuit(address.host, address.port)
        } finally {
            openRelayTries.remove(job)
        }
    }

    /**
     * The relay tried longest ago, because only different relays settle the matter. Relays that are
     * connecting are left out, as they will have an answer soon.
     */
    private fun nextRelayToProbe(probed: List<String>): Relay? {
        val candidates = synchronized(relaysList) {
            relaysList
                .sortedWith(compareBy({ probed.indexOf(it.url) }, { it.lastDisconnectedAt ?: 0L }))
                .map { it.copy() }
        }
        return candidates.firstOrNull {
            it.isConnected == connections.containsKey(it.url) && authorizeRelayConnection(it.url).first
        }
    }

    /**
     * Runs [action] if the relay may be contacted. Losing access to the live location cancels it
     * when the relay depends on that access. The job is registered before access is checked again,
     * so that a revocation at any moment is seen either by the check or by the job.
     */
    private fun CoroutineScope.launchIfAllowed(url: String, action: suspend (liveToken: Long?) -> Unit) {
        val (allowed, liveToken) = authorizeRelayConnection(url)
        if (!allowed) return
        val job = launch(start = CoroutineStart.LAZY) {
            if (authorizeRelayConnection(url, liveToken).first) action(liveToken)
        }
        if (liveToken != null) {
            liveLocationConnectionJobs.add(job)
            job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
        }
        job.start()
    }

    internal fun reconnectDisconnectedRelays(resetBackoff: Boolean) {
        if (!desiredConnected.get()) return
        val snapshot = synchronized(relaysList) {
            if (resetBackoff) {
                relaysList.forEach { relay ->
                    if (!relay.isConnected) {
                        relay.reconnectAttempts = 0
                        relay.nextReconnectTime = null
                    }
                }
            }
            relaysList.map { it.url }
        }
        scope.launch {
            snapshot.forEach { url ->
                if (!desiredConnected.get()) return@launch
                if (!connections.containsKey(url)) launchIfAllowed(url) { connectToRelay(url, it) }
            }
        }
    }
    
    // WebSocket factory, resolved per connection (via provider to honor Tor)
    private val httpClient: WebSocket.Factory
        get() = webSocketFactory()

    private val gson by lazy { NostrRequest.createGson() }
    
    private data class OwnerRelayLease(
        val relayUrls: Set<String>,
        val liveLocationToken: Long?
    )

    private data class EphemeralRelayEntry(
        val owners: MutableSet<String>,
        var liveLocationToken: Long?,
        var idleReleaseJob: Job? = null
    )

    // Per-geohash relay selection
    private val geohashToRelays = ConcurrentHashMap<String, Set<String>>() // geohash -> relay URLs
    private val liveGeohashTokens = ConcurrentHashMap<String, Long>()
    private val liveLocationRelayTokens = ConcurrentHashMap<String, Long>()
    /** Released before live location was turned off, which is when [pacer] has to forget them. */
    private val releasedLiveRelayUrls = ConcurrentHashMap.newKeySet<String>()
    /** The sockets in [connections] that are open. The others still connect. */
    private val openSockets = ConcurrentHashMap<String, WebSocket>()
    private val nonLiveRelayUrls = ConcurrentHashMap.newKeySet<String>()
    private val ownerRelayLeases = ConcurrentHashMap<String, OwnerRelayLease>()
    /**
     * Bounded LRU pool for ephemeral geo-relay uplinks (e.g. peer-deposited bridge/gateway events).
     * Never promotes live-location relays into [nonLiveRelayUrls]. Guarded by itself.
     */
    private val ephemeralUplinkRelays = LinkedHashMap<String, EphemeralRelayEntry>(16, 0.75f, true)
    /**
     * Recipient kind-10050 inbox relays in least-recently-used order (access-ordered), capped at
     * [MAX_DIRECT_MESSAGE_EXTRA_RELAYS]. Guarded by itself.
     */
    private val directMessageExtraRelayUrls = LinkedHashMap<String, Unit>(16, 0.75f, true)
    private val liveLocationConnectionJobs = ConcurrentHashMap.newKeySet<Job>()
    private val openRelayTries = ConcurrentHashMap.newKeySet<Job>()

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
        if (!isNetworkActionAllowed(liveLocationToken)) return
        try {
            val nearest = closestRelaysForGeohash(geohash, nRelays)
            val selected = if (includeDefaults) {
                (nearest + Companion.defaultRelays()).toSet()
            } else nearest.toSet()
            if (selected.isEmpty()) {
                Log.w(TAG, "No relays selected for a geohash")
                return
            }
            runNetworkAction(liveLocationToken) {
                geohashToRelays[geohash] = selected
                if (liveLocationToken == null) {
                    liveGeohashTokens.remove(geohash)
                    nonLiveRelayUrls.addAll(selected)
                } else {
                    liveGeohashTokens[geohash] = liveLocationToken
                    selected.forEach { relayUrl ->
                        if (relayUrl !in nonLiveRelayUrls) {
                            liveLocationRelayTokens[relayUrl] = liveLocationToken
                        }
                    }
                }
                ensureConnectionsFor(selected, liveLocationToken)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to ensure geohash relays")
        }
    }

    /**
     * Connect to an explicit relay set that carries no location meaning, such as the globe
     * picker's worldwide activity sweep. Pair with [releaseRelays].
     */
    fun connectToRelays(relayUrls: Collection<String>) {
        val urls = relayUrls.filter { it.isNotBlank() }.toSet()
        if (urls.isEmpty()) return
        // A relay held only for a live-location channel keeps its live gating.
        val connectable = urls.filterTo(mutableSetOf()) {
            !liveLocationRelayTokens.containsKey(it) || it in nonLiveRelayUrls
        }
        nonLiveRelayUrls.addAll(connectable)
        ensureConnectionsFor(connectable)
    }

    /**
     * Disconnect relays from [connectToRelays] that nothing else needs: not a default relay,
     * not routed for a geohash, not leased/ephemeral, and not targeted by any remaining subscription.
     */
    fun releaseRelays(relayUrls: Collection<String>) {
        val routed = buildSet { geohashToRelays.values.forEach { addAll(it) } }
        val targeted = buildSet {
            activeSubscriptions.values.forEach { info -> info.targetRelayUrls?.let { addAll(it) } }
        }
        val leased = buildSet { ownerRelayLeases.values.forEach { addAll(it.relayUrls) } }
        val ephemeral = synchronized(ephemeralUplinkRelays) { ephemeralUplinkRelays.keys.toSet() }
        val dmExtras = synchronized(directMessageExtraRelayUrls) { directMessageExtraRelayUrls.keys.toSet() }
        val releasable = relayUrls.toSet() -
            DEFAULT_RELAYS.toSet() -
            routed -
            targeted -
            leased -
            ephemeral -
            dmExtras
        if (releasable.isEmpty()) return
        releasable.forEach { url ->
            backgroundThrottledRelays.remove(url)
            reconnectJobs.remove(url)?.cancel()
            dropSocket(url)?.close(1000, "Released")
            subscriptions.remove(url)
            nonLiveRelayUrls.remove(url)
        }
        synchronized(relaysList) {
            relaysList.removeAll { it.url in releasable }
        }
        updateRelaysList()
        updateConnectionStatus()
        wakeDegradedBackgroundRelays()
    }

    /**
     * Acquires or replaces an owner-scoped geohash relay lease (e.g. for Mesh Bridge rendezvous)
     * without mutating persistent user geohash routing ([geohashToRelays] / [nonLiveRelayUrls]).
     * Relays dropped from a replaced lease are released immediately if nothing else needs them.
     */
    fun acquireGeohashRelayLease(
        leaseKey: String,
        geohashes: Collection<String>,
        nRelays: Int = 5,
        includeDefaults: Boolean = false,
        liveLocationToken: Long? = null
    ): List<String> {
        if (leaseKey.isBlank() || geohashes.isEmpty()) return emptyList()
        if (!isNetworkActionAllowed(liveLocationToken)) return emptyList()
        val selected = linkedSetOf<String>()
        try {
            geohashes.forEach { geohash ->
                selected.addAll(closestRelaysForGeohash(geohash, nRelays))
            }
            if (includeDefaults) {
                selected.addAll(DEFAULT_RELAYS)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve leased geohash relays")
            return emptyList()
        }
        if (selected.isEmpty()) return emptyList()

        var previousUrls: Set<String> = emptySet()
        val allowed = runNetworkAction(liveLocationToken) {
            previousUrls = ownerRelayLeases.put(
                leaseKey,
                OwnerRelayLease(relayUrls = selected.toSet(), liveLocationToken = liveLocationToken)
            )?.relayUrls ?: emptySet()
            if (liveLocationToken != null) {
                selected.forEach { relayUrl ->
                    if (relayUrl !in nonLiveRelayUrls && !hasNonLiveLeaseExcluding(relayUrl, leaseKey)) {
                        liveLocationRelayTokens[relayUrl] = liveLocationToken
                    }
                }
            }
            ensureConnectionsFor(selected, liveLocationToken)
        }
        if (!allowed) return emptyList()
        val dropped = previousUrls - selected
        if (dropped.isNotEmpty()) {
            releaseUnusedLeasedRelays(dropped)
        }
        return selected.toList()
    }

    /** Releases an owner-scoped relay lease and disconnects relays no longer needed elsewhere. */
    fun releaseRelayLease(leaseKey: String) {
        val removed = ownerRelayLeases.remove(leaseKey) ?: return
        if (removed.relayUrls.isNotEmpty()) {
            releaseUnusedLeasedRelays(removed.relayUrls)
        }
    }

    /** Immediately releases ephemeral uplink relays owned solely by [owner]. */
    fun releaseEphemeralRelays(owner: String) {
        val toRelease = mutableListOf<String>()
        synchronized(ephemeralUplinkRelays) {
            val iterator = ephemeralUplinkRelays.entries.iterator()
            while (iterator.hasNext()) {
                val (url, entry) = iterator.next()
                entry.owners.remove(owner)
                if (entry.owners.isEmpty()) {
                    entry.idleReleaseJob?.cancel()
                    iterator.remove()
                    toRelease += url
                }
            }
        }
        if (toRelease.isNotEmpty()) {
            releaseUnusedLeasedRelays(toRelease)
        }
    }

    /**
     * Get relays mapped to a geohash (empty list if none configured).
     */
    fun getRelaysForGeohash(geohash: String): List<String> {
        return geohashToRelays[geohash]?.toList() ?: emptyList()
    }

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
        ).also { subscriptionId ->
            activeSubscriptions[subscriptionId]?.let { subscription ->
                activeSubscriptions[subscriptionId] =
                    subscription.copy(originGeohash = geohash)
            }
        }
    }

    /**
     * Send an event specifically to a geohash's relays (+ optional defaults).
     *
     * Set [fallbackToDefaults] to false for bridge/gateway traffic so empty geo-relay lookups
     * never leak cell-scoped events onto default DM relays.
     *
     * Set [ephemeral] to true for one-shot bridge/gateway uplinks so peer-deposited geohashes
     * never overwrite persistent user [geohashToRelays] / [liveGeohashTokens] state, never promote
     * live-location relays into [nonLiveRelayUrls], and stay bounded with automatic idle release.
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
        ttlMs: Long? = null,
        priority: RelayPriority = RelayPriority.MESSAGE
    ): Boolean {
        if (!isNetworkActionAllowed(liveLocationToken)) return false
        if (deliveryGuard?.invoke() == false) return false
        val relayUrls = if (ephemeral) {
            acquireEphemeralGeohashRelays(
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
            return sendEvent(
                event = event,
                relayUrls = Companion.defaultRelays(),
                liveLocationToken = liveLocationToken,
                owner = owner,
                deliveryGuard = deliveryGuard,
                queueWhenOffline = queueWhenOffline,
                ttlMs = ttlMs,
                priority = priority
            )
        }
        return sendEvent(
            event = event,
            relayUrls = relayUrls,
            liveLocationToken = liveLocationToken,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs,
            priority = priority
        )
    }

    // --- Internal helpers ---

    private fun acquireEphemeralGeohashRelays(
        geohash: String,
        nRelays: Int,
        includeDefaults: Boolean,
        liveLocationToken: Long?,
        owner: String?
    ): List<String> {
        if (!isNetworkActionAllowed(liveLocationToken)) return emptyList()
        val selected = try {
            val nearest = closestRelaysForGeohash(geohash, nRelays)
            if (includeDefaults) (nearest + DEFAULT_RELAYS).toSet() else nearest.toSet()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve ephemeral geohash relays")
            return emptyList()
        }
        if (selected.isEmpty()) return emptyList()

        val ownerKey = owner ?: ""
        val evicted = mutableListOf<String>()
        val allowed = runNetworkAction(liveLocationToken) {
            val needsEphemeralSlot = selected.filterNot { url ->
                url in DEFAULT_RELAYS ||
                    url in nonLiveRelayUrls ||
                    hasOwnerLeaseFor(url) ||
                    // A relay already held by a live-location channel keeps its live gating
                    // and is never promoted into a non-live ephemeral slot.
                    (liveLocationToken == null && liveLocationRelayTokens.containsKey(url))
            }
            if (needsEphemeralSlot.isNotEmpty()) {
                synchronized(ephemeralUplinkRelays) {
                    needsEphemeralSlot.forEach { url ->
                        val existing = ephemeralUplinkRelays[url]
                        if (existing != null) {
                            existing.owners.add(ownerKey)
                            if (liveLocationToken != null && existing.liveLocationToken != null) {
                                existing.liveLocationToken = liveLocationToken
                            }
                            scheduleEphemeralIdleReleaseLocked(url, existing)
                        } else {
                            val entry = EphemeralRelayEntry(
                                owners = mutableSetOf(ownerKey),
                                liveLocationToken = liveLocationToken
                            )
                            ephemeralUplinkRelays[url] = entry
                            scheduleEphemeralIdleReleaseLocked(url, entry)
                        }
                        if (liveLocationToken != null &&
                            url !in nonLiveRelayUrls &&
                            !hasNonLiveLeaseFor(url)
                        ) {
                            liveLocationRelayTokens[url] = liveLocationToken
                        }
                    }
                    val requested = needsEphemeralSlot.toSet()
                    val iterator = ephemeralUplinkRelays.entries.iterator()
                    while (ephemeralUplinkRelays.size > MAX_EPHEMERAL_UPLINK_RELAYS && iterator.hasNext()) {
                        val (url, entry) = iterator.next()
                        if (url in requested) continue
                        if (ephemeralUplinkRelays.size <= MAX_EPHEMERAL_UPLINK_RELAYS_WITH_PENDING &&
                            messageQueue.hasPendingFor(url)
                        ) {
                            continue
                        }
                        entry.idleReleaseJob?.cancel()
                        messageQueue.removeRelayForOwners(url, entry.owners)
                        iterator.remove()
                        evicted += url
                    }
                }
            }
            ensureConnectionsFor(selected, liveLocationToken)
        }
        if (evicted.isNotEmpty()) {
            releaseUnusedLeasedRelays(evicted)
        }
        return if (allowed) selected.toList() else emptyList()
    }

    private fun scheduleEphemeralIdleReleaseLocked(url: String, entry: EphemeralRelayEntry) {
        entry.idleReleaseJob?.cancel()
        val timeoutMs = ephemeralUplinkIdleTimeoutMs
        if (timeoutMs <= 0L) return
        entry.idleReleaseJob = scope.launch {
            delay(timeoutMs)
            val shouldRelease = synchronized(ephemeralUplinkRelays) {
                val current = ephemeralUplinkRelays[url]
                if (current !== entry) return@synchronized false
                val connected = synchronized(relaysList) {
                    relaysList.any { it.url == url && it.isConnected }
                }
                if (connected && messageQueue.hasPendingFor(url)) {
                    scheduleEphemeralIdleReleaseLocked(url, current)
                    return@synchronized false
                }
                messageQueue.removeRelayForOwners(url, current.owners)
                ephemeralUplinkRelays.remove(url)
                true
            }
            if (shouldRelease) {
                releaseUnusedLeasedRelays(listOf(url))
            }
        }
    }

    private fun onEphemeralRelayDelivered(relayUrl: String) {
        synchronized(ephemeralUplinkRelays) {
            val entry = ephemeralUplinkRelays[relayUrl] ?: return
            if (!messageQueue.hasPendingFor(relayUrl)) {
                scheduleEphemeralIdleReleaseLocked(relayUrl, entry)
            }
        }
    }

    private fun releaseUnusedLeasedRelays(relayUrls: Collection<String>) {
        if (relayUrls.isEmpty()) return
        val routed = buildSet { geohashToRelays.values.forEach { addAll(it) } }
        val targeted = buildSet {
            activeSubscriptions.values.forEach { info -> info.targetRelayUrls?.let { addAll(it) } }
        }
        val leased = buildSet { ownerRelayLeases.values.forEach { addAll(it.relayUrls) } }
        val ephemeral = synchronized(ephemeralUplinkRelays) { ephemeralUplinkRelays.keys.toSet() }
        val dmExtras = synchronized(directMessageExtraRelayUrls) { directMessageExtraRelayUrls.keys.toSet() }
        val releasable = relayUrls.toSet() -
            DEFAULT_RELAYS.toSet() -
            nonLiveRelayUrls -
            routed -
            targeted -
            leased -
            ephemeral -
            dmExtras
        if (releasable.isEmpty()) return
        releasable.forEach { url ->
            backgroundThrottledRelays.remove(url)
            reconnectJobs.remove(url)?.cancel()
            dropSocket(url)?.close(1000, "Released")
            subscriptions.remove(url)
            if (liveLocationRelayTokens.remove(url) != null) releasedLiveRelayUrls += url
        }
        synchronized(relaysList) {
            relaysList.removeAll { it.url in releasable }
        }
        updateRelaysList()
        updateConnectionStatus()
        wakeDegradedBackgroundRelays()
    }

    private fun hasOwnerLeaseFor(relayUrl: String): Boolean =
        ownerRelayLeases.values.any { relayUrl in it.relayUrls }

    private fun hasNonLiveLeaseExcluding(relayUrl: String, excludedLeaseKey: String): Boolean {
        if (ownerRelayLeases.any { (key, lease) ->
                key != excludedLeaseKey && lease.liveLocationToken == null && relayUrl in lease.relayUrls
            }
        ) {
            return true
        }
        return synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays[relayUrl]?.let { it.liveLocationToken == null } == true
        }
    }

    private fun hasNonLiveLeaseFor(relayUrl: String): Boolean {
        if (ownerRelayLeases.values.any { it.liveLocationToken == null && relayUrl in it.relayUrls }) {
            return true
        }
        return synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays[relayUrl]?.let { it.liveLocationToken == null } == true
        }
    }

    private fun isNetworkActionAllowed(liveLocationToken: Long?): Boolean =
        liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)

    /**
     * Fail-closed relay connection authorization:
     * - Relays in [nonLiveRelayUrls] (defaults, teleported geohashes, globe sweeps) connect
     *   without a live-location token.
     * - Any relay tracked in [liveLocationRelayTokens] MUST carry an active, currently-tracked
     *   token accepted by [LiveLocationPrivacyGate]; live gating always takes precedence over
     *   ephemeral/bridge leases.
     * - Non-live owner-scoped or ephemeral bridge leases connect without a live-location token
     *   while their lease remains active.
     * - Any other relay fails closed.
     */
    private fun authorizeRelayConnection(
        relayUrl: String,
        explicitToken: Long? = null
    ): Pair<Boolean, Long?> {
        if (relayUrl in nonLiveRelayUrls) return true to null
        val trackedToken = liveLocationRelayTokens[relayUrl]
        if (trackedToken != null) {
            val token = explicitToken ?: trackedToken
            return if (token == trackedToken && LiveLocationPrivacyGate.accepts(token)) {
                true to token
            } else {
                false to null
            }
        }
        if (hasNonLiveLeaseFor(relayUrl)) return true to null
        return false to null
    }

    private fun runNetworkAction(
        liveLocationToken: Long?,
        action: () -> Unit
    ): Boolean = if (liveLocationToken == null) {
        action()
        true
    } else {
        LiveLocationPrivacyGate.runIfAllowed(liveLocationToken, action)
    }

    /**
     * Privacy teardown is allowed to bypass an already-revoked token solely to stop
     * server-side delivery. Live subscription IDs are opaque, so CLOSE carries no
     * geohash. If a CLOSE cannot be queued, fail closed by dropping that socket.
     */
    private fun closeSubscriptionsOnConnectedRelays(subscriptionIds: Set<String>) {
        if (subscriptionIds.isEmpty()) return

        val closeTargets = NostrLiveSubscriptionPrivacy.closeTargets(
            liveSubscriptionIds = subscriptionIds,
            subscriptionsByRelay = subscriptions,
        )
        closeTargets.forEach { (relayUrl, relaySubscriptionIds) ->
            val webSocket = connections[relayUrl] ?: return@forEach
            for (subscriptionId in relaySubscriptionIds) {
                val request = NostrRequest.Close(subscriptionId)
                val message = gson.toJson(request, NostrRequest::class.java)
                val closeQueued = runCatching { sendOnCurrentRoute(relayUrl, webSocket, message) }
                    .getOrDefault(false)
                if (!closeQueued) {
                    dropSocket(relayUrl, webSocket)
                    subscriptions.remove(relayUrl)
                    webSocket.cancel()
                    updateRelayStatus(
                        relayUrl,
                        isConnected = false,
                        error = IllegalStateException("Failed to close revoked subscription")
                    )
                    if (desiredConnected.get() && relayUrl in nonLiveRelayUrls) {
                        scope.launch { connectToRelay(relayUrl, liveLocationToken = null) }
                    }
                    break
                }
            }
        }
    }

    private fun revokeLiveLocationAccess() {
        liveLocationConnectionJobs.forEach(Job::cancel)
        liveLocationConnectionJobs.clear()

        val liveSubscriptionIds = activeSubscriptions.values
            .filter { it.liveLocationToken != null }
            .mapTo(mutableSetOf()) { it.id }
        closeSubscriptionsOnConnectedRelays(liveSubscriptionIds)
        liveSubscriptionIds.forEach { id ->
            activeSubscriptions.remove(id)
            messageHandlers.remove(id)
        }
        subscriptions.replaceAll { _, ids -> ids - liveSubscriptionIds }

        messageQueue.removeLiveLocationEvents()
        unansweredEvents.removeLiveLocationEvents()

        liveGeohashTokens.keys.forEach(geohashToRelays::remove)
        liveGeohashTokens.clear()

        val liveLeasedRelayUrls = mutableSetOf<String>()
        ownerRelayLeases.entries.removeIf { (_, lease) ->
            if (lease.liveLocationToken != null) {
                liveLeasedRelayUrls.addAll(lease.relayUrls)
                true
            } else {
                false
            }
        }
        synchronized(ephemeralUplinkRelays) {
            val iterator = ephemeralUplinkRelays.entries.iterator()
            while (iterator.hasNext()) {
                val (url, entry) = iterator.next()
                if (entry.liveLocationToken != null ||
                    (liveLocationRelayTokens.containsKey(url) && !messageQueue.hasPendingFor(url))
                ) {
                    entry.idleReleaseJob?.cancel()
                    iterator.remove()
                    liveLeasedRelayUrls.add(url)
                }
            }
        }
        val remainingNonLiveLeased = buildSet {
            ownerRelayLeases.values.forEach { if (it.liveLocationToken == null) addAll(it.relayUrls) }
            synchronized(ephemeralUplinkRelays) {
                ephemeralUplinkRelays.forEach { (url, entry) ->
                    if (entry.liveLocationToken == null) add(url)
                }
            }
        }

        val liveOnlyRelayUrls = (liveLocationRelayTokens.keys + liveLeasedRelayUrls)
            .filterNotTo(mutableSetOf()) { it in nonLiveRelayUrls || it in remainingNonLiveLeased }
        liveOnlyRelayUrls.forEach { relayUrl ->
            backgroundThrottledRelays.remove(relayUrl)
            dropSocket(relayUrl)?.cancel()
            subscriptions.remove(relayUrl)
            reconnectJobs.remove(relayUrl)?.cancel()
        }
        pacer.forget(liveOnlyRelayUrls + releasedLiveRelayUrls.filter { it !in nonLiveRelayUrls && it !in remainingNonLiveLeased })
        releasedLiveRelayUrls.clear()
        synchronized(relaysList) {
            relaysList.removeAll { it.url in liveOnlyRelayUrls }
        }
        liveLocationRelayTokens.clear()
        updateRelaysList()
        updateConnectionStatus()
        wakeDegradedBackgroundRelays()
    }

    private fun ensureConnectionsFor(
        relayUrls: Set<String>,
        liveLocationToken: Long? = null
    ) {
        if (!isNetworkActionAllowed(liveLocationToken)) return
        // Ensure relays are tracked for UI/status
        var addedAny = false
        synchronized(relaysList) {
            relayUrls.forEach { url ->
                if (relaysList.none { it.url == url }) {
                    relaysList.add(Relay(url))
                    addedAny = true
                }
            }
        }
        if (addedAny) updateRelaysList()

        if (!desiredConnected.get()) return
        val job = scope.launch {
            if (!desiredConnected.get() ||
                !isNetworkActionAllowed(liveLocationToken)
            ) return@launch
            relayUrls.forEach { relayUrl ->
                launch {
                    if (desiredConnected.get() &&
                        !connections.containsKey(relayUrl) &&
                        isNetworkActionAllowed(liveLocationToken)
                    ) {
                        connectToRelay(relayUrl, liveLocationToken)
                    }
                }
            }
        }
        if (liveLocationToken != null) {
            liveLocationConnectionJobs.add(job)
            job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
        }
    }

    init {
        try {
            relaysList.addAll(DEFAULT_RELAYS.map { Relay(it) })
            nonLiveRelayUrls.addAll(DEFAULT_RELAYS)
            _relays.value = relaysList.map { it.copy() }
            updateConnectionStatus()
            LiveLocationPrivacyGate.addRevocationListener(::revokeLiveLocationAccess)
            scope.launch {
                ArtiTorManager.getInstance().routeChanges.collect {
                    resetAllConnections()
                }
            }
            scope.launch {
                var wasFailing = false
                torCircuits.distinctUntilChanged().collectLatest { (health) ->
                    // One relay's retry is enough to show that Tor recovered from an outage. The
                    // others would otherwise sit out the backoff they built up during it.
                    val recovered = wasFailing && health != TorCircuitHealth.FAILING
                    wasFailing = health == TorCircuitHealth.FAILING
                    if (recovered) reconnectDisconnectedRelays(resetBackoff = true)
                    probeTor(health)
                }
            }
            if (backgroundStateFlow != null) {
                ensureBackgroundObserverRegistered()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize NostrRelayManager: ${e.message}", e)
            // Initialize with empty list as fallback
            _relays.value = emptyList()
            _isConnected.value = false
        }
    }
    
    /**
     * Connect to all configured relays
     */
    fun connect() {
        desiredConnected.set(true)
        ensureNetworkCallbackRegistered()
        val relayUrls = synchronized(relaysList) { relaysList.map { it.url } }
        Log.i(TAG, "Connecting to ${relayUrls.size} Nostr relays")
        scope.launch {
            relayUrls.forEach { url ->
                val (allowed, liveToken) = authorizeRelayConnection(url)
                if (allowed) {
                    val job = launch {
                        connectToRelay(url, liveToken)
                    }
                    if (liveToken != null) {
                        liveLocationConnectionJobs.add(job)
                        job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
                    }
                }
            }
        }
        
        // Start periodic subscription validation
        startSubscriptionValidation()
    }
    
    /**
     * Disconnect from all relays
     */
    fun disconnect() {
        Log.i(TAG, "Disconnecting from all Nostr relays")
        desiredConnected.set(false)

        // Stop subscription validation
        stopSubscriptionValidation()
        backgroundThrottledRelays.clear()
        reconnectJobs.values.forEach(Job::cancel)
        reconnectJobs.clear()
        liveLocationConnectionJobs.forEach(Job::cancel)
        liveLocationConnectionJobs.clear()
        openRelayTries.forEach(Job::cancel)

        val sockets = buildList { connections.values.forEach { add(it) } }
        connections.clear()
        openSockets.clear()
        sockets.forEach { webSocket ->
            socketRoutes.remove(webSocket)
            webSocket.close(1000, "Manual disconnect")
        }
        publishConfirmations.failAll()
        pacer.onAllDisconnected()
        unansweredEvents.clear()

        // Preserve logical subscriptions for controlled resets, but forget per-socket state.
        subscriptions.clear()
        synchronized(relaysList) {
            relaysList.forEach {
                it.isConnected = false
                it.nextReconnectTime = null
            }
        }
        updateRelaysList()
        updateConnectionStatus()
    }
    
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
        ttlMs: Long? = null,
        priority: RelayPriority = RelayPriority.MESSAGE
    ): Boolean {
        val targetRelays = (relayUrls ?: synchronized(relaysList) { relaysList.map { it.url } })
            .filter { it.isNotBlank() }
            .distinct()
        if (targetRelays.isEmpty()) return false
        if (deliveryGuard?.invoke() == false) return false

        val expiresAtMonoMs = ttlMs?.let { monotonicClockMs() + it }
        if (!queueWhenOffline) {
            val targetSet = targetRelays.toSet()
            var dispatched = false
            val allowed = runNetworkAction(liveLocationToken) {
                if (deliveryGuard?.invoke() == false) return@runNetworkAction
                val connectedTargets = relays.value
                    .filter { it.isConnected && it.url in targetSet }
                    .mapNotNull { relay -> openSocket(relay.url)?.let { relay.url to it } }
                if (connectedTargets.isEmpty()) return@runNetworkAction
                dispatched = true
                scope.launch {
                    if (!isNetworkActionAllowed(liveLocationToken) || deliveryGuard?.invoke() == false) {
                        return@launch
                    }
                    connectedTargets.forEach { (relayUrl, webSocket) ->
                        launch {
                            if (sendInTurn(
                                    event, webSocket, relayUrl, priority, liveLocationToken, deliveryGuard,
                                    maxWaitMs = MAX_EPHEMERAL_WAIT_MS,
                                    expiresAtMonoMs = expiresAtMonoMs
                                )
                            ) {
                                onEphemeralRelayDelivered(relayUrl)
                            }
                        }
                    }
                }
            }
            return allowed && dispatched
        }

        var enqueued = false
        val allowed = runNetworkAction(liveLocationToken) {
            if (deliveryGuard?.invoke() == false) return@runNetworkAction
            val queueId = messageQueue.enqueue(
                event = event,
                relayUrls = targetRelays,
                liveLocationToken = liveLocationToken,
                owner = owner,
                deliveryGuard = deliveryGuard,
                expiresAtMonoMs = expiresAtMonoMs,
                priority = priority
            ) ?: return@runNetworkAction
            enqueued = true
            scope.launch {
                if (!isNetworkActionAllowed(liveLocationToken) || deliveryGuard?.invoke() == false) {
                    messageQueue.remove(queueId)
                    return@launch
                }
                val delivery = NostrPendingEventQueue.Delivery(
                    queueId, event, liveLocationToken, owner, deliveryGuard, priority, expiresAtMonoMs
                )
                targetRelays.forEach { relayUrl ->
                    val webSocket = openSocket(relayUrl) ?: return@forEach
                    // Each on its own, so that a slow relay does not hold up the others.
                    launch { deliverQueued(delivery, webSocket, relayUrl) }
                }
            }
        }
        return allowed && enqueued
    }

    /** Cancels all queued unsent relay publications associated with [owner]. */
    fun cancelPendingEvents(owner: String) {
        messageQueue.removeByOwner(owner)
        unansweredEvents.removeByOwner(owner)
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
        if (evicted.isNotEmpty()) releaseRelays(evicted)

        if (eligibleExtras.isNotEmpty()) {
            val connectable = eligibleExtras.filterTo(mutableSetOf()) {
                !liveLocationRelayTokens.containsKey(it) || it in nonLiveRelayUrls
            }
            if (connectable.isNotEmpty()) {
                nonLiveRelayUrls.addAll(connectable)
                ensureConnectionsFor(connectable)
            }
        }

        return validated.filter { it in DEFAULT_RELAYS || it in eligibleExtras }
    }

    /**
     * Sends a direct-message event to [DEFAULT_RELAYS] plus any validated recipient kind-10050
     * relay hints. Connections always traverse the existing Tor-aware WebSocket client.
     */
    fun sendEventToDirectMessageRelays(
        event: NostrEvent,
        extraRelayUrls: List<String> = emptyList(),
        queueWhenOffline: Boolean = true,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        ttlMs: Long? = null,
        priority: RelayPriority = RelayPriority.MESSAGE
    ) {
        val validatedExtra = if (extraRelayUrls.isNotEmpty()) {
            ensureDirectMessageRelays(extraRelayUrls)
        } else {
            emptyList()
        }
        val targets = (DEFAULT_RELAYS + validatedExtra).distinct()
        sendEvent(
            event = event,
            relayUrls = targets,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs,
            priority = priority
        )
    }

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
        ttlMs: Long? = null,
        priority: RelayPriority = RelayPriority.MESSAGE
    ) {
        val targets = ensureDirectMessageRelays(inboxRelayUrls)
        if (targets.isEmpty()) return
        sendEvent(
            event = event,
            relayUrls = targets,
            owner = owner,
            deliveryGuard = deliveryGuard,
            queueWhenOffline = queueWhenOffline,
            ttlMs = ttlMs,
            priority = priority
        )
    }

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
     * so stale coordinates are never held in [messageQueue].
     */
    fun sendEventConfirmed(
        event: NostrEvent,
        extraRelayUrls: List<String> = emptyList(),
        queueConnectingInboxes: Boolean = true,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        ttlMs: Long? = null,
        priority: RelayPriority = RelayPriority.MESSAGE,
        onResult: (Boolean) -> Unit
    ) {
        if (deliveryGuard?.invoke() == false) {
            consumePendingGiftWrap(event.id)
            return onResult(false)
        }
        val validatedExtra = if (extraRelayUrls.isNotEmpty()) {
            ensureDirectMessageRelays(extraRelayUrls)
        } else {
            emptyList()
        }
        val targetSet = (DEFAULT_RELAYS + validatedExtra).toSet()
        val sockets = relays.value
            .filter { it.isConnected && it.url in targetSet }
            .mapNotNull { relay -> openSocket(relay.url)?.let { relay.url to it } }
        if (sockets.isEmpty()) {
            consumePendingGiftWrap(event.id)
            return onResult(false)
        }
        val connectedUrls = sockets.mapTo(HashSet()) { it.first }
        // An inbox relay requested just now is still connecting, and a default relay's OK ends the
        // caller's retries, so non-ephemeral events wait in the queue for that inbox to connect.
        if (queueConnectingInboxes) {
            val connectingInboxes = validatedExtra.filter { it !in connectedUrls && it !in DEFAULT_RELAYS }
            if (connectingInboxes.isNotEmpty()) {
                sendEvent(
                    event = event,
                    relayUrls = connectingInboxes,
                    owner = owner,
                    deliveryGuard = deliveryGuard,
                    ttlMs = ttlMs,
                    priority = priority
                )
            }
        }
        val attempt = publishConfirmations.expect(event.id, connectedUrls) { isAccepted ->
            if (!isAccepted) unansweredEvents.removeEvent(event.id)
            onResult(isAccepted)
        }
        val expiresAtMonoMs = ttlMs?.let { monotonicClockMs() + it }
        scope.launch {
            sockets.map { (relayUrl, webSocket) ->
                launch {
                    val isSent = sendInTurn(
                        event, webSocket, relayUrl, priority,
                        deliveryGuard = deliveryGuard,
                        owner = owner,
                        maxWaitMs = if (queueConnectingInboxes) MAX_CONFIRMED_WAIT_MS else MAX_EPHEMERAL_WAIT_MS,
                        isWorthRepeating = queueConnectingInboxes,
                        expiresAtMonoMs = expiresAtMonoMs
                    )
                    if (!isSent) publishConfirmations.onAnswer(event.id, relayUrl, accepted = false)
                }
            }.joinAll()
            delay(PUBLISH_CONFIRMATION_TIMEOUT_MS)
            consumePendingGiftWrap(event.id)
            publishConfirmations.onTimeout(event.id, attempt)
        }
    }

    /**
     * How long until a relay that carries direct messages takes [count] more events like this, 0 if
     * one does now, or null while none is connected.
     */
    fun directMessageWaitMs(priority: RelayPriority, count: Int): Long? = relays.value
        .filter { it.isConnected && it.url in DEFAULT_RELAYS }
        .minOfOrNull { pacer.waitMs(it.url, priority, count) }

    /** Whether any of the target relay URLs currently has an active connection. */
    fun isAnyRelayConnected(relayUrls: Collection<String>): Boolean {
        if (relayUrls.isEmpty()) return false
        val targetSet = relayUrls.toSet()
        return synchronized(relaysList) {
            relaysList.any { it.isConnected && it.url in targetSet }
        }
    }

    /** Publish an event to the built-in default relay set (e.g., for opt-in public identity posts). */
    fun sendEventToDefaultRelays(event: NostrEvent, liveLocationToken: Long? = null) {
        sendEvent(event, Companion.defaultRelays(), liveLocationToken)
    }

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
        val subscriptionInfo = SubscriptionInfo(
            id = id,
            filter = filter,
            handler = handler,
            targetRelayUrls = targetRelayUrls?.toSet(),
            owner = owner,
            liveLocationToken = liveLocationToken,
            observeOnly = observeOnly,
            onEose = onEose
        )
        
        runNetworkAction(liveLocationToken) {
            activeSubscriptions[id] = subscriptionInfo
            messageHandlers[id] = handler
            wakeDegradedBackgroundRelays()
            sendSubscriptionToRelays(subscriptionInfo)
        }
        
        return id
    }
    
    /**
     * Send a subscription to the appropriate relays
     */
    private fun sendSubscriptionToRelays(subscriptionInfo: SubscriptionInfo) {
        if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return
        if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return
        val request = NostrRequest.Subscribe(subscriptionInfo.id, listOf(subscriptionInfo.filter))
        val message = gson.toJson(request, NostrRequest::class.java)

        scope.launch {
            if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return@launch
            if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@launch
            // A concurrent view can shrink between Collection.size and iterator.next.
            // Build by iteration instead of Kotlin's size-based toList fast paths.
            val targetRelays = subscriptionInfo.targetRelayUrls?.toList()
                ?: buildList { connections.keys.forEach { add(it) } }
            
            targetRelays.forEach { relayUrl ->
                if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@launch
                val webSocket = connections[relayUrl]
                if (webSocket != null) {
                    try {
                        var success = false
                        var unsubscribedConcurrently = false
                        runNetworkAction(subscriptionInfo.liveLocationToken) {
                            if (connections[relayUrl] !== webSocket ||
                                !activeSubscriptions.containsKey(subscriptionInfo.id)
                            ) {
                                unsubscribedConcurrently = !activeSubscriptions.containsKey(subscriptionInfo.id)
                                return@runNetworkAction
                            }
                            success = sendOnCurrentRoute(relayUrl, webSocket, message)
                            if (success) {
                                subscriptions.compute(relayUrl) { _, current ->
                                    (current ?: emptySet()) + subscriptionInfo.id
                                }
                                if (!activeSubscriptions.containsKey(subscriptionInfo.id)) {
                                    unsubscribedConcurrently = true
                                    var removed = false
                                    subscriptions.computeIfPresent(relayUrl) { _, current ->
                                        if (subscriptionInfo.id in current) {
                                            removed = true
                                            current - subscriptionInfo.id
                                        } else {
                                            current
                                        }
                                    }
                                    if (removed) {
                                        runCatching {
                                            val closeMessage = gson.toJson(
                                                NostrRequest.Close(subscriptionInfo.id),
                                                NostrRequest::class.java
                                            )
                                            webSocket.send(closeMessage)
                                        }
                                    }
                                }
                            }
                        }
                        if (unsubscribedConcurrently) return@launch
                        if (!success && connections[relayUrl] === webSocket) {
                            Log.w(TAG, "Failed to send subscription: WebSocket send failed")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to send subscription")
                    }
                }
            }

            if (connections.isEmpty()) {
                Log.w(TAG, "⚠️ No relay connections available for subscription, will retry on reconnection")
            }
        }
    }
    
    /**
     * Unsubscribe from a subscription
     */
    fun unsubscribe(id: String) {
        // Remove from persistent tracking
        val subscriptionInfo = activeSubscriptions.remove(id)
        messageHandlers.remove(id)
        
        if (subscriptionInfo == null) {
            return
        }

        if (subscriptionInfo.liveLocationToken != null &&
            !isNetworkActionAllowed(subscriptionInfo.liveLocationToken)
        ) {
            closeSubscriptionsOnConnectedRelays(setOf(id))
            subscriptions.replaceAll { _, ids -> ids - id }
            return
        }

        val request = NostrRequest.Close(id)
        val message = gson.toJson(request, NostrRequest::class.java)
        
        scope.launch {
            if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                closeSubscriptionsOnConnectedRelays(setOf(id))
                subscriptions.replaceAll { _, ids -> ids - id }
                return@launch
            }
            connections.forEach { (relayUrl, webSocket) ->
                var removed = false
                subscriptions.computeIfPresent(relayUrl) { _, current ->
                    if (id in current) {
                        removed = true
                        current - id
                    } else {
                        current
                    }
                }
                if (removed) {
                    try {
                        val sentViaLiveGuard = runNetworkAction(subscriptionInfo.liveLocationToken) {
                            sendOnCurrentRoute(relayUrl, webSocket, message)
                        }
                        if (!sentViaLiveGuard) {
                            // Live location was revoked concurrently after activeSubscriptions.remove(id);
                            // send opaque CLOSE directly so the relay stops streaming.
                            val closeQueued = runCatching { webSocket.send(message) }.getOrDefault(false)
                            if (!closeQueued) {
                                dropSocket(relayUrl, webSocket)
                                subscriptions.remove(relayUrl)
                                webSocket.cancel()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to unsubscribe from relay")
                    }
                }
            }
        }
    }

    fun unsubscribeOwner(owner: String) {
        activeSubscriptions.values
            .filter { it.owner == owner }
            .map { it.id }
            .forEach(::unsubscribe)
    }
    
    /**
     * Manually retry connection to a specific relay
     */
    fun retryConnection(relayUrl: String) {
        val relay = synchronized(relaysList) { relaysList.find { it.url == relayUrl } } ?: return
        desiredConnected.set(true)
        val (allowed, liveToken) = authorizeRelayConnection(relayUrl)
        if (!allowed) return

        // Reset reconnection attempts
        synchronized(relaysList) {
            relay.reconnectAttempts = 0
            relay.nextReconnectTime = null
        }

        // Disconnect if connected
        backgroundThrottledRelays.remove(relayUrl)
        reconnectJobs.remove(relayUrl)?.cancel()
        dropSocket(relayUrl)?.close(1000, "Manual retry")

        // Attempt immediate reconnection
        val job = scope.launch {
            connectToRelay(relayUrl, liveToken)
        }
        if (liveToken != null) {
            liveLocationConnectionJobs.add(job)
            job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
        }
    }
    
    /**
     * Takes the socket of [relayUrl] out of use, or only [webSocket] if given, and ends what waits
     * for it. Returns the socket, which the caller closes, or null if it was not in use.
     */
    private fun dropSocket(relayUrl: String, webSocket: WebSocket? = null): WebSocket? {
        val dropped = if (webSocket == null) connections.remove(relayUrl)
        else webSocket.takeIf { connections.remove(relayUrl, it) }
        if (dropped == null) return null
        openSockets.remove(relayUrl, dropped)
        pacer.onDisconnected(relayUrl)
        unansweredEvents.removeRelay(relayUrl)
        publishConfirmations.onRelayGone(relayUrl)
        return dropped
    }

    /**
     * The socket of [relayUrl] once it is open. Before that it would take events too, and lose them
     * if it never opens. They wait in [messageQueue] instead, which is sent when it does.
     */
    private fun openSocket(relayUrl: String): WebSocket? =
        connections[relayUrl]?.takeIf { openSockets[relayUrl] === it }

    private fun isOnCurrentRoute(webSocket: WebSocket): Boolean =
        socketRoutes[webSocket] == ArtiTorManager.getInstance().routeGeneration()

    private fun sendOnCurrentRoute(relayUrl: String, webSocket: WebSocket, message: String): Boolean {
        if (!isOnCurrentRoute(webSocket)) {
            Log.w(TAG, "Refused send on relay socket from earlier network route")
            dropSocket(relayUrl, webSocket)
            socketRoutes.remove(webSocket)
            subscriptions.remove(relayUrl)
            webSocket.cancel()
            return false
        }
        return webSocket.send(message)
    }

    private fun retireIfRouteChanged(
        relayUrl: String,
        webSocket: WebSocket,
        liveLocationToken: Long?
    ): Boolean {
        if (isOnCurrentRoute(webSocket)) return false
        Log.w(TAG, "Dropped a relay socket of an earlier network route")
        socketRoutes.remove(webSocket)
        webSocket.cancel()
        if (dropSocket(relayUrl, webSocket) != null) {
            subscriptions.remove(relayUrl)
            updateRelayStatus(relayUrl, false)
            if (desiredConnected.get()) {
                val job = scope.launch { connectToRelay(relayUrl, liveLocationToken) }
                if (liveLocationToken != null) {
                    liveLocationConnectionJobs.add(job)
                    job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
                }
            }
        }
        return true
    }

    /**
     * Reset all relay connections
     * This will automatically restore all subscriptions when reconnected
     */
    fun resetAllConnections() {
        synchronized(sessionLock) {
            val shouldReconnect = desiredConnected.get()
            disconnect()

            // Reset all relay states
            synchronized(relaysList) {
                relaysList.forEach { relay ->
                    relay.reconnectAttempts = 0
                    relay.nextReconnectTime = null
                    relay.lastError = null
                }
            }

            // Reconnect only when connectivity was desired before the controlled reset.
            if (shouldReconnect) connect()
        }
    }
    
    /**
     * Force re-establishment of all subscriptions on currently connected relays
     * Useful for ensuring subscription consistency after network issues
     */
    fun reestablishAllSubscriptions() {
        scope.launch {
            connections.forEach { (relayUrl, webSocket) ->
                restoreSubscriptionsForRelay(relayUrl, webSocket)
            }
        }
    }
    
    /**
     * Clear all subscription tracking, message handlers, routing caches, and queued messages.
     * Intended for panic/reset flows prior to reconnecting and re-subscribing from scratch.
     */
    fun clearAllSubscriptions() {
        try {
            // Clear persistent subscription tracking
            activeSubscriptions.clear()
            messageHandlers.clear()
            subscriptions.clear()

            // Clear routing caches (per-geohash relay selections)
            geohashToRelays.clear()

            // Clear any queued messages waiting to be sent
            messageQueue.clear()

            Log.i(TAG, "Cleared all Nostr subscriptions and routing caches")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear subscriptions: ${e.message}")
        }
    }

    /**
     * Clear all subscription tracking, deduplication cache, message queue, and connections for panic mode.
     *
     * When [reconnect] is true and connectivity was desired, comes back online from scratch on the
     * default relays. Pass false to stay offline when the wipe could not be confirmed.
     */
    fun clearAllOnPanic(reconnect: Boolean) {
        synchronized(sessionLock) {
            try {
                val wantedConnected = desiredConnected.get() || panicReconnectWithheld.get()
                clearAllSubscriptions()
                clearDeduplicationCache()
                clearPendingGiftWraps()
                disconnect()
                forgetSessionRelays()
                // Remembered so a retried wipe that is confirmed can still come back online.
                panicReconnectWithheld.set(wantedConnected && !reconnect)
                if (wantedConnected && reconnect) {
                    connect()
                }
                Log.w(TAG, "🚨 Cleared NostrRelayManager subscriptions, cache, and connections for panic mode")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear NostrRelayManager on panic: ${e.message}")
            }
        }
    }

    /**
     * Drop every relay the wiped session added. Geohash-selected relays are chosen by proximity,
     * so reconnecting to them would tie the fresh identity to the previous session's locations.
     */
    private fun forgetSessionRelays() {
        liveGeohashTokens.clear()
        liveLocationRelayTokens.clear()
        ownerRelayLeases.clear()
        synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays.values.forEach { it.idleReleaseJob?.cancel() }
            ephemeralUplinkRelays.clear()
        }
        synchronized(directMessageExtraRelayUrls) { directMessageExtraRelayUrls.clear() }
        nonLiveRelayUrls.retainAll(DEFAULT_RELAYS.toSet())
        pacer.forgetAllBut(DEFAULT_RELAYS)
        releasedLiveRelayUrls.clear()
        synchronized(relaysList) {
            relaysList.clear()
            relaysList.addAll(DEFAULT_RELAYS.map { Relay(it) })
        }
        updateRelaysList()
        updateConnectionStatus()
    }

    /**
     * Get detailed status for all relays (immutable snapshots with live message counters).
     */
    fun getRelayStatuses(): List<Relay> {
        return synchronized(relaysList) { relaysList.map { it.copy() } }
    }
    
    /**
     * Get event deduplication statistics
     */
    fun getDeduplicationStats(): DeduplicationStats {
        return eventDeduplicator.getStats()
    }
    
    /**
     * Clear the event deduplication cache (useful for testing or debugging)
     */
    fun clearDeduplicationCache() {
        eventDeduplicator.clear()
    }
    
    /**
     * Get the count of active subscriptions
     */
    fun getActiveSubscriptionCount(): Int {
        return activeSubscriptions.size
    }
    
    /**
     * Get information about all active subscriptions (for debugging)
     */
    fun getActiveSubscriptions(): Map<String, SubscriptionInfo> {
        return activeSubscriptions.toMap()
    }
    
    /**
     * Validate subscription consistency across all relays
     * Returns a report of any inconsistencies found
     */
    fun validateSubscriptionConsistency(): SubscriptionConsistencyReport {
        val expectedSubs = activeSubscriptions.keys
        val actualSubsByRelay = subscriptions.toMap()
        val inconsistencies = mutableListOf<String>()
        
        connections.keys.forEach { relayUrl ->
            val actualSubs = actualSubsByRelay[relayUrl] ?: emptySet()
            val expectedForRelay = expectedSubs.filter { subId ->
                val subInfo = activeSubscriptions[subId]
                subInfo?.targetRelayUrls == null || subInfo.targetRelayUrls.contains(relayUrl)
            }.toSet()
            
            val missing = expectedForRelay - actualSubs
            val extra = actualSubs - expectedForRelay
            
            if (missing.isNotEmpty()) {
                inconsistencies.add("Relay $relayUrl missing subscriptions: $missing")
            }
            if (extra.isNotEmpty()) {
                inconsistencies.add("Relay $relayUrl has extra subscriptions: $extra")
            }
        }
        
        return SubscriptionConsistencyReport(
            isConsistent = inconsistencies.isEmpty(),
            inconsistencies = inconsistencies,
            totalActiveSubscriptions = activeSubscriptions.size,
            connectedRelayCount = connections.size
        )
    }
    
    data class SubscriptionConsistencyReport(
        val isConsistent: Boolean,
        val inconsistencies: List<String>,
        val totalActiveSubscriptions: Int,
        val connectedRelayCount: Int
    )
    
    /**
     * Start periodic subscription validation to ensure robustness
     */
    private fun startSubscriptionValidation() {
        stopSubscriptionValidation() // Stop any existing validation
        
        subscriptionValidationJob = scope.launch {
            val manager = powerManager
            if (manager == null) {
                runSubscriptionValidationLoop(
                    com.bitchat.android.util.AppConstants.Nostr
                        .SUBSCRIPTION_VALIDATION_INTERVAL_MS
                )
                return@launch
            }

            manager.profile
                .map { it.nostr.subscriptionValidationMs }
                .distinctUntilChanged()
                .collectLatest(::runSubscriptionValidationLoop)
        }
    }

    private suspend fun runSubscriptionValidationLoop(intervalMs: Long) {
        while (currentCoroutineContext().isActive && desiredConnected.get()) {
            delay(intervalMs)
            if (!desiredConnected.get()) break
            validateAndRepairSubscriptions()
        }
    }

    private fun validateAndRepairSubscriptions() {
        try {
            if (activeSubscriptions.isEmpty() || connections.isEmpty()) return
            val report = validateSubscriptionConsistency()
            if (report.isConsistent || report.connectedRelayCount == 0) return

            Log.w(TAG, "Nostr subscription inconsistencies detected")
            connections.forEach { (relayUrl, webSocket) ->
                val currentSubs = subscriptions[relayUrl] ?: emptySet()
                val expectedSubs = activeSubscriptions.keys.filter { subId ->
                    val subInfo = activeSubscriptions[subId]
                    subInfo?.targetRelayUrls == null ||
                        subInfo.targetRelayUrls.contains(relayUrl)
                }.toSet()

                if ((expectedSubs - currentSubs).isNotEmpty()) {
                    Log.i(TAG, "Auto-repairing missing subscriptions")
                    restoreSubscriptionsForRelay(relayUrl, webSocket)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during subscription validation: ${e.message}")
        }
    }
    
    /**
     * Stop periodic subscription validation
     */
    private fun stopSubscriptionValidation() {
        subscriptionValidationJob?.cancel()
        subscriptionValidationJob = null
    }
    
    // MARK: - Private Methods
    
    private suspend fun connectToRelay(
        urlString: String,
        liveLocationToken: Long? = null
    ) {
        if (!desiredConnected.get()) return
        if (!networkAvailable.get()) return
        val (allowed, connectionToken) = authorizeRelayConnection(urlString, liveLocationToken)
        if (!allowed) return
        // Skip if we already have a connection
        if (connections.containsKey(urlString)) {
            return
        }

        // When Tor mode is enabled but Arti is still bootstrapping, wait for the SOCKS route
        // instead of hammering an unbound localhost port and triggering failing reconnect storms.
        val ready = awaitTorRoute(30_000L)
        if (!desiredConnected.get() || !networkAvailable.get() || connections.containsKey(urlString)) {
            return
        }
        val (stillAllowed, currentToken) = authorizeRelayConnection(urlString, connectionToken)
        if (!stillAllowed) return
        if (!ready) {
            // Schedule normal backoff retry so slow Tor recovery never leaves relays permanently offline.
            handleConnectionCreationFailure(
                urlString,
                IllegalStateException("Tor SOCKS route not ready within 30s"),
                currentToken
            )
            return
        }

        try {
            val request = Request.Builder()
                .url(urlString)
                .build()

            val started = runNetworkAction(currentToken) {
                if (!authorizeRelayConnection(urlString, currentToken).first) return@runNetworkAction
                val route = ArtiTorManager.getInstance().routeGeneration()
                val client = httpClient
                if (ArtiTorManager.getInstance().routeGeneration() != route) return@runNetworkAction
                val webSocket = client.newWebSocket(
                    request,
                    RelayWebSocketListener(urlString, currentToken)
                )
                socketRoutes[webSocket] = route
                val existing = connections.putIfAbsent(urlString, webSocket)
                when {
                    existing != null -> {
                        socketRoutes.remove(webSocket)
                        webSocket.close(1000, "Duplicate connection")
                    }
                    !desiredConnected.get() || !authorizeRelayConnection(urlString, currentToken).first -> {
                        dropSocket(urlString, webSocket)
                        socketRoutes.remove(webSocket)
                        webSocket.cancel()
                    }
                    else -> retireIfRouteChanged(urlString, webSocket, currentToken)
                }
            }
            if (!started) return

        } catch (e: Exception) {
            Log.e(TAG, "Failed to create WebSocket connection")
            handleConnectionCreationFailure(urlString, e, currentToken)
        }
    }
    
    /** Waits for our turn at this relay and sends [event] there, unless that has become pointless. */
    private suspend fun sendInTurn(
        event: NostrEvent,
        webSocket: WebSocket,
        relayUrl: String,
        priority: RelayPriority,
        liveLocationToken: Long? = null,
        deliveryGuard: (() -> Boolean)? = null,
        owner: String? = null,
        maxWaitMs: Long? = null,
        /** Whether to send it again if the relay refuses it for being too fast. */
        isWorthRepeating: Boolean = false,
        expiresAtMonoMs: Long? = null,
        attempt: Int = 1,
        isStillWanted: () -> Boolean = { true }
    ): Boolean {
        fun isPointless() = connections[relayUrl] !== webSocket ||
            !isNetworkActionAllowed(liveLocationToken) ||
            deliveryGuard?.invoke() == false ||
            expiresAtMonoMs != null && monotonicClockMs() >= expiresAtMonoMs ||
            !isStillWanted()
        if (isPointless() || !pacer.awaitTurn(relayUrl, priority, maxWaitMs)) return false
        if (isPointless()) {
            pacer.giveBack(relayUrl, priority)
            return false
        }
        if (isWorthRepeating) {
            // Before it is sent, as the answer can be faster than we are.
            unansweredEvents.add(
                relayUrl,
                NostrUnansweredEvents.Sent(
                    event, priority, liveLocationToken, owner, deliveryGuard, expiresAtMonoMs, attempt
                )
            )
        }
        if (sendToRelay(event, webSocket, relayUrl, liveLocationToken, deliveryGuard)) return true
        if (isWorthRepeating) unansweredEvents.take(relayUrl, event.id)
        return false
    }

    /** Sends what waits in [messageQueue]. It stays there if the relay goes away first. */
    private suspend fun deliverQueued(
        delivery: NostrPendingEventQueue.Delivery,
        webSocket: WebSocket,
        relayUrl: String
    ) {
        val active = QueuedDelivery(delivery.queueId, relayUrl, webSocket)
        if (!activeDeliveries.add(active)) return
        try {
            deliverOnce(delivery, webSocket, relayUrl)
        } finally {
            activeDeliveries.remove(active)
        }
    }

    private suspend fun deliverOnce(
        delivery: NostrPendingEventQueue.Delivery,
        webSocket: WebSocket,
        relayUrl: String
    ) {
        val isSent = sendInTurn(
            delivery.event, webSocket, relayUrl, delivery.priority, delivery.liveLocationToken,
            delivery.deliveryGuard, delivery.owner,
            isWorthRepeating = true,
            expiresAtMonoMs = delivery.expiresAtMonoMs,
            attempt = delivery.attempt,
            // It may have expired, been cancelled or gone out another way in the meantime.
            isStillWanted = { messageQueue.isPending(delivery.queueId, relayUrl) }
        )
        if (isSent) {
            messageQueue.markDelivered(delivery.queueId, relayUrl)
            onEphemeralRelayDelivered(relayUrl)
        } else if (!isNetworkActionAllowed(delivery.liveLocationToken) || delivery.deliveryGuard?.invoke() == false) {
            messageQueue.remove(delivery.queueId)
        }
    }

    /**
     * Slows down for this relay, and queues the event it refused again, unless its caller does
     * that. In the queue it can still expire, be cancelled or wait for the next connection.
     */
    private fun onRateLimited(relayUrl: String, eventID: String) {
        pacer.onRateLimited(relayUrl)
        val sent = unansweredEvents.take(relayUrl, eventID)
        publishConfirmations.onRefusedForNow(eventID, relayUrl) {
            if (sent != null && sent.attempt < MAX_RATE_LIMITED_ATTEMPTS) sendAgain(relayUrl, sent)
        }
    }

    private fun sendAgain(relayUrl: String, sent: NostrUnansweredEvents.Sent) {
        if (sent.deliveryGuard?.invoke() == false) return
        // Released in the meantime, so nothing would ever take it from the queue.
        if (synchronized(relaysList) { relaysList.none { it.url == relayUrl } }) return
        runNetworkAction(sent.liveLocationToken) {
            val attempt = sent.attempt + 1
            val queueId = messageQueue.enqueue(
                event = sent.event,
                relayUrls = listOf(relayUrl),
                liveLocationToken = sent.liveLocationToken,
                owner = sent.owner,
                deliveryGuard = sent.deliveryGuard,
                expiresAtMonoMs = sent.expiresAtMonoMs,
                priority = sent.priority,
                attempt = attempt
            ) ?: return@runNetworkAction
            val webSocket = openSocket(relayUrl) ?: return@runNetworkAction
            val delivery = NostrPendingEventQueue.Delivery(
                queueId, sent.event, sent.liveLocationToken, sent.owner, sent.deliveryGuard, sent.priority,
                sent.expiresAtMonoMs, attempt
            )
            scope.launch { deliverQueued(delivery, webSocket, relayUrl) }
        }
    }

    private fun sendToRelay(
        event: NostrEvent,
        webSocket: WebSocket,
        relayUrl: String,
        liveLocationToken: Long? = null,
        deliveryGuard: (() -> Boolean)? = null
    ): Boolean {
        if (!isNetworkActionAllowed(liveLocationToken)) return false
        if (deliveryGuard?.invoke() == false) return false
        return try {
            val request = NostrRequest.Event(event)
            val message = gson.toJson(request, NostrRequest::class.java)

            var success = false
            runNetworkAction(liveLocationToken) {
                if (deliveryGuard?.invoke() == false) return@runNetworkAction
                success = sendOnCurrentRoute(relayUrl, webSocket, message)
            }
            if (success) {
                // Update relay stats without copying and re-emitting _relays on every event
                synchronized(relaysList) {
                    relaysList.find { it.url == relayUrl }?.let { relay ->
                        relay.messagesSent += 1
                    }
                }
                true
            } else {
                if (deliveryGuard?.invoke() != false) {
                    Log.e(TAG, "Failed to send event: WebSocket send failed")
                }
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send event")
            false
        }
    }

    private fun handleMessage(message: String, relayUrl: String) {
        try {
            val jsonElement = JsonParser.parseString(message)
            if (!jsonElement.isJsonArray) {
                Log.w(TAG, "Received non-array message from relay")
                return
            }
            
            val response = NostrResponse.fromJsonArray(jsonElement.asJsonArray)
            
            when (response) {
                is NostrResponse.Event -> {
                    // Update relay stats without copying and re-emitting _relays on every event
                    synchronized(relaysList) {
                        relaysList.find { it.url == relayUrl }?.let { relay ->
                            relay.messagesReceived += 1
                        }
                    }
                    
                    // CLIENT-SIDE FILTER ENFORCEMENT: Ensure this event matches the subscription's filter
                    val subscriptionInfo = activeSubscriptions[response.subscriptionId]
                        ?: return
                    if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return
                    subscriptionInfo.let { subInfo ->
                        val matches = try { subInfo.filter.matches(response.event) } catch (e: Exception) { true }
                        if (!matches) {
                            // Do NOT call deduplicator here to allow the correct subscription to process it later
                            return
                        }
                    }

                    if (subscriptionInfo.observeOnly) {
                        messageHandlers[response.subscriptionId]?.invoke(response.event)
                        return
                    }

                    // DEDUPLICATION: Check if we've already processed this event
                    eventDeduplicator.processEvent(response.event) { event ->
                        // Call handler for new events only
                        val handler = messageHandlers[response.subscriptionId]
                        if (handler != null) {
                            scope.launch(Dispatchers.Main) {
                                if (isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                                    handler(event)
                                }
                            }
                        } else {
                            Log.w(TAG, "⚠️ No handler for Nostr subscription")
                        }
                    }

                }

                is NostrResponse.EndOfStoredEvents -> {
                    val subscriptionInfo = activeSubscriptions[response.subscriptionId]
                    val eoseCallback = subscriptionInfo?.onEose
                    if (eoseCallback != null) {
                        scope.launch(Dispatchers.Main) {
                            if (isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                                eoseCallback()
                            }
                        }
                    }
                }

                is NostrResponse.Ok -> {
                    if (!response.accepted && RelaySendPacer.isRateLimit(response.message)) {
                        onRateLimited(relayUrl, response.eventId)
                    } else {
                        unansweredEvents.take(relayUrl, response.eventId)
                        publishConfirmations.onAnswer(response.eventId, relayUrl, response.accepted)
                    }
                    val wasGiftWrap = consumePendingGiftWrap(response.eventId)
                    if (!response.accepted) {
                        val level = if (wasGiftWrap) Log.WARN else Log.ERROR
                        Log.println(level, TAG, "Event rejected by relay: ${response.message ?: "no reason"}")
                    }
                }

                is NostrResponse.Notice -> {
                    if (RelaySendPacer.isRateLimit(response.message)) pacer.onRateLimited(relayUrl)
                }

                is NostrResponse.Closed -> {
                    val isTerminalRejection =
                        response.message.startsWith("auth-required:", ignoreCase = true) ||
                            response.message.startsWith("restricted:", ignoreCase = true)
                    if (!isTerminalRejection) {
                        subscriptions.computeIfPresent(relayUrl) { _, set -> set - response.subscriptionId }
                    }
                    Log.w(TAG, "Relay closed subscription: ${response.message.ifBlank { "no reason" }}")
                }

                is NostrResponse.Auth -> {
                    Log.w(TAG, "Relay requested NIP-42 AUTH (unsupported)")
                }

                is NostrResponse.Unknown -> {
                    // No action needed
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse relay message")
        }
    }
    
    private fun handleDisconnection(
        relayUrl: String,
        webSocket: WebSocket,
        error: Throwable,
        liveLocationToken: Long? = null
    ) {
        // Ignore callbacks from intentionally closed or replaced sockets. They must not remove a
        // newer socket or schedule a reconnect after a controlled disconnect/privacy revocation.
        if (dropSocket(relayUrl, webSocket) == null) return
        subscriptions.remove(relayUrl)
        handleCurrentDisconnection(relayUrl, error, liveLocationToken)
    }

    private fun handleConnectionCreationFailure(
        relayUrl: String,
        error: Throwable,
        liveLocationToken: Long?
    ) {
        if (!desiredConnected.get()) return
        handleCurrentDisconnection(relayUrl, error, liveLocationToken)
    }

    private fun handleCurrentDisconnection(
        relayUrl: String,
        error: Throwable,
        liveLocationToken: Long?
    ) {
        val nowWall = System.currentTimeMillis()
        val nowMono = monotonicClockMs()
        // Only treat a connection as stable if it was ACTUALLY open right before this disconnect
        // AND stayed open for at least STABLE_CONNECTION_RESET_MS on a monotonic clock. A relay
        // that never opened (or closed quickly) must continue backing off instead of resetting.
        val wasStable = synchronized(relaysList) {
            val relay = relaysList.find { it.url == relayUrl }
            relay != null &&
                relay.isConnected &&
                relay.lastConnectedMonoMs != null &&
                (nowMono - relay.lastConnectedMonoMs!!) >= STABLE_CONNECTION_RESET_MS
        }

        updateRelayStatus(relayUrl, false, error)
        // If this disconnect removed the last healthy alternative for a background-throttled relay,
        // wake that relay immediately instead of leaving it sitting on a 15-minute backoff timer.
        wakeDegradedBackgroundRelays()

        val (allowed, connectionToken) = authorizeRelayConnection(relayUrl, liveLocationToken)
        if (!desiredConnected.get() ||
            !networkAvailable.get() ||
            !allowed
        ) {
            backgroundThrottledRelays.remove(relayUrl)
            return
        }

        // Every failure backs off and retries, including a name-resolution
        // failure: "unable to resolve host" is what this device reports when it
        // simply has no network, so treating it as permanent turns a walk
        // through a tunnel into a dead relay layer for the rest of the process.
        // Decide backoff AND register both throttle marker and reconnect job atomically under
        // synchronized(relaysList) so a concurrent disconnect/release/revoke cannot interleave
        // and miss waking this relay.
        var backoffInterval = 0L
        synchronized(relaysList) {
            val relay = relaysList.find { it.url == relayUrl } ?: return
            val previousAttempts = if (wasStable) 0 else relay.reconnectAttempts
            relay.reconnectAttempts = RelayReconnectPolicy.nextAttempt(previousAttempts)
            var delayMs = RelayReconnectPolicy.backoffMs(relay.reconnectAttempts)
            val isBackground = isAppBackgrounded()
            var extendedBackgroundThrottle = false
            if (isBackground &&
                relay.reconnectAttempts >= BACKGROUND_DEAD_RELAY_MIN_ATTEMPTS &&
                hasHealthyAlternativeForRelayLocked(relayUrl)
            ) {
                delayMs = maxOf(delayMs, BACKGROUND_DEAD_RELAY_BACKOFF_MS)
                extendedBackgroundThrottle = true
            }
            relay.nextReconnectTime = nowWall + delayMs
            backoffInterval = delayMs

            if (extendedBackgroundThrottle) {
                backgroundThrottledRelays.add(relayUrl)
            } else {
                backgroundThrottledRelays.remove(relayUrl)
            }

            reconnectJobs.remove(relayUrl)?.cancel()
            val reconnectJob = scope.launch {
                delay(delayMs)
                backgroundThrottledRelays.remove(relayUrl)
                val (stillAllowed, currentToken) = authorizeRelayConnection(relayUrl, connectionToken)
                if (desiredConnected.get() &&
                    networkAvailable.get() &&
                    stillAllowed
                ) {
                    connectToRelay(relayUrl, currentToken)
                }
            }
            reconnectJobs[relayUrl] = reconnectJob
            if (connectionToken != null) {
                liveLocationConnectionJobs.add(reconnectJob)
            }
            reconnectJob.invokeOnCompletion {
                reconnectJobs.remove(relayUrl, reconnectJob)
                if (connectionToken != null) {
                    liveLocationConnectionJobs.remove(reconnectJob)
                }
            }
        }

        Log.d(TAG, "Scheduling Nostr relay reconnection in ${backoffInterval}ms")
    }

    /**
     * Cancel extended 15-minute background backoff timers for any throttled relay that no longer
     * has a healthy connected alternative (for example after the healthy relay disconnects,
     * is released/revoked, or a new subscription targets the throttled relay exclusively).
     */
    private fun wakeDegradedBackgroundRelays() {
        if (!desiredConnected.get() || !networkAvailable.get()) return

        val relaysToWake = synchronized(relaysList) {
            if (backgroundThrottledRelays.isEmpty()) return
            val toWake = mutableListOf<String>()
            for (url in backgroundThrottledRelays.toList()) {
                if (!hasHealthyAlternativeForRelayLocked(url)) {
                    toWake.add(url)
                    backgroundThrottledRelays.remove(url)
                    reconnectJobs.remove(url)?.cancel()
                    relaysList.find { it.url == url }?.nextReconnectTime = null
                }
            }
            toWake
        }
        if (relaysToWake.isEmpty()) return

        updateRelaysList()

        scope.launch {
            relaysToWake.forEach { url ->
                if (!desiredConnected.get() || !networkAvailable.get()) return@launch
                if (!connections.containsKey(url)) {
                    val (allowed, liveToken) = authorizeRelayConnection(url)
                    if (allowed) {
                        val job = launch { connectToRelay(url, liveToken) }
                        if (liveToken != null) {
                            liveLocationConnectionJobs.add(job)
                            job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
                        }
                    }
                }
            }
        }
    }

    private fun updateRelayStatus(url: String, isConnected: Boolean, error: Throwable? = null) {
        if (isConnected) {
            backgroundThrottledRelays.remove(url)
        }
        synchronized(relaysList) {
            val relay = relaysList.find { it.url == url } ?: return

            relay.isConnected = isConnected
            relay.lastError = error

            if (isConnected) {
                relay.lastConnectedAt = System.currentTimeMillis()
                relay.lastConnectedMonoMs = monotonicClockMs()
                relay.nextReconnectTime = null
            } else {
                relay.lastDisconnectedAt = System.currentTimeMillis()
            }
        }

        updateRelaysList()
        updateConnectionStatus()
    }
    
    /**
     * Caller holds `synchronized(relaysList)`. Returns true only when another connected relay
     * already serves every active subscription that targets [relayUrl], so background dead-relay
     * throttling never defers a subscription's sole relay for 15 minutes.
     */
    private fun hasHealthyAlternativeForRelayLocked(relayUrl: String): Boolean {
        val connectedUrls = relaysList.filter { it.isConnected && it.url != relayUrl }
            .mapTo(HashSet()) { it.url }
        if (connectedUrls.isEmpty()) return false
        // Default relays back the account DM/group inbox (which targets only them).
        // A connected geohash, Place Feed, Bridge, or peer extra relay is NOT a healthy alternative
        // for the default DM pool.
        if (relayUrl in DEFAULT_RELAYS && connectedUrls.none { it in DEFAULT_RELAYS }) {
            return false
        }
        for (sub in activeSubscriptions.values) {
            val targets = sub.targetRelayUrls
            if (targets != null && relayUrl in targets) {
                if (targets.none { it != relayUrl && it in connectedUrls }) {
                    return false
                }
            }
        }
        return true
    }

    private fun updateRelaysList() {
        _relays.value = synchronized(relaysList) { relaysList.map { it.copy() } }
    }
    
    private fun updateConnectionStatus() {
        val connected = synchronized(relaysList) { relaysList.any { it.isConnected } }
        _isConnected.value = connected
    }
    
    private fun generateSubscriptionId(): String {
        return "sub-${UUID.randomUUID()}"
    }
    
    /**
     * Restore all active subscriptions for a specific relay that just reconnected
     */
    private fun restoreSubscriptionsForRelay(relayUrl: String, webSocket: WebSocket) {
        val subscriptionsToRestore = activeSubscriptions.values.filter { subscriptionInfo ->
            // Include subscription if it targets all relays or specifically targets this relay
            isNetworkActionAllowed(subscriptionInfo.liveLocationToken) &&
                (subscriptionInfo.targetRelayUrls == null ||
                    subscriptionInfo.targetRelayUrls.contains(relayUrl))
        }
        
        if (subscriptionsToRestore.isEmpty()) {
            return
        }

        subscriptionsToRestore.forEach { subscriptionInfo ->
            if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@forEach
            try {
                val request = NostrRequest.Subscribe(subscriptionInfo.id, listOf(subscriptionInfo.filter))
                val message = gson.toJson(request, NostrRequest::class.java)

                var success = false
                runNetworkAction(subscriptionInfo.liveLocationToken) {
                    if (connections[relayUrl] !== webSocket ||
                        !activeSubscriptions.containsKey(subscriptionInfo.id)
                    ) {
                        return@runNetworkAction
                    }
                    success = sendOnCurrentRoute(relayUrl, webSocket, message)
                    if (success) {
                        subscriptions.compute(relayUrl) { _, current ->
                            (current ?: emptySet()) + subscriptionInfo.id
                        }
                        if (!activeSubscriptions.containsKey(subscriptionInfo.id)) {
                            var removed = false
                            subscriptions.computeIfPresent(relayUrl) { _, current ->
                                if (subscriptionInfo.id in current) {
                                    removed = true
                                    current - subscriptionInfo.id
                                } else {
                                    current
                                }
                            }
                            if (removed) {
                                runCatching {
                                    val closeMessage = gson.toJson(
                                        NostrRequest.Close(subscriptionInfo.id),
                                        NostrRequest::class.java
                                    )
                                    webSocket.send(closeMessage)
                                }
                            }
                        }
                    }
                }
                if (!success &&
                    connections[relayUrl] === webSocket &&
                    activeSubscriptions.containsKey(subscriptionInfo.id)
                ) {
                    Log.w(TAG, "Failed to restore subscription: WebSocket send failed")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to restore subscription")
            }
        }
    }
    
    /**
     * WebSocket listener for relay connections
     */
    private inner class RelayWebSocketListener(
        private val relayUrl: String,
        private val liveLocationToken: Long?
    ) : WebSocketListener() {
        
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (retireIfRouteChanged(relayUrl, webSocket, liveLocationToken)) return
            if (!desiredConnected.get() ||
                connections[relayUrl] !== webSocket ||
                !isNetworkActionAllowed(liveLocationToken)
            ) {
                dropSocket(relayUrl, webSocket)
                socketRoutes.remove(webSocket)
                webSocket.close(1000, "Stale connection")
                return
            }
            openSockets[relayUrl] = webSocket
            reconnectJobs.remove(relayUrl)?.cancel()
            updateRelayStatus(relayUrl, true)
            
            // Restore all active subscriptions for this relay
            restoreSubscriptionsForRelay(relayUrl, webSocket)
            
            // Process only events still pending for this relay, outside the queue lock.
            val queuedForRelay = messageQueue.pendingForRelay(relayUrl).sortedBy { it.priority }
            if (queuedForRelay.isEmpty()) return
            scope.launch {
                // All get in line now and in this order, so that nothing newer overtakes them.
                queuedForRelay.forEach { delivery ->
                    launch(start = CoroutineStart.UNDISPATCHED) { deliverQueued(delivery, webSocket, relayUrl) }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (retireIfRouteChanged(relayUrl, webSocket, liveLocationToken)) return
            if (connections[relayUrl] !== webSocket) return
            handleMessage(text, relayUrl)
        }
        
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Server-initiated close; onClosed will follow
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            socketRoutes.remove(webSocket)
            val error = Exception("WebSocket closed: $code $reason")
            handleDisconnection(relayUrl, webSocket, error, liveLocationToken)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            socketRoutes.remove(webSocket)
            Log.e(TAG, "Nostr WebSocket failure")
            handleDisconnection(relayUrl, webSocket, t, liveLocationToken)
        }
    }
}
