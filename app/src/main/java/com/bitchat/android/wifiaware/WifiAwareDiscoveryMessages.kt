package com.bitchat.android.wifiaware

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The messages two peers exchange over Aware discovery to agree on a data path. */
internal object WifiAwareDiscoveryMessages {
    private const val ROLE_REVERSAL_PREFIX = "ROLE_SERVER:"

    fun nextMessageId(): Int = (System.nanoTime() and 0x7fffffff).toInt()

    /** Tells a subscriber where to connect: the port as a big-endian int, then our peer ID. */
    fun serverReady(port: Int, myPeerID: String): ByteArray {
        val peerIdBytes = myPeerID.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(Int.SIZE_BYTES + peerIdBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(port)
            .put(peerIdBytes)
            .array()
    }

    /** Null if [payload] names no port a server can listen on. */
    fun serverReadyPort(payload: ByteArray): Int? {
        if (payload.size < Int.SIZE_BYTES) return null
        return ByteBuffer.wrap(payload, 0, Int.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN).int
            .takeIf { it in 1..65535 }
    }

    /** Null for peers that send only their port. */
    fun serverReadyPeerId(payload: ByteArray): String? {
        if (payload.size <= Int.SIZE_BYTES) return null
        val peerId = try {
            String(payload.copyOfRange(Int.SIZE_BYTES, payload.size), Charsets.UTF_8).trim()
        } catch (_: Exception) {
            return null
        }
        return peerId.takeIf { id ->
            id.length == 16 && id.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' }
        }?.lowercase()
    }

    /** Asks a publisher to connect to us instead. */
    fun roleReversal(myPeerID: String): ByteArray = "$ROLE_REVERSAL_PREFIX$myPeerID".toByteArray()

    /** Who asks for a role reversal, or null if [message] is something else. */
    fun roleReversalRequester(message: String): String? =
        if (message.startsWith(ROLE_REVERSAL_PREFIX)) message.removePrefix(ROLE_REVERSAL_PREFIX) else null
}
