package com.bitchat.android.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.MeshBridgeTrafficHandler
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.nostr.relay.RelayDirectory
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    relayManagerProvider: () -> NostrRelayManager = {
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

    private val gate = BridgeGate()
    private val relays = BridgeRelays(relayManagerProvider)
    private val blockList = BridgeBlockList(appContext)
    private val activeCellSnapshot = AtomicReference<ActiveCellSnapshot?>(null)
    @Volatile
    private var started = false

    private var localLocationCell: Pair<String, Long?>? = null
    private var maintenanceJob: Job? = null
    private val locationChannels: LocationChannelManager by lazy {
        LocationChannelManager.getInstance(appContext)
    }

    private val rendezvousSubscription =
        RendezvousSubscription(scope, gate, relays, ::handleRendezvousEvent)

    private val gatewayEngine: GatewayEngine = GatewayEngine(
        deps = GatewayEngineAdapter(gate, relays, locationChannels = { locationChannels }),
        scheduleTimer = ::scheduleTimer
    )

    private val bridgeEngine: BridgeEngine = BridgeEngine(
        deps = BridgeEngineAdapter(
            appContext = appContext,
            gate = gate,
            relays = relays,
            rendezvousSubscription = rendezvousSubscription,
            blockList = blockList,
            activeCellSnapshot = activeCellSnapshot,
            locationChannels = { locationChannels },
            localLocationCell = { localLocationCell },
            publishState = { _uiState.value = it }
        ),
        scheduleTimer = ::scheduleTimer
    )

    private val gatewayTraffic =
        GatewayTraffic(scope, serialDispatcher, gate, relays, gatewayEngine)
    private val carrierAdmission = CarrierAdmission(scope, gate, gatewayEngine, bridgeEngine)

    private val liveLocationRevocationListener: () -> Unit = {
        activeCellSnapshot.updateAndGet { current ->
            if (current?.liveLocationToken != null) null else current
        }
        scope.launch {
            if (localLocationCell?.second != null) {
                localLocationCell = null
            }
            if (!gate.panicQuiesced) {
                bridgeEngine.onLiveLocationRevoked()
            }
        }
    }

    private val relayDirectoryRefreshListener: () -> Unit = {
        scope.launch {
            if (!gate.panicQuiesced) {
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

            val persistedEnabled = prefs.getBoolean(KEY_ENABLED, false) && !gate.panicQuiesced
            gate.enabled = persistedEnabled
            gate.outboundPolicy.set(BridgeOutboundPolicy.capture(persistedEnabled, nearbyOnly = false))
            _uiState.value = BridgeUiState(enabled = persistedEnabled)
        }

        scope.launch {
            if (gate.enabled) {
                gatewayEngine.setEnabled(true)
                bridgeEngine.setEnabled(true)
                relays.manager.connect()
                startMaintenanceLoop()
            }
        }

        rendezvousSubscription.ensureConsumerStarted()
        carrierAdmission.startConsumer()

        // Observe live neighborhood geohash cell from LocationChannelManager.
        scope.launch {
            locationChannels.availableChannels.collect { channels ->
                if (gate.panicQuiesced) return@collect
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
            relays.manager.isConnected.collect { connected ->
                if (connected && !gate.panicQuiesced) {
                    gatewayEngine.flushQueuedUplinks()
                    bridgeEngine.onRelaysConnected()
                }
            }
        }
    }

    /** Unified opt-in toggle for Mesh Bridge and Internet Gateway (off by default). */
    fun setEnabled(enabled: Boolean) {
        if (gate.enabled == enabled && !gate.panicQuiesced) return
        if (enabled) gate.panicQuiesced = false
        gate.enabled = enabled
        gate.outboundPolicy.set(BridgeOutboundPolicy.capture(enabled, nearbyOnly = false))
        if (!enabled) {
            activeCellSnapshot.set(null)
            rendezvousSubscription.clearPendingEvents()
            relays.cancelPendingRelayPublications(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
            relays.releaseEphemeralRelays(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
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
                relays.manager.connect()
                startMaintenanceLoop()
            } else {
                stopMaintenanceLoop()
                activeCellSnapshot.set(null)
                rendezvousSubscription.clearPendingEvents()
            }
            BridgeMeshPeers.currentMesh()?.sendBroadcastAnnounce()
        }
    }

    /** Per-session compose scope flag: keeps outgoing `#mesh` messages on local Bluetooth radio. */
    fun setNearbyOnly(nearbyOnly: Boolean) {
        gate.outboundPolicy.set(BridgeOutboundPolicy.capture(gate.enabled, nearbyOnly))
        if (nearbyOnly) {
            relays.cancelPendingRelayPublications(BridgeRelays.OWNER_BRIDGE_OUTBOUND)
        }
        scope.launch {
            bridgeEngine.setNearbyOnly(nearbyOnly)
        }
    }

    /**
     * True when this device currently has no Nostr relay connection and has at least one
     * verified connected mesh peer advertising [PeerCapabilities.GATEWAY].
     */
    fun canUplinkViaGateway(): Boolean = gatewayTraffic.canUplinkViaGateway()

    /**
     * Attempts to uplink a locally signed geohash channel or Place Feed event through a nearby
     * mesh gateway when Nostr relays are unreachable. Works even when this device's own bridge
     * switch is off.
     */
    fun uplinkGeohashViaMesh(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) = gatewayTraffic.uplink(event, geohash, liveLocationToken)

    /**
     * Suspending variant of [uplinkGeohashViaMesh] that awaits [GatewayEngine.uplinkViaMesh] on
     * the bridge actor and returns true only when the carrier was handed off to a gateway peer.
     */
    suspend fun uplinkGeohashViaMeshSuspend(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ): Boolean = gatewayTraffic.uplinkAndWait(event, geohash, liveLocationToken)

    /** Called when a Nostr pubkey is blocked so bridged participants are pruned immediately. */
    fun onSenderBlocked(pubkeyHex: String) {
        if (gate.panicQuiesced) return
        val normalized = pubkeyHex.trim().lowercase()
        if (normalized.isEmpty()) return
        scope.launch {
            if (gate.panicQuiesced) return@launch
            bridgeEngine.onSenderBlocked(normalized)
        }
    }

    /** Called by [NostrBackgroundRuntime] when an inbound geohash event arrives from relays. */
    fun onRelayGeohashEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) = gatewayTraffic.onRelayGeohashEvent(event, geohash, liveLocationToken)

    /**
     * Called by [PlaceFeedManager] when a verified Place Feed event (`kind 1`, `7`, `5`) is
     * received from relays (or published locally while online) for an open Place Feed session.
     */
    fun onRelayPlaceFeedEvent(
        event: NostrEvent,
        geohash: String,
        liveLocationToken: Long? = null
    ) = gatewayTraffic.onRelayPlaceFeedEvent(event, geohash, liveLocationToken)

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
            gatewayPeers = BridgeMeshPeers.connectedPeersWith(PeerCapabilities.GATEWAY),
            bridgePeers = BridgeMeshPeers.connectedPeersWith(PeerCapabilities.BRIDGE),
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
        gate.outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        gate.panicQuiesced = true
        gate.enabled = false
        activeCellSnapshot.set(null)
        relays.cancelPendingRelayPublications(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
        relays.releaseEphemeralRelays(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
        carrierAdmission.clear()
        rendezvousSubscription.clearPendingEvents()
        _uiState.value = BridgeUiState()
        withContext(serialDispatcher) {
            carrierAdmission.clear()
            rendezvousSubscription.clearPendingEvents()
            stopMaintenanceLoop()
            gatewayEngine.setEnabled(false)
            bridgeEngine.setEnabled(false)
            rendezvousSubscription.release()
            localLocationCell = null
        }
    }

    /** Panic phase 2: wipes engines, subscriptions, caches, and persisted bridge preferences. */
    @SuppressLint("ApplySharedPref", "UseKtx")
    suspend fun wipe(): Boolean {
        gate.outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        gate.panicQuiesced = true
        gate.enabled = false
        activeCellSnapshot.set(null)
        relays.cancelPendingRelayPublications(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
        relays.releaseEphemeralRelays(BridgeRelays.OWNER_BRIDGE, BridgeRelays.OWNER_BRIDGE_OUTBOUND)
        carrierAdmission.clear()
        rendezvousSubscription.clearPendingEvents()
        return withContext(serialDispatcher) {
            carrierAdmission.clear()
            rendezvousSubscription.clearPendingEvents()
            stopMaintenanceLoop()
            localLocationCell = null
            blockList.invalidate()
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
        gate.enabled = false
        gate.outboundPolicy.set(BridgeOutboundPolicy.DENIED)
        gate.panicQuiesced = false
    }

    // MARK: - MeshBridgeTrafficHandler

    override fun runtimeCapabilities(): PeerCapabilities =
        if (gate.enabled && !gate.panicQuiesced) {
            PeerCapabilities(PeerCapabilities.GATEWAY.rawValue or PeerCapabilities.BRIDGE.rawValue)
        } else {
            PeerCapabilities.NONE
        }

    override fun advertisedBridgeCell(): String? {
        if (!gate.enabled || gate.panicQuiesced) return null
        val snapshot = activeCellSnapshot.get() ?: return null
        val liveToken = snapshot.liveLocationToken
        if (liveToken != null && !LiveLocationPrivacyGate.accepts(liveToken)) {
            return null
        }
        return snapshot.cell
    }

    override fun captureOutboundPolicy(): BridgeOutboundPolicy = gate.outboundPolicy.get()

    override fun onOutgoingPublicMeshMessage(
        content: String,
        senderPeerID: String,
        timestampMs: Long,
        nickname: String?,
        policyAtSend: BridgeOutboundPolicy
    ) {
        if (gate.panicQuiesced || !policyAtSend.permitsPublication(gate.outboundPolicy.get())) return
        scope.launch {
            if (gate.panicQuiesced || !policyAtSend.permitsPublication(gate.outboundPolicy.get())) {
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
        if (gate.panicQuiesced || stableMessageID.isBlank()) return
        scope.launch {
            bridgeEngine.onAuthenticatedRadioMessage(stableMessageID)
        }
    }

    override fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement) {
        if (gate.panicQuiesced) return
        if (announcement.capabilities?.contains(PeerCapabilities.BRIDGE) == true ||
            announcement.bridgeGeohash != null
        ) {
            scope.launch {
                if (gate.enabled) bridgeEngine.refreshRendezvous()
            }
        }
    }

    override suspend fun onNostrCarrier(
        payload: ByteArray,
        fromPeerID: String,
        directedToUs: Boolean
    ): Boolean = carrierAdmission.handle(payload, fromPeerID, directedToUs)

    override suspend fun verifyDirectedNostrCarrierForRelay(
        payload: ByteArray,
        fromPeerID: String
    ): Boolean = carrierAdmission.verifyDirectedForRelay(payload, fromPeerID)

    private fun handleRendezvousEvent(event: NostrEvent) = bridgeEngine.handleRendezvousEvent(event)

    private fun scheduleTimer(delayMs: Long, action: () -> Unit) {
        scope.launch {
            delay(delayMs)
            if (!gate.panicQuiesced) action()
        }
    }

    private fun startMaintenanceLoop() {
        if (maintenanceJob?.isActive == true) return
        maintenanceJob = scope.launch {
            while (gate.enabled && !gate.panicQuiesced) {
                delay(BridgeEngine.PRESENCE_INTERVAL_MS)
                if (gate.enabled && !gate.panicQuiesced) {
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
        internal const val MAX_PENDING_RENDEZVOUS_EVENTS = 256

        @Volatile
        private var instance: BridgeRuntime? = null

        fun getInstance(context: Context): BridgeRuntime =
            instance ?: synchronized(this) {
                instance ?: BridgeRuntime(context.applicationContext).also { instance = it }
            }

        fun tryGetInstance(): BridgeRuntime? = instance
    }
}
