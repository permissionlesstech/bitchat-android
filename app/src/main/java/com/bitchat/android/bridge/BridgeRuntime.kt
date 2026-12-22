package com.bitchat.android.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.MeshBridgeTrafficHandler
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrFilter
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.RelayDirectory
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.services.DataManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-owned runtime wiring [GatewayEngine] and [BridgeEngine] to mesh transports, Nostr
 * relays, location channels, and [AppStateStore].
 *
 * A single user switch ("Mesh bridge", off by default) drives both the mesh bridge and internet
 * gateway roles, matching iOS's unified Connectivity UX. Passive radio reception (`FROM_GATEWAY`
 * and `FROM_BRIDGE`) and mesh-only gateway uplink (`TO_GATEWAY`) work even while the switch is off.
 */
class BridgeRuntime internal constructor(
    context: Context,
    private val relayManagerProvider: () -> NostrRelayManager = {
        NostrRelayManager.getInstance(context.applicationContext)
    }
) : MeshBridgeTrafficHandler {

    private val appContext = context.applicationContext
    private val serialDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serialDispatcher)
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(BridgeUiState())
    val uiState: StateFlow<BridgeUiState> = _uiState.asStateFlow()

    private data class ActiveCellSnapshot(
        val cell: String,
        val liveLocationToken: Long?
    )

    private val outboundPolicy = AtomicReference(BridgeOutboundPolicy.DENIED)
    @Volatile
    private var enabledSnapshot = false
    private val activeCellSnapshot = AtomicReference<ActiveCellSnapshot?>(null)
    @Volatile
    private var started = false
    @Volatile
    private var panicQuiesced = false

    private val rendezvousSubscription = RelaySubscriptionSlot("mesh-bridge-rendezvous")
    private var localLocationCell: Pair<String, Long?>? = null
    private var maintenanceJob: Job? = null
    private data class PendingRendezvousEvent(
        val event: NostrEvent,
        val liveLocationToken: Long?
    )
    private val rendezvousEventQueue = Channel<PendingRendezvousEvent>(
        capacity = MAX_PENDING_RENDEZVOUS_EVENTS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val rendezvousConsumerStarted = AtomicBoolean(false)
    private data class PendingCarrier(
        val carrier: NostrCarrierPacket,
        val fromPeerID: String,
        val directedToUs: Boolean,
        val relayOnly: Boolean,
        val result: CompletableDeferred<Boolean>
    )
    private val carrierQueue = BoundedCarrierQueue<PendingCarrier>(
        maxPackets = MAX_PENDING_CARRIERS,
        maxBytes = MAX_PENDING_CARRIER_BYTES,
        onDrop = { it.result.complete(false) }
    )

    @Volatile
    private var relayManagerAccessed = false
    private val relayManager: NostrRelayManager by lazy {
        relayManagerAccessed = true
        relayManagerProvider()
    }
    private val locationChannels: LocationChannelManager by lazy {
        LocationChannelManager.getInstance(appContext)
    }
    private val dataManager: DataManager by lazy {
        DataManager(appContext).apply { loadGeohashBlockedUsers() }
    }
    @Volatile
    private var loadedBlockListGeneration: Long = -1L

    private fun currentMesh(): MeshService? = MeshServiceHolder.unifiedMeshService

    private val gatewayEngine: GatewayEngine = GatewayEngine(
        deps = object : GatewayEngine.Dependencies {
            override fun publishToGeohashRelays(event: NostrEvent, geohash: String): Boolean {
                if (panicQuiesced || !enabledSnapshot) return false
                return relayManager.sendEventToGeohash(
                    event = event,
                    geohash = geohash,
                    includeDefaults = false,
                    nRelays = GEOHASH_RELAY_COUNT,
                    liveLocationToken = null,
                    fallbackToDefaults = false,
                    owner = OWNER_BRIDGE,
                    deliveryGuard = { !panicQuiesced && enabledSnapshot },
                    ephemeral = true
                )
            }

            override fun broadcastCarrierToMesh(payload: ByteArray) {
                currentMesh()?.sendNostrCarrier(payload, recipientPeerID = null)
            }

            override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
                if (panicQuiesced) return false
                return currentMesh()?.sendNostrCarrier(payload, recipientPeerID = peerId) == true
            }

            override fun availableGatewayPeers(): List<String> = connectedPeersWith(PeerCapabilities.GATEWAY)

            override fun isRelaysConnected(): Boolean = relayManager.isConnected.value

            override fun currentGeohash(): String? = runCatching {
                (locationChannels.selectedChannel.value as? ChannelID.Location)?.channel?.geohash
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
            ): Boolean = runWithLiveConsent(liveLocationToken, action)
        },
        scheduleTimer = { delayMs, action ->
            scope.launch {
                delay(delayMs)
                if (!panicQuiesced) action()
            }
        }
    )

    private val bridgeEngine: BridgeEngine = BridgeEngine(
        deps = object : BridgeEngine.Dependencies {
            override fun publishToCellRelays(
                event: NostrEvent,
                cell: String,
                liveLocationToken: Long?,
                isLocalOutbound: Boolean
            ): Boolean {
                val guard: () -> Boolean = if (isLocalOutbound) {
                    {
                        !panicQuiesced &&
                            enabledSnapshot &&
                            outboundPolicy.get() == BridgeOutboundPolicy.ALLOWED
                    }
                } else {
                    { !panicQuiesced && enabledSnapshot }
                }
                if (!guard()) return false
                return relayManager.sendEventToGeohash(
                    event = event,
                    geohash = cell,
                    includeDefaults = false,
                    nRelays = GEOHASH_RELAY_COUNT,
                    liveLocationToken = liveLocationToken,
                    fallbackToDefaults = false,
                    owner = if (isLocalOutbound) OWNER_BRIDGE_OUTBOUND else OWNER_BRIDGE,
                    deliveryGuard = guard,
                    ephemeral = true
                )
            }

            override fun openRendezvousSubscription(
                cells: Set<String>,
                liveLocationToken: Long?
            ): Boolean {
                if (panicQuiesced ||
                    !enabledSnapshot ||
                    (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
                ) {
                    closeRendezvousSubscription()
                    return false
                }
                // Close any previous rendezvous subscription BEFORE replacing the relay lease so
                // activeSubscriptions no longer pins relays dropped by a directory refresh or
                // token change when acquireGeohashRelayLease releases unused relays.
                if (rendezvousSubscription.isOpen) {
                    rendezvousSubscription.close(relayManager::unsubscribe)
                }
                val targetRelays = relayManager.acquireGeohashRelayLease(
                    leaseKey = RENDEZVOUS_RELAY_LEASE_KEY,
                    geohashes = cells,
                    nRelays = GEOHASH_RELAY_COUNT,
                    includeDefaults = false,
                    liveLocationToken = liveLocationToken
                )
                if (targetRelays.isEmpty()) {
                    relayManager.releaseRelayLease(RENDEZVOUS_RELAY_LEASE_KEY)
                    return false
                }
                if (panicQuiesced ||
                    !enabledSnapshot ||
                    (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
                ) {
                    closeRendezvousSubscription()
                    return false
                }
                ensureRendezvousConsumerStarted()
                rendezvousSubscription.replace(
                    close = relayManager::unsubscribe,
                    open = { subId ->
                        relayManager.subscribe(
                            filter = NostrFilter.bridgeRendezvous(
                                cells = cells,
                                since = System.currentTimeMillis() - BridgeEngine.MAX_EVENT_AGE_MS
                            ),
                            id = subId,
                            handler = { event ->
                                if (!panicQuiesced &&
                                    enabledSnapshot &&
                                    (liveLocationToken == null ||
                                        LiveLocationPrivacyGate.accepts(liveLocationToken))
                                ) {
                                    rendezvousEventQueue.trySend(
                                        PendingRendezvousEvent(event, liveLocationToken)
                                    )
                                }
                            },
                            targetRelayUrls = targetRelays,
                            owner = OWNER_BRIDGE,
                            liveLocationToken = liveLocationToken,
                            observeOnly = true
                        )
                    }
                )
                return true
            }

            override fun closeRendezvousSubscription() {
                clearPendingRendezvousEvents()
                if (relayManagerAccessed) {
                    rendezvousSubscription.close(relayManager::unsubscribe)
                    relayManager.releaseRelayLease(RENDEZVOUS_RELAY_LEASE_KEY)
                }
            }

            override fun isRelaysConnected(): Boolean = relayManager.isConnected.value

            override fun ownLocationCell(): Pair<String, Long?>? = localLocationCell

            override fun requestLocationFix() {
                if (LiveLocationPrivacyGate.isEnabled) {
                    runCatching { locationChannels.refreshChannels() }
                }
            }

            override fun meshAdvertisedCell(): String? {
                val mesh = currentMesh() ?: return null
                return mesh.getPeerNicknames().keys
                    .asSequence()
                    .mapNotNull { mesh.getPeerInfo(it) }
                    .filter {
                        it.isConnected &&
                            it.hasVerifiedAnnouncement &&
                            it.capabilities?.contains(PeerCapabilities.BRIDGE) == true
                    }
                    .mapNotNull { GeohashValidation.canonicalBridgeCell(it.bridgeGeohash) }
                    .firstOrNull()
            }

            override fun availableBridgePeers(): List<String> = connectedPeersWith(PeerCapabilities.BRIDGE)

            override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
                if (panicQuiesced || outboundPolicy.get() != BridgeOutboundPolicy.ALLOWED) return false
                return currentMesh()?.sendNostrCarrier(payload, recipientPeerID = peerId) == true
            }

            override fun broadcastCarrierToMesh(payload: ByteArray) {
                currentMesh()?.sendNostrCarrier(payload, recipientPeerID = null)
            }

            override fun injectInboundBridgeMessage(message: InboundBridgeMessage): Boolean {
                if (panicQuiesced) return false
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
                isNostrSenderBlocked(pubkeyHex)

            override fun deriveBridgeIdentity(cell: String): NostrIdentity? =
                runCatching { NostrIdentityBridge.deriveBridgeIdentity(cell, appContext) }.getOrNull()

            override fun onStateChanged(state: BridgeUiState) {
                _uiState.value = state
            }

            override fun onActiveCellChanged(
                cell: String?,
                liveLocationToken: Long?,
                announce: Boolean
            ) {
                val snapshot = if (
                    panicQuiesced ||
                    cell == null ||
                    (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken))
                ) {
                    null
                } else {
                    ActiveCellSnapshot(cell, liveLocationToken)
                }
                activeCellSnapshot.set(snapshot)
                if (!panicQuiesced && announce) {
                    currentMesh()?.sendBroadcastAnnounce()
                }
            }

            override fun liveOutboundPolicy(): BridgeOutboundPolicy =
                if (panicQuiesced) BridgeOutboundPolicy.DENIED else outboundPolicy.get()

            override fun runWithLiveLocationConsent(
                liveLocationToken: Long?,
                action: () -> Boolean
            ): Boolean = runWithLiveConsent(liveLocationToken, action)
        },
        scheduleTimer = { delayMs, action ->
            scope.launch {
                delay(delayMs)
                if (!panicQuiesced) action()
            }
        }
    )

    private val liveLocationRevocationListener: () -> Unit = {
        activeCellSnapshot.updateAndGet { current ->
            if (current?.liveLocationToken != null) null else current
        }
        scope.launch {
            if (localLocationCell?.second != null) {
                localLocationCell = null
            }
            if (!panicQuiesced) {
                bridgeEngine.onLiveLocationRevoked()
            }
        }
    }

    private val relayDirectoryRefreshListener: () -> Unit = {
        scope.launch {
            if (!panicQuiesced) {
                bridgeEngine.onRelayDirectoryRefreshed()
                gatewayEngine.flushQueuedUplinks()
            }
        }
    }

    private val relayGeohashEventListener: (NostrEvent, String, Long?) -> Unit =
        { event, geohash, liveLocationToken ->
            onRelayGeohashEvent(event, geohash, liveLocationToken)
        }

    fun start() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            MeshBridgeTraffic.handler = this
            LiveLocationPrivacyGate.addRevocationListener(liveLocationRevocationListener)
            RelayDirectory.addRefreshListener(relayDirectoryRefreshListener)
            NostrBackgroundRuntime.addGeohashEventListener(relayGeohashEventListener)

            val persistedEnabled = prefs.getBoolean(KEY_ENABLED, false) && !panicQuiesced
            enabledSnapshot = persistedEnabled
            outboundPolicy.set(BridgeOutboundPolicy.capture(persistedEnabled, nearbyOnly = false))
            _uiState.value = BridgeUiState(enabled = persistedEnabled)
        }

        scope.launch {
            if (enabledSnapshot) {
                gatewayEngine.setEnabled(true)
                bridgeEngine.setEnabled(true)
                relayManager.connect()
                startMaintenanceLoop()
            }
        }

        ensureRendezvousConsumerStarted()

        // Single bounded consumer for inbound NOSTR_CARRIER packets; yields between carriers
        // so control operations (disable / Nearby-only / panic wipe) are never starved.
        scope.launch {
            while (true) {
                val pending = carrierQueue.receive()
                val accepted = if (panicQuiesced || pending.result.isCompleted) {
                    false
                } else {
                    try {
                        if (pending.relayOnly) {
                            if (pending.carrier.direction.isBridge) {
                                bridgeEngine.verifyDirectedCarrierForRelay(pending.carrier)
                            } else {
                                gatewayEngine.verifyDirectedCarrierForRelay(pending.carrier)
                            }
                        } else if (pending.carrier.direction.isBridge) {
                            bridgeEngine.handleMeshCarrier(
                                pending.carrier,
                                pending.fromPeerID,
                                pending.directedToUs
                            )
                        } else {
                            gatewayEngine.handleMeshCarrier(
                                pending.carrier,
                                pending.fromPeerID,
                                pending.directedToUs
                            )
                        }
                    } catch (ce: CancellationException) {
                        pending.result.complete(false)
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Ignoring malformed inbound NOSTR_CARRIER: ${t.message}")
                        false
                    }
                }
                pending.result.complete(accepted)
                yield()
            }
        }

        // Observe live neighborhood geohash cell from LocationChannelManager.
        scope.launch {
            locationChannels.availableChannels.collect { channels ->
                if (panicQuiesced) return@collect
                if (!LiveLocationPrivacyGate.isEnabled) {
                    if (localLocationCell?.second != null) {
                        localLocationCell = null
                        bridgeEngine.onLiveLocationRevoked()
                    }
                    return@collect
                }
                val token = LiveLocationPrivacyGate.captureToken()
                val cell = channels
                    .firstOrNull { it.level == GeohashChannelLevel.NEIGHBORHOOD }
                    ?.geohash
                    ?.let(GeohashValidation::canonicalBridgeCell)
                if (cell != null && token != null) {
                    localLocationCell = cell to token
                    bridgeEngine.refreshRendezvous()
                } else if (localLocationCell?.second != null) {
                    localLocationCell = null
                    bridgeEngine.onLiveLocationRevoked()
                }
            }
        }

        // Observe relay connectivity for uplink flushing and rendezvous recovery.
        scope.launch {
            relayManager.isConnected.collect { connected ->
                if (connected && !panicQuiesced) {
                    gatewayEngine.flushQueuedUplinks()
                    bridgeEngine.onRelaysConnected()
                }
            }
        }
    }

    /** Unified opt-in toggle for Mesh Bridge and Internet Gateway (off by default). */
    fun setEnabled(enabled: Boolean) {
        if (enabledSnapshot == enabled && !panicQuiesced) return
        if (enabled) panicQuiesced = false
        enabledSnapshot = enabled
        outboundPolicy.set(BridgeOutboundPolicy.capture(enabled, nearbyOnly = false))
        if (!enabled) {
            activeCellSnapshot.set(null)
            clearPendingRendezvousEvents()
            cancelPendingRelayPublications(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
            releaseEphemeralRelays(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
        }
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
        _uiState.value = _uiState.value.copy(
            enabled = enabled,
            nearbyOnly = false,
            activeCell = if (enabled) advertisedBridgeCell() else null,
            participants = if (enabled) _uiState.value.participants else emptyList()
        )
        scope.launch {
            gatewayEngine.setEnabled(enabled)
            bridgeEngine.setEnabled(enabled)
            if (enabled) {
                relayManager.connect()
                startMaintenanceLoop()
            } else {
                stopMaintenanceLoop()
                activeCellSnapshot.set(null)
                clearPendingRendezvousEvents()
            }
            currentMesh()?.sendBroadcastAnnounce()
        }
    }

    /** Per-session compose scope flag: keeps outgoing `#mesh` messages on local Bluetooth radio. */
    fun setNearbyOnly(nearbyOnly: Boolean) {
        outboundPolicy.set(BridgeOutboundPolicy.capture(enabledSnapshot, nearbyOnly))
        if (nearbyOnly) {
            cancelPendingRelayPublications(OWNER_BRIDGE_OUTBOUND)
        }
        scope.launch {
            bridgeEngine.setNearbyOnly(nearbyOnly)
        }
    }

    /**
     * True when this device currently has no Nostr relay connection and has at least one
     * verified connected mesh peer advertising [PeerCapabilities.GATEWAY].
     */
    fun canUplinkViaGateway(): Boolean =
        !panicQuiesced &&
            !relayManager.isConnected.value &&
            connectedPeersWith(PeerCapabilities.GATEWAY).isNotEmpty()

    /**
     * Attempts to uplink a locally signed geohash channel or Place Feed event through a nearby
     * mesh gateway when Nostr relays are unreachable. Works even when this device's own bridge
     * switch is off.
     */
    fun uplinkGeohashViaMesh(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) {
        if (panicQuiesced) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (panicQuiesced) return@launch
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@launch
            }
            gatewayEngine.uplinkViaMesh(event, geohash, liveLocationToken)
        }
    }

    /**
     * Suspending variant of [uplinkGeohashViaMesh] that awaits [GatewayEngine.uplinkViaMesh] on
     * the bridge actor and returns true only when the carrier was handed off to a gateway peer.
     */
    suspend fun uplinkGeohashViaMeshSuspend(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ): Boolean {
        if (panicQuiesced) return false
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
            return false
        }
        return withContext(serialDispatcher) {
            if (panicQuiesced) return@withContext false
            if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                return@withContext false
            }
            gatewayEngine.uplinkViaMesh(event, geohash, liveLocationToken)
        }
    }

    /** Called when a Nostr pubkey is blocked so bridged participants are pruned immediately. */
    fun onSenderBlocked(pubkeyHex: String) {
        if (panicQuiesced) return
        val normalized = pubkeyHex.trim().lowercase()
        if (normalized.isEmpty()) return
        scope.launch {
            if (panicQuiesced) return@launch
            bridgeEngine.onSenderBlocked(normalized)
        }
    }

    /** Called by [NostrBackgroundRuntime] when an inbound geohash event arrives from relays. */
    fun onRelayGeohashEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) {
        if (panicQuiesced || !enabledSnapshot) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (panicQuiesced || !enabledSnapshot) return@launch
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

    /**
     * Called by [PlaceFeedManager] when a verified Place Feed event (`kind 1`, `7`, `5`) is
     * received from relays (or published locally while online) for an open Place Feed session.
     */
    fun onRelayPlaceFeedEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) {
        if (panicQuiesced || !enabledSnapshot) return
        if (liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)) return
        scope.launch {
            if (panicQuiesced || !enabledSnapshot) return@launch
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

    /**
     * Updates the current non-live (e.g., synthetic lab) location cell without invoking device GPS.
     * Passing null clears the non-live cell.
     */
    internal suspend fun updateLocationCell(cell: String?, liveLocationToken: Long? = null) {
        withContext(serialDispatcher) {
            val canonical = GeohashValidation.canonicalBridgeCell(cell)
            localLocationCell = canonical?.let { it to liveLocationToken }
            bridgeEngine.refreshRendezvous(forceResubscribe = true)
        }
    }

    internal suspend fun handleSyntheticGatewayDownlink(event: NostrEvent, geohash: String) {
        withContext(serialDispatcher) {
            gatewayEngine.rebroadcastRelayEvent(event, geohash, signatureAlreadyVerified = false)
        }
    }

    internal suspend fun handleSyntheticBridgeRendezvous(event: NostrEvent) {
        withContext(serialDispatcher) {
            bridgeEngine.handleRendezvousEvent(event)
        }
    }

    internal suspend fun snapshotDiagnostics(): Diagnostics = withContext(serialDispatcher) {
        Diagnostics(
            enabled = bridgeEngine.isEnabled,
            nearbyOnly = bridgeEngine.nearbyOnly,
            activeCell = bridgeEngine.activeCell,
            gatewayPeers = connectedPeersWith(PeerCapabilities.GATEWAY),
            bridgePeers = connectedPeersWith(PeerCapabilities.BRIDGE),
            participants = bridgeEngine.uiState().participants,
            telemetry = BridgeTelemetrySnapshot(
                gatewayUplinksSent = gatewayEngine.uplinksSent,
                gatewayUplinksAccepted = gatewayEngine.uplinksAccepted,
                gatewayDownlinksSent = gatewayEngine.downlinksSent,
                gatewayDownlinksReceived = gatewayEngine.downlinksReceived,
                bridgeUplinksSent = bridgeEngine.uplinksSent,
                bridgeUplinksAccepted = bridgeEngine.uplinksAccepted,
                bridgeDownlinksSent = bridgeEngine.downlinksSent,
                bridgeDownlinksReceived = bridgeEngine.downlinksReceived,
                bridgeRendezvousInjected = bridgeEngine.rendezvousInjected
            )
        )
    }

    data class Diagnostics(
        val enabled: Boolean,
        val nearbyOnly: Boolean,
        val activeCell: String?,
        val gatewayPeers: List<String>,
        val bridgePeers: List<String>,
        val participants: List<BridgedParticipant>,
        val telemetry: BridgeTelemetrySnapshot
    )

    /**
     * Panic phase 1: immediately stops new bridge/gateway work, revokes outbound policy, cancels
     * pending relay publications, drops queued carriers, and drains [serialDispatcher] so no
     * in-flight bridged message can land after timelines are cleared.
     */
    suspend fun suspendForPanic() {
        outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        panicQuiesced = true
        enabledSnapshot = false
        activeCellSnapshot.set(null)
        cancelPendingRelayPublications(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
        releaseEphemeralRelays(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
        carrierQueue.clear()
        clearPendingRendezvousEvents()
        _uiState.value = BridgeUiState()
        withContext(serialDispatcher) {
            carrierQueue.clear()
            clearPendingRendezvousEvents()
            stopMaintenanceLoop()
            gatewayEngine.setEnabled(false)
            bridgeEngine.setEnabled(false)
            if (relayManagerAccessed) {
                rendezvousSubscription.close(relayManager::unsubscribe)
                relayManager.releaseRelayLease(RENDEZVOUS_RELAY_LEASE_KEY)
            }
            localLocationCell = null
        }
    }

    /** Panic phase 2: wipes engines, subscriptions, caches, and persisted bridge preferences. */
    @SuppressLint("ApplySharedPref", "UseKtx")
    suspend fun wipe(): Boolean {
        outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        panicQuiesced = true
        enabledSnapshot = false
        activeCellSnapshot.set(null)
        cancelPendingRelayPublications(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
        releaseEphemeralRelays(OWNER_BRIDGE, OWNER_BRIDGE_OUTBOUND)
        carrierQueue.clear()
        clearPendingRendezvousEvents()
        return withContext(serialDispatcher) {
            carrierQueue.clear()
            clearPendingRendezvousEvents()
            stopMaintenanceLoop()
            localLocationCell = null
            loadedBlockListGeneration = -1L
            gatewayEngine.wipe()
            bridgeEngine.wipe()
            val committed = runCatching {
                prefs.edit().clear().commit()
            }.getOrDefault(false)
            if (!committed) {
                Log.e(TAG, "Bridge preferences wipe could not be committed")
            }
            committed
        }
    }

    /**
     * Panic phase 3: restores passive carrier reception (`FROM_GATEWAY` / `FROM_BRIDGE`),
     * radio deduplication, and offline gateway uplinks after a confirmed wipe while keeping the
     * Mesh Bridge switch off (`enabled = false`, `outboundPolicy = DENIED`).
     */
    fun resumeAfterPanic() {
        enabledSnapshot = false
        outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        panicQuiesced = false
    }

    // MARK: - MeshBridgeTrafficHandler

    override fun runtimeCapabilities(): PeerCapabilities =
        if (enabledSnapshot && !panicQuiesced) {
            PeerCapabilities(PeerCapabilities.GATEWAY.rawValue or PeerCapabilities.BRIDGE.rawValue)
        } else {
            PeerCapabilities.NONE
        }

    override fun advertisedBridgeCell(): String? {
        if (!enabledSnapshot || panicQuiesced) return null
        val snapshot = activeCellSnapshot.get() ?: return null
        val liveToken = snapshot.liveLocationToken
        if (liveToken != null && !LiveLocationPrivacyGate.accepts(liveToken)) {
            return null
        }
        return snapshot.cell
    }

    override fun captureOutboundPolicy(): BridgeOutboundPolicy = outboundPolicy.get()

    override fun onOutgoingPublicMeshMessage(
        content: String,
        senderPeerID: String,
        timestampMs: Long,
        nickname: String?,
        policyAtSend: BridgeOutboundPolicy
    ) {
        if (panicQuiesced || !policyAtSend.permitsPublication(outboundPolicy.get())) return
        scope.launch {
            if (panicQuiesced || !policyAtSend.permitsPublication(outboundPolicy.get())) {
                return@launch
            }
            bridgeEngine.bridgeOutgoing(
                content = content,
                senderPeerId = senderPeerID,
                timestampMs = timestampMs,
                nickname = nickname,
                policyAtSend = policyAtSend
            )
        }
    }

    override fun onAuthenticatedRadioMessage(stableMessageID: String) {
        if (panicQuiesced || stableMessageID.isBlank()) return
        scope.launch {
            bridgeEngine.onAuthenticatedRadioMessage(stableMessageID)
        }
    }

    override fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement) {
        if (panicQuiesced) return
        if (announcement.capabilities?.contains(PeerCapabilities.BRIDGE) == true ||
            announcement.bridgeGeohash != null
        ) {
            scope.launch {
                if (enabledSnapshot) bridgeEngine.refreshRendezvous()
            }
        }
    }

    override suspend fun onNostrCarrier(
        payload: ByteArray,
        fromPeerID: String,
        directedToUs: Boolean
    ): Boolean {
        if (panicQuiesced) return false
        val carrier = NostrCarrierPacket.decode(payload) ?: return false
        // Validate addressing mode and canonical geohash synchronously before admission.
        if (carrier.direction.isDirected != directedToUs || !carrier.hasValidGeohash()) return false
        return enqueueCarrierVerification(
            carrier = carrier,
            fromPeerID = fromPeerID,
            directedToUs = directedToUs,
            relayOnly = false,
            payloadBytes = payload.size
        )
    }

    override suspend fun verifyDirectedNostrCarrierForRelay(
        payload: ByteArray,
        fromPeerID: String
    ): Boolean {
        if (panicQuiesced) return false
        val carrier = NostrCarrierPacket.decode(payload) ?: return false
        // Directed relay carriers must use a directed mode and canonical geohash.
        if (!carrier.direction.isDirected || !carrier.hasValidGeohash()) return false
        return enqueueCarrierVerification(
            carrier = carrier,
            fromPeerID = fromPeerID,
            directedToUs = false,
            relayOnly = true,
            payloadBytes = payload.size
        )
    }

    private suspend fun enqueueCarrierVerification(
        carrier: NostrCarrierPacket,
        fromPeerID: String,
        directedToUs: Boolean,
        relayOnly: Boolean,
        payloadBytes: Int
    ): Boolean {
        val verification = CompletableDeferred<Boolean>()
        val admitted = carrierQueue.tryEnqueue(
            PendingCarrier(carrier, fromPeerID, directedToUs, relayOnly, verification),
            payloadBytes
        )
        if (!admitted) {
            Log.w(TAG, "Dropping inbound NOSTR_CARRIER: bounded admission queue saturated")
            return false
        }
        return try {
            val verified = withTimeoutOrNull(CARRIER_VERIFICATION_TIMEOUT_MS) {
                verification.await()
            }
            if (verified == null) {
                verification.complete(false)
                false
            } else {
                verified
            }
        } catch (ce: CancellationException) {
            verification.complete(false)
            throw ce
        }
    }

    private fun ensureRendezvousConsumerStarted() {
        if (!rendezvousConsumerStarted.compareAndSet(false, true)) return
        // Single bounded consumer for observeOnly rendezvous events; yields between events so
        // carrierQueue verification and control operations are never starved past their timeouts.
        scope.launch {
            for (pending in rendezvousEventQueue) {
                if (!panicQuiesced &&
                    enabledSnapshot &&
                    (pending.liveLocationToken == null ||
                        LiveLocationPrivacyGate.accepts(pending.liveLocationToken))
                ) {
                    try {
                        bridgeEngine.handleRendezvousEvent(pending.event)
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

    private fun clearPendingRendezvousEvents() {
        while (rendezvousEventQueue.tryReceive().isSuccess) {
            // Drain buffered rendezvous events.
        }
    }

    private fun cancelPendingRelayPublications(vararg owners: String) {
        if (!relayManagerAccessed) return
        owners.forEach(relayManager::cancelPendingEvents)
    }

    private fun releaseEphemeralRelays(vararg owners: String) {
        if (!relayManagerAccessed) return
        owners.forEach(relayManager::releaseEphemeralRelays)
    }

    private fun isNostrSenderBlocked(pubkeyHex: String): Boolean {
        val currentGeneration = DataManager.blockListGeneration()
        if (loadedBlockListGeneration != currentGeneration) {
            dataManager.loadGeohashBlockedUsers()
            loadedBlockListGeneration = currentGeneration
        }
        val normalized = pubkeyHex.trim()
        if (normalized.isEmpty()) return false
        return dataManager.isGeohashUserBlocked(normalized) ||
            dataManager.isGeohashUserBlocked(normalized.lowercase())
    }

    private fun runWithLiveConsent(
        liveLocationToken: Long?,
        action: () -> Boolean
    ): Boolean {
        if (panicQuiesced) return false
        if (liveLocationToken == null) return action()
        var succeeded = false
        val allowed = LiveLocationPrivacyGate.runIfAllowed(liveLocationToken) {
            succeeded = action()
        }
        return allowed && succeeded
    }

    private fun connectedPeersWith(capability: PeerCapabilities): List<String> {
        val mesh = currentMesh() ?: return emptyList()
        return mesh.getPeerNicknames().keys
            .asSequence()
            .mapNotNull { mesh.getPeerInfo(it) }
            .filter {
                it.isConnected &&
                    it.hasVerifiedAnnouncement &&
                    it.capabilities?.contains(capability) == true
            }
            .map { it.id }
            .toList()
    }

    private fun startMaintenanceLoop() {
        if (maintenanceJob?.isActive == true) return
        maintenanceJob = scope.launch {
            while (enabledSnapshot && !panicQuiesced) {
                delay(BridgeEngine.PRESENCE_INTERVAL_MS)
                if (enabledSnapshot && !panicQuiesced) {
                    bridgeEngine.onMaintenanceTick()
                }
            }
        }
    }

    private fun stopMaintenanceLoop() {
        maintenanceJob?.cancel()
        maintenanceJob = null
    }

    companion object {
        private const val TAG = "BridgeRuntime"
        private const val PREFS_NAME = "bitchat_bridge"
        private const val KEY_ENABLED = "bridge_enabled_v1"
        private const val OWNER_BRIDGE = "mesh-bridge"
        private const val OWNER_BRIDGE_OUTBOUND = "mesh-bridge-outbound"
        private const val RENDEZVOUS_RELAY_LEASE_KEY = "mesh-bridge-rendezvous"
        private const val GEOHASH_RELAY_COUNT = 5
        private const val MAX_PENDING_CARRIERS = 64
        private const val MAX_PENDING_CARRIER_BYTES = 256 * 1024
        internal const val MAX_PENDING_RENDEZVOUS_EVENTS = 256
        private const val CARRIER_VERIFICATION_TIMEOUT_MS = 2_000L

        @Volatile
        private var instance: BridgeRuntime? = null

        fun getInstance(context: Context): BridgeRuntime =
            instance ?: synchronized(this) {
                instance ?: BridgeRuntime(context.applicationContext).also { instance = it }
            }

        fun tryGetInstance(): BridgeRuntime? = instance
    }
}
