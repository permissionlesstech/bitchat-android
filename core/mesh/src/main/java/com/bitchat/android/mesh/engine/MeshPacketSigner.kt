package com.bitchat.android.mesh.engine

import android.util.Log
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.meshgraph.RoutePlanner
import com.bitchat.android.util.toHexString

/** Attaches a source route to addressed packets and signs them with this peer's Ed25519 key. */
internal class MeshPacketSigner(
    private val myPeerID: String,
    private val encryptionService: EncryptionService
) {
    /** Best effort: a packet that cannot be routed or signed is returned without. */
    fun sign(packet: BitchatPacket): BitchatPacket {
        return try {
            val routed = withRoute(packet)
            val signingBytes = routed.toBinaryDataForSigning()
            if (signingBytes == null) {
                Log.w(TAG, "Failed to encode packet type ${packet.type} for signing, sending unsigned")
                return routed
            }
            val signature = encryptionService.signData(signingBytes)
            if (signature == null) {
                Log.w(TAG, "Failed to sign packet type ${packet.type}, sending unsigned")
                return routed
            }
            routed.copy(signature = signature)
        } catch (e: Exception) {
            Log.w(TAG, "Error signing packet type ${packet.type}: ${e.message}, sending unsigned")
            packet
        }
    }

    /** Null rather than an unsigned packet, which private media must never fall back to. */
    fun signOrNull(packet: BitchatPacket): BitchatPacket? {
        val routed = withRoute(packet)
        val signingBytes = routed.toBinaryDataForSigning() ?: return null
        val signature = encryptionService.signData(signingBytes) ?: return null
        return routed.copy(signature = signature)
    }

    private fun withRoute(packet: BitchatPacket): BitchatPacket {
        return try {
            val recipient = packet.recipientID
            if (recipient == null || recipient.contentEquals(SpecialRecipients.BROADCAST)) return packet
            val path = RoutePlanner.shortestPath(myPeerID, recipient.toHexString())
            if (path == null || path.size < 3) return packet.copy(route = null)
            packet.copy(
                route = path.subList(1, path.size - 1).map(MeshPacketUtils::hexStringToByteArray),
                version = 2u
            )
        } catch (_: Exception) {
            packet
        }
    }

    private companion object {
        const val TAG = "MeshPacketSigner"
    }
}
