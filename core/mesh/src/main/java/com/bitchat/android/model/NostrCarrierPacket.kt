package com.bitchat.android.model

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Wire payload for `MessageType.NOSTR_CARRIER` (`0x28`): a complete, locally signed Nostr event
 * ferried over the mesh between a mesh-only peer and an internet gateway or bridge peer.
 *
 * Matches iOS `NostrCarrierPacket` byte-for-byte:
 * - TLV encoding with 1-byte type + 2-byte unsigned big-endian length.
 * - Unknown TLV types are skipped for forward compatibility.
 * - Duplicate known TLV types, truncated frames, trailing bytes, or unknown directions fail closed.
 *
 * Kept free of `com.bitchat.android.nostr` imports so Wear OS can share the `model` package cleanly.
 */
class NostrCarrierPacket private constructor(
    val direction: Direction,
    val geohash: String,
    val eventJson: ByteArray
) {
    enum class Direction(val value: Int) {
        /** Mesh-only peer -> gateway peer (directed): publish a geohash channel event to relays. */
        TO_GATEWAY(0x01),

        /** Gateway peer -> mesh (broadcast): rebroadcast an inbound relay event onto the mesh. */
        FROM_GATEWAY(0x02),

        /** Mesh-only peer -> bridge peer (directed): publish a bridge rendezvous event to relays. */
        TO_BRIDGE(0x03),

        /** Bridge peer -> mesh (broadcast): rebroadcast a remote rendezvous event onto the mesh. */
        FROM_BRIDGE(0x04);

        val isDirected: Boolean
            get() = this == TO_GATEWAY || this == TO_BRIDGE

        val isBridge: Boolean
            get() = this == TO_BRIDGE || this == FROM_BRIDGE

        companion object {
            fun fromValue(value: Int): Direction? = entries.firstOrNull { it.value == value }
        }
    }

    /**
     * Validates that [geohash] matches the wire contract: 1..12 lowercase base32 characters, and
     * exact precision-6 for bridge directions (`TO_BRIDGE` / `FROM_BRIDGE`).
     */
    fun hasValidGeohash(): Boolean {
        if (geohash.length !in 1..MAX_GEOHASH_LENGTH) return false
        if (direction.isBridge && geohash.length != BRIDGE_CELL_PRECISION) return false
        return geohash.all { it in GEOHASH_ALPHABET }
    }

    fun encode(): ByteArray {
        val geohashBytes = geohash.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(eventJson.size + geohashBytes.size + 12)
        appendTlv(out, TLV_DIRECTION, byteArrayOf(direction.value.toByte()))
        appendTlv(out, TLV_GEOHASH, geohashBytes)
        appendTlv(out, TLV_EVENT_JSON, eventJson)
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is NostrCarrierPacket &&
                direction == other.direction &&
                geohash == other.geohash &&
                eventJson.contentEquals(other.eventJson)
            )

    override fun hashCode(): Int {
        var result = direction.hashCode()
        result = 31 * result + geohash.hashCode()
        result = 31 * result + eventJson.contentHashCode()
        return result
    }

    override fun toString(): String =
        "NostrCarrierPacket(direction=$direction, geohash='$geohash', eventJsonBytes=${eventJson.size})"

    companion object {
        const val MAX_EVENT_JSON_BYTES = 16 * 1024
        const val MAX_GEOHASH_LENGTH = 12
        private const val BRIDGE_CELL_PRECISION = 6
        private const val GEOHASH_ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

        private const val TLV_DIRECTION = 0x01
        private const val TLV_GEOHASH = 0x02
        private const val TLV_EVENT_JSON = 0x03

        fun create(
            direction: Direction,
            geohash: String,
            eventJson: ByteArray
        ): NostrCarrierPacket? {
            val geohashBytes = geohash.toByteArray(Charsets.UTF_8)
            if (geohashBytes.isEmpty() || geohashBytes.size > MAX_GEOHASH_LENGTH) return null
            if (eventJson.isEmpty() || eventJson.size > MAX_EVENT_JSON_BYTES) return null
            return NostrCarrierPacket(direction, geohash, eventJson.copyOf())
        }

        fun decode(data: ByteArray): NostrCarrierPacket? {
            var offset = 0
            var direction: Direction? = null
            var geohash: String? = null
            var eventJson: ByteArray? = null

            while (offset + 3 <= data.size) {
                val type = data[offset].toInt() and 0xFF
                val length = ((data[offset + 1].toInt() and 0xFF) shl 8) or
                    (data[offset + 2].toInt() and 0xFF)
                offset += 3
                if (length < 0 || offset + length > data.size) return null
                val value = data.copyOfRange(offset, offset + length)
                offset += length

                when (type) {
                    TLV_DIRECTION -> {
                        if (direction != null || value.size != 1) return null
                        direction = Direction.fromValue(value[0].toInt() and 0xFF) ?: return null
                    }
                    TLV_GEOHASH -> {
                        if (geohash != null) return null
                        geohash = decodeStrictUtf8(value) ?: return null
                    }
                    TLV_EVENT_JSON -> {
                        if (eventJson != null) return null
                        eventJson = value
                    }
                    else -> {
                        // Unknown TLV type: skip for forward compatibility.
                    }
                }
            }

            if (offset != data.size) return null
            return create(
                direction = direction ?: return null,
                geohash = geohash ?: return null,
                eventJson = eventJson ?: return null
            )
        }

        private fun appendTlv(out: ByteArrayOutputStream, type: Int, value: ByteArray) {
            out.write(type and 0xFF)
            out.write((value.size ushr 8) and 0xFF)
            out.write(value.size and 0xFF)
            out.write(value)
        }

        private fun decodeStrictUtf8(bytes: ByteArray): String? = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
    }
}
