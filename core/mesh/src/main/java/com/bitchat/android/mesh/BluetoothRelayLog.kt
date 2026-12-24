package com.bitchat.android.mesh

import com.bitchat.android.diagnostics.DebugSettingsManager

/** What the debug log says about a packet, whichever link it leaves on. */
internal data class BluetoothRelayLogContext(
    val typeName: String,
    val senderPeerID: String,
    val senderNick: String?,
    val incomingPeer: String?,
    val incomingAddr: String?,
    val ttl: UByte,
    val packetVersion: UByte,
    val routeInfo: String?
)

/** Reports every packet that leaves over Bluetooth to the debug log. */
internal class BluetoothRelayLog {
    // Optional nickname resolver injected by higher layer (peerID -> nickname?)
    private var nicknameResolver: ((String) -> String?)? = null

    fun setNicknameResolver(resolver: (String) -> String?) {
        nicknameResolver = resolver
    }

    fun nicknameOf(peerID: String): String? = nicknameResolver?.invoke(peerID)

    /**
     * Debug logging helper - can be easily removed/disabled for production
     */
    fun logPacketRelay(
        typeName: String,
        senderPeerID: String,
        senderNick: String?,
        incomingPeer: String?,
        incomingAddr: String?,
        toPeer: String?,
        toDeviceAddress: String,
        ttl: UByte,
        packetVersion: UByte = 1u,
        routeInfo: String? = null
    ) {
        try {
            val manager = DebugSettingsManager.getInstance()
            val verbose = manager.verboseLoggingEnabled.value
            val toNick = if (verbose) toPeer?.let { nicknameResolver?.invoke(it) } else null
            // Always log outgoing for the actual transmission target
            manager.logOutgoing(
                packetType = typeName,
                toPeerID = toPeer,
                toNickname = toNick,
                toDeviceAddress = toDeviceAddress,
                previousHopPeerID = incomingPeer,
                packetVersion = packetVersion,
                routeInfo = routeInfo
            )
            // Keep the verbose relay message for human readability
            if (verbose) {
                val fromNick = incomingPeer?.let { nicknameResolver?.invoke(it) }
                manager.logPacketRelayDetailed(
                    packetType = typeName,
                    senderPeerID = senderPeerID,
                    senderNickname = senderNick,
                    fromPeerID = incomingPeer,
                    fromNickname = fromNick,
                    fromDeviceAddress = incomingAddr,
                    toPeerID = toPeer,
                    toNickname = toNick,
                    toDeviceAddress = toDeviceAddress,
                    ttl = ttl,
                    isRelay = true,
                    packetVersion = packetVersion,
                    routeInfo = routeInfo
                )
            }
        } catch (_: Exception) { 
            // Silently ignore debug logging failures
        }
    }
}
