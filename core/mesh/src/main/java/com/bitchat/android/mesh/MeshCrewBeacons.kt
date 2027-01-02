package com.bitchat.android.mesh

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.hexEncodedString

/** A well-formed crew beacon from the mesh. Whose it is, only their crew can tell. */
class HeardCrewBeacon(
    val payload: ByteArray,
    /** The random ID one device uses for one crew and one hour. */
    val senderID: String,
    /** How many devices passed it on before us, 0 when we heard it directly. */
    val hops: Int,
    val heardAtMs: Long
)

/**
 * Receives `CREW_BEACON` packets from every mesh transport and decides whether they may be relayed.
 * See `docs/CREW_FIND_MY.md`.
 *
 * Anyone can send one and nobody but the crew can check it, so only its shape, age, reach and rate
 * are limited here.
 */
object MeshCrewBeacons {
    /** Heard by neighbours, and passed on at most this many times. */
    val ORIGIN_TTL: UByte = 2u

    /** `version(1) ‖ hourly public key(32) ‖ nonce(12) ‖ sealed(96 + 16)` */
    const val PAYLOAD_BYTES = 157
    const val VERSION: Byte = 1
    const val MAX_AGE_MS = 5 * 60_000L
    const val MAX_FUTURE_SKEW_MS = 2 * 60_000L

    /** Beacons from one sender ID closer together than this are dropped. */
    const val MIN_INTERVAL_MS = 5_000L
    const val MAX_PER_MINUTE = 120
    private const val MINUTE_MS = 60_000L
    private const val MAX_SENDERS = 1_024

    private val lastHeardMs = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_SENDERS
    }
    private val recentMs = ArrayDeque<Long>()

    /** An unsigned packet from us, now. Its echo from a neighbour is not taken for a new one. */
    fun createPacket(payload: ByteArray, senderID: ByteArray, nowMs: Long): BitchatPacket {
        synchronized(lastHeardMs) { lastHeardMs[senderID.hexEncodedString()] = nowMs }
        return BitchatPacket(
            type = MessageType.CREW_BEACON.value,
            senderID = senderID,
            timestamp = nowMs.toULong(),
            payload = payload,
            ttl = ORIGIN_TTL
        )
    }

    /** Checks a packet and hands it to private groups. Returns whether [packet] may be relayed. */
    fun receive(packet: BitchatPacket, nowMs: Long): Boolean {
        if (!isAcceptable(packet, nowMs)) return false
        val senderID = packet.senderID.hexEncodedString()
        if (!isWithinRate(senderID, nowMs)) return false
        MeshGroupTraffic.handler?.onCrewBeacon(
            HeardCrewBeacon(
                packet.payload.copyOf(),
                senderID,
                hops = (ORIGIN_TTL - packet.ttl).toInt(),
                heardAtMs = nowMs
            )
        )
        return true
    }

    internal fun isAcceptable(packet: BitchatPacket, nowMs: Long): Boolean {
        if (!BroadcastPacketPolicy.isBroadcast(packet) || packet.ttl > ORIGIN_TTL) return false
        if (packet.payload.size != PAYLOAD_BYTES || packet.payload[0] != VERSION) return false
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val sentAtMs = packet.timestamp.toLong()
        return sentAtMs <= nowMs + MAX_FUTURE_SKEW_MS && sentAtMs >= nowMs - MAX_AGE_MS
    }

    private fun isWithinRate(senderID: String, nowMs: Long): Boolean = synchronized(lastHeardMs) {
        val previousMs = lastHeardMs[senderID]
        if (previousMs != null && nowMs - previousMs in 0 until MIN_INTERVAL_MS) return false
        // Also drops what a clock set back has left in the future.
        while (recentMs.isNotEmpty() && nowMs - recentMs.first() !in 0 until MINUTE_MS) recentMs.removeFirst()
        if (recentMs.size >= MAX_PER_MINUTE) return false
        recentMs.addLast(nowMs)
        lastHeardMs[senderID] = nowMs
        true
    }

    internal fun reset() = synchronized(lastHeardMs) {
        lastHeardMs.clear()
        recentMs.clear()
    }
}
