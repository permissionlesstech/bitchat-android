package com.bitchat.android.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.toHexString

/**
 * Debug settings manager for controlling debug features and collecting debug data
 */
class DebugSettingsManager private constructor() {
    // NOTE: Referenced from mesh and wear layers; keep free of Compose/UI dependencies.
    
    companion object {
        @Volatile
        private var INSTANCE: DebugSettingsManager? = null
        
        fun getInstance(): DebugSettingsManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DebugSettingsManager().also { INSTANCE = it }
            }
        }
    }
    
    // Debug settings state
    private val _verboseLoggingEnabled = MutableStateFlow(false)
    val verboseLoggingEnabled: StateFlow<Boolean> = _verboseLoggingEnabled.asStateFlow()
    
    private val _gattServerEnabled = MutableStateFlow(true)
    val gattServerEnabled: StateFlow<Boolean> = _gattServerEnabled.asStateFlow()
    
    private val _gattClientEnabled = MutableStateFlow(true)
    val gattClientEnabled: StateFlow<Boolean> = _gattClientEnabled.asStateFlow()
    
    private val _packetRelayEnabled = MutableStateFlow(true)
    val packetRelayEnabled: StateFlow<Boolean> = _packetRelayEnabled.asStateFlow()

    // Master transport toggles
    private val _bleEnabled = MutableStateFlow(true)
    val bleEnabled: StateFlow<Boolean> = _bleEnabled.asStateFlow()

    private val _wifiAwareEnabled = MutableStateFlow(false)
    val wifiAwareEnabled: StateFlow<Boolean> = _wifiAwareEnabled.asStateFlow()

    // Master transport toggles
    private val _wifiAwareVerbose = MutableStateFlow(false)
    val wifiAwareVerbose: StateFlow<Boolean> = _wifiAwareVerbose.asStateFlow()

    // Visibility of the debug sheet; gates heavy work
    private val _debugSheetVisible = MutableStateFlow(false)
    val debugSheetVisible: StateFlow<Boolean> = _debugSheetVisible.asStateFlow()
    fun setDebugSheetVisible(visible: Boolean) {
        _debugSheetVisible.value = visible
        if (visible) refreshTrafficStats()
    }

    // Connection limit overrides (debug)
    private val _maxConnectionsOverall = MutableStateFlow(8)
    val maxConnectionsOverall: StateFlow<Int> = _maxConnectionsOverall.asStateFlow()
    private val _maxServerConnections = MutableStateFlow(8)
    val maxServerConnections: StateFlow<Int> = _maxServerConnections.asStateFlow()
    private val _maxClientConnections = MutableStateFlow(8)
    val maxClientConnections: StateFlow<Int> = _maxClientConnections.asStateFlow()
    
    init {
        // Load persisted defaults (if preference manager already initialized)
        try {
            _verboseLoggingEnabled.value = DebugPreferenceManager.getVerboseLogging(false)
            _gattServerEnabled.value = DebugPreferenceManager.getGattServerEnabled(true)
            _gattClientEnabled.value = DebugPreferenceManager.getGattClientEnabled(true)
            _packetRelayEnabled.value = DebugPreferenceManager.getPacketRelayEnabled(true)
            _maxConnectionsOverall.value = DebugPreferenceManager.getMaxConnectionsOverall(8)
            _maxServerConnections.value = DebugPreferenceManager.getMaxConnectionsServer(8)
            _maxClientConnections.value = DebugPreferenceManager.getMaxConnectionsClient(8)
            // Transport toggles
            _bleEnabled.value = DebugPreferenceManager.getBleEnabled(true)
            _wifiAwareEnabled.value = DebugPreferenceManager.getWifiAwareEnabled(false)
            _wifiAwareVerbose.value = DebugPreferenceManager.getWifiAwareVerbose(false)
        } catch (_: Exception) {
            // Preferences not ready yet; keep defaults. They will be applied on first change.
        }
    }

    // Debug data collections
    private val events = DebugEventLog(verboseLoggingEnabled, debugSheetVisible)
    val debugMessages: StateFlow<List<DebugMessage>> = events.debugMessages
    val scanResults: StateFlow<List<DebugScanResult>> = events.scanResults

    private val _connectedDevices = MutableStateFlow<List<ConnectedDevice>>(emptyList())
    val connectedDevices: StateFlow<List<ConnectedDevice>> = _connectedDevices.asStateFlow()
    
    // Packet relay statistics
    private val traffic = DebugTrafficStats(debugSheetVisible)
    val relayStats: StateFlow<PacketRelayStats> = traffic.relayStats

    // Per-minute counts per key
    val perDeviceIncomingLastMinute: StateFlow<Map<String, Int>> = traffic.perDeviceIncomingLastMinute
    val perDeviceOutgoingLastMinute: StateFlow<Map<String, Int>> = traffic.perDeviceOutgoingLastMinute
    val perPeerIncomingLastMinute: StateFlow<Map<String, Int>> = traffic.perPeerIncomingLastMinute
    val perPeerOutgoingLastMinute: StateFlow<Map<String, Int>> = traffic.perPeerOutgoingLastMinute

    // Totals per key (since app start)
    val perDeviceIncomingTotal: StateFlow<Map<String, Long>> = traffic.perDeviceIncomingTotal
    val perDeviceOutgoingTotal: StateFlow<Map<String, Long>> = traffic.perDeviceOutgoingTotal
    val perPeerIncomingTotal: StateFlow<Map<String, Long>> = traffic.perPeerIncomingTotal
    val perPeerOutgoingTotal: StateFlow<Map<String, Long>> = traffic.perPeerOutgoingTotal

    /**
     * Recompute rates and totals now. Packets publish them as they arrive, so without this the
     * last rate would stay on screen after traffic stops.
     */
    fun refreshTrafficStats() = traffic.refresh()

    // MARK: - Setting Controls
    
    fun setVerboseLoggingEnabled(enabled: Boolean) {
        DebugPreferenceManager.setVerboseLogging(enabled)
        _verboseLoggingEnabled.value = enabled
        if (enabled) {
            addDebugMessage(DebugMessage.SystemMessage("🔊 Verbose logging enabled"))
        } else {
            addDebugMessage(DebugMessage.SystemMessage("🔇 Verbose logging disabled"))
        }
    }
    
    fun setGattServerEnabled(enabled: Boolean) {
        DebugPreferenceManager.setGattServerEnabled(enabled)
        _gattServerEnabled.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(
            if (enabled) "🟢 GATT Server enabled" else "🔴 GATT Server disabled"
        ))
    }
    
    fun setGattClientEnabled(enabled: Boolean) {
        DebugPreferenceManager.setGattClientEnabled(enabled)
        _gattClientEnabled.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(
            if (enabled) "🟢 GATT Client enabled" else "🔴 GATT Client disabled"
        ))
    }
    
    fun setPacketRelayEnabled(enabled: Boolean) {
        DebugPreferenceManager.setPacketRelayEnabled(enabled)
        _packetRelayEnabled.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(
            if (enabled) "📡 Packet relay enabled" else "🚫 Packet relay disabled"
        ))
    }

    @Volatile
    private var transportToggles: TransportToggles = TransportToggles.NoOp

    fun setTransportToggles(toggles: TransportToggles) {
        transportToggles = toggles
    }

    fun setBleEnabled(enabled: Boolean) {
        DebugPreferenceManager.setBleEnabled(enabled)
        _bleEnabled.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(if (enabled) "🟢 BLE enabled" else "🔴 BLE disabled"))
        try {
            transportToggles.setBleEnabled(enabled)
        } catch (_: Exception) { }
    }

    fun setWifiAwareEnabled(enabled: Boolean) {
        DebugPreferenceManager.setWifiAwareEnabled(enabled)
        _wifiAwareEnabled.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(if (enabled) "🟢 Wi‑Fi Aware enabled" else "🔴 Wi‑Fi Aware disabled"))
        try {
            transportToggles.setWifiAwareEnabled(enabled)
        } catch (_: Exception) { }
    }

    fun setWifiAwareVerbose(enabled: Boolean) {
        DebugPreferenceManager.setWifiAwareVerbose(enabled)
        _wifiAwareVerbose.value = enabled
        addDebugMessage(DebugMessage.SystemMessage(if (enabled) "🔊 Wi‑Fi Aware verbose logging enabled" else "🔇 Wi‑Fi Aware verbose logging disabled"))
    }

    fun setMaxConnectionsOverall(value: Int) {
        val clamped = value.coerceIn(1, 32)
        DebugPreferenceManager.setMaxConnectionsOverall(clamped)
        _maxConnectionsOverall.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("🔢 Max overall connections set to $clamped"))
    }

    fun setMaxServerConnections(value: Int) {
        val clamped = value.coerceIn(1, 32)
        DebugPreferenceManager.setMaxConnectionsServer(clamped)
        _maxServerConnections.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("🖥️ Max server connections set to $clamped"))
    }

    fun setMaxClientConnections(value: Int) {
        val clamped = value.coerceIn(1, 32)
        DebugPreferenceManager.setMaxConnectionsClient(clamped)
        _maxClientConnections.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("📱 Max client connections set to $clamped"))
    }
    
    // MARK: - Debug Data Collection
    
    fun addDebugMessage(message: DebugMessage) = events.addDebugMessage(message)

    fun addScanResult(scanResult: DebugScanResult) = events.addScanResult(scanResult)

    fun updateConnectedDevices(devices: List<ConnectedDevice>) {
        _connectedDevices.value = devices
    }

    // Wi‑Fi Aware debug collections
    private val _wifiAwareDiscovered = MutableStateFlow<Map<String, String>>(emptyMap()) // peerID->nickname
    val wifiAwareDiscovered: StateFlow<Map<String, String>> = _wifiAwareDiscovered.asStateFlow()

    private val _wifiAwareConnected = MutableStateFlow<Map<String, String>>(emptyMap()) // peerID->ip
    val wifiAwareConnected: StateFlow<Map<String, String>> = _wifiAwareConnected.asStateFlow()

    fun updateWifiAwareDiscovered(map: Map<String, String>) { _wifiAwareDiscovered.value = map }
    fun updateWifiAwareConnected(map: Map<String, String>) { _wifiAwareConnected.value = map }
    
    // Sync/GCS settings (UI-configurable)
    private val _seenPacketCapacity = MutableStateFlow(DebugPreferenceManager.getSeenPacketCapacity(500))
    val seenPacketCapacity: StateFlow<Int> = _seenPacketCapacity.asStateFlow()

    private val _gcsMaxBytes = MutableStateFlow(DebugPreferenceManager.getGcsMaxFilterBytes(400))
    val gcsMaxBytes: StateFlow<Int> = _gcsMaxBytes.asStateFlow()

    private val _gcsFprPercent = MutableStateFlow(DebugPreferenceManager.getGcsFprPercent(1.0))
    val gcsFprPercent: StateFlow<Double> = _gcsFprPercent.asStateFlow()

    fun setSeenPacketCapacity(value: Int) {
        val clamped = value.coerceIn(10, 1000)
        DebugPreferenceManager.setSeenPacketCapacity(clamped)
        _seenPacketCapacity.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("🧩 max packets per sync set to $clamped"))
    }

    fun setGcsMaxBytes(value: Int) {
        val clamped = value.coerceIn(128, 1024)
        DebugPreferenceManager.setGcsMaxFilterBytes(clamped)
        _gcsMaxBytes.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("🌸 max GCS filter size set to $clamped bytes"))
    }

    fun setGcsFprPercent(value: Double) {
        val clamped = value.coerceIn(0.1, 5.0)
        DebugPreferenceManager.setGcsFprPercent(clamped)
        _gcsFprPercent.value = clamped
        addDebugMessage(DebugMessage.SystemMessage("🎯 GCS FPR set to ${String.format("%.2f", clamped)}%"))
    }
    
    // MARK: - Debug Message Creation Helpers
    
    fun logPeerConnection(peerID: String, nickname: String, deviceID: String, isInbound: Boolean) {
        if (verboseLoggingEnabled.value) {
            val direction = if (isInbound) "connected to our server" else "we connected as client"
            addDebugMessage(DebugMessage.PeerEvent(
                "🔗 $nickname ($peerID) $direction via device $deviceID"
            ))
        }
    }
    
    fun logIncomingPacket(senderPeerID: String, senderNickname: String?, messageType: String, viaDeviceId: String?) {
        if (verboseLoggingEnabled.value) {
            val who = if (!senderNickname.isNullOrBlank()) "$senderNickname ($senderPeerID)" else senderPeerID
            val routeInfo = if (!viaDeviceId.isNullOrBlank()) " via $viaDeviceId" else " (direct)"
            addDebugMessage(DebugMessage.PacketEvent(
                "📦 Received $messageType from $who$routeInfo"
            ))
        }
    }
    fun logPacketRelay(
        packetType: String,
        originalPeerID: String,
        originalNickname: String?,
        viaDeviceId: String?
    ) {
        // Backward-compatible simple API; delegate to detailed formatter with best effort
        logPacketRelayDetailed(
            packetType = packetType,
            senderPeerID = originalPeerID,
            senderNickname = originalNickname,
            fromPeerID = null,
            fromNickname = null,
            fromDeviceAddress = viaDeviceId,
            toPeerID = null,
            toNickname = null,
            toDeviceAddress = null,
            ttl = null,
            isRelay = true
        )
    }
    

    // New, more detailed relay logger used by the mesh/broadcaster
    fun logPacketRelayDetailed(
        packetType: String,
        senderPeerID: String?,
        senderNickname: String?,
        fromPeerID: String?,
        fromNickname: String?,
        fromDeviceAddress: String?,
        toPeerID: String?,
        toNickname: String?,
        toDeviceAddress: String?,
        ttl: UByte?,
        isRelay: Boolean = true,
        packetVersion: UByte = 1u,
        routeInfo: String? = null
    ) {
        // Fast path: do zero string formatting when verbose logging is off.
        if (!verboseLoggingEnabled.value) return

        val senderLabel = when {
            !senderNickname.isNullOrBlank() && !senderPeerID.isNullOrBlank() -> "$senderNickname ($senderPeerID)"
            !senderNickname.isNullOrBlank() -> senderNickname
            !senderPeerID.isNullOrBlank() -> senderPeerID
            else -> "unknown"
        }
        val fromName = when {
            !fromNickname.isNullOrBlank() -> fromNickname
            !fromPeerID.isNullOrBlank() -> fromPeerID
            else -> "unknown"
        }
        val toName = when {
            !toNickname.isNullOrBlank() -> toNickname
            !toPeerID.isNullOrBlank() -> toPeerID
            else -> "unknown"
        }

        val fromAddr = fromDeviceAddress ?: "?"
        val toAddr = toDeviceAddress ?: "?"
        val ttlStr = ttl?.toString() ?: "?"
        val routeStr = if (routeInfo != null) " $routeInfo" else ""

        if (isRelay) {
            // Relay: show [previousPeer] -> [nextPeer]
            addDebugMessage(
                DebugMessage.RelayEvent(
                    "♻️ Relayed v$packetVersion $packetType by $senderLabel from $fromName (${fromPeerID ?: "?"}, $fromAddr) to $toName (${toPeerID ?: "?"}, $toAddr) with TTL $ttlStr$routeStr"
                )
            )
        } else {
            addDebugMessage(
                DebugMessage.PacketEvent(
                    "📤 Sent v$packetVersion $packetType by $senderLabel to $toName (${toPeerID ?: "?"}, $toAddr) with TTL $ttlStr$routeStr"
                )
            )
        }
    }

    // MARK: - Debug Events for Animation
    sealed class MeshVisualEvent {
        data class PacketActivity(val peerID: String) : MeshVisualEvent()
        data class RouteActivity(val route: List<String>) : MeshVisualEvent()
    }

    private val _meshVisualEvents = kotlinx.coroutines.flow.MutableSharedFlow<MeshVisualEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val meshVisualEvents: kotlinx.coroutines.flow.SharedFlow<MeshVisualEvent> = _meshVisualEvents.asSharedFlow()

    fun emitVisualEvent(event: MeshVisualEvent) {
        if (_debugSheetVisible.value) {
            _meshVisualEvents.tryEmit(event)
        }
    }

    // Peer nickname resolver
    private var nicknameResolver: ((String) -> String?)? = null
    fun setNicknameResolver(resolver: (String) -> String?) { nicknameResolver = resolver }
    fun clearNicknameResolver(resolver: (String) -> String?) {
        if (nicknameResolver === resolver) nicknameResolver = null
    }
    
    // Explicit incoming/outgoing logging to avoid double counting
    fun logIncoming(packet: BitchatPacket, fromPeerID: String, fromNickname: String?, fromDeviceAddress: String?, myPeerID: String) {
        // Lightweight lock-free totals and zero-allocation ring buffers always stay accurate
        // even when the debug sheet is closed (no UI StateFlow updates while hidden).
        traffic.countIncoming(fromPeerID, fromDeviceAddress)

        val verbose = verboseLoggingEnabled.value
        val visible = _debugSheetVisible.value
        if (!verbose && !visible) return

        val route = packet.route
        if (verbose) {
            val packetType = packet.type.toString()
            val packetVersion = packet.version
            val routeStr = if (!route.isNullOrEmpty()) " routed: ${route.size} hops" else ""
            val resolvedNick = fromNickname ?: nicknameResolver?.invoke(fromPeerID) ?: "unknown"
            val who = if (resolvedNick != "unknown") "$resolvedNick ($fromPeerID)" else fromPeerID
            addDebugMessage(DebugMessage.PacketEvent("📥 Incoming v$packetVersion $packetType from $who (${fromDeviceAddress ?: "?"})$routeStr"))
        }

        if (!visible) return

        emitVisualEvent(MeshVisualEvent.PacketActivity(fromPeerID))
        if (!route.isNullOrEmpty()) {
            val fullRoute = ArrayList<String>(route.size + 2)
            fullRoute.add(packet.senderID.toHexString())
            route.forEach { fullRoute.add(it.toHexString()) }
            packet.recipientID?.let { fullRoute.add(it.toHexString()) }
            emitVisualEvent(MeshVisualEvent.RouteActivity(fullRoute))
        }

        traffic.publishIncoming(isDeviceKnown = fromDeviceAddress != null)
    }

    fun logOutgoing(packetType: String, toPeerID: String?, toNickname: String?, toDeviceAddress: String?, previousHopPeerID: String? = null, packetVersion: UByte = 1u, routeInfo: String? = null) {
        // Lightweight lock-free totals and zero-allocation ring buffers always stay accurate
        // even when the debug sheet is closed (no UI StateFlow updates while hidden).
        val peerKey = toPeerID ?: previousHopPeerID
        traffic.countOutgoing(peerKey, toDeviceAddress)

        val verbose = verboseLoggingEnabled.value
        val visible = _debugSheetVisible.value
        if (!verbose && !visible) return

        if (verbose) {
            val who = toNickname ?: toPeerID ?: "unknown"
            val routeStr = if (routeInfo != null) " $routeInfo" else ""
            addDebugMessage(DebugMessage.PacketEvent("📤 Outgoing v$packetVersion $packetType to $who (${toPeerID ?: "?"}, ${toDeviceAddress ?: "?"})$routeStr"))
        }

        if (!visible) return

        traffic.publishOutgoing(isDeviceKnown = toDeviceAddress != null, isPeerKnown = peerKey != null)
    }
    
    // MARK: - Clear Data
    
    fun clearDebugMessages() = events.clearDebugMessages()
}
