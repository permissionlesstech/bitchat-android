package com.bitchat.android.mesh.bluetooth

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
    fun log(packet: BluetoothRelayLogContext, toPeer: String?, toDeviceAddress: String) {
        try {
            val manager = DebugSettingsManager.getInstance()
            val verbose = manager.verboseLoggingEnabled.value
            val toNick = if (verbose) toPeer?.let { nicknameResolver?.invoke(it) } else null
            // Always log outgoing for the actual transmission target
            manager.logOutgoing(
                packetType = packet.typeName,
                toPeerID = toPeer,
                toNickname = toNick,
                toDeviceAddress = toDeviceAddress,
                previousHopPeerID = packet.incomingPeer,
                packetVersion = packet.packetVersion,
                routeInfo = packet.routeInfo
            )
            // Keep the verbose relay message for human readability
            if (verbose) {
                val fromNick = packet.incomingPeer?.let { nicknameResolver?.invoke(it) }
                manager.logPacketRelayDetailed(
                    packetType = packet.typeName,
                    senderPeerID = packet.senderPeerID,
                    senderNickname = packet.senderNick,
                    fromPeerID = packet.incomingPeer,
                    fromNickname = fromNick,
                    fromDeviceAddress = packet.incomingAddr,
                    toPeerID = toPeer,
                    toNickname = toNick,
                    toDeviceAddress = toDeviceAddress,
                    ttl = packet.ttl,
                    isRelay = true,
                    packetVersion = packet.packetVersion,
                    routeInfo = packet.routeInfo
                )
            }
        } catch (_: Exception) { 
            // Silently ignore debug logging failures
        }
    }
}
