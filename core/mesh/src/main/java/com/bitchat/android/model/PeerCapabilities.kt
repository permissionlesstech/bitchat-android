package com.bitchat.android.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Feature bits advertised in IdentityAnnouncement TLV 0x05.
 *
 * The wire representation matches iOS: a minimal little-endian bitfield that
 * always contains at least one byte. Unknown bits in the low 64 bits are kept
 * so a decode/re-encode cycle does not erase capabilities added by newer
 * clients.
 */
@Parcelize
data class PeerCapabilities(val rawValue: Long) : Parcelable {
    fun contains(capability: PeerCapabilities): Boolean =
        (rawValue and capability.rawValue) == capability.rawValue

    /** Merges dynamic runtime capability bits ([DYNAMIC_RUNTIME_MASK]) from [other] into this set. */
    fun withDynamicRuntimeFrom(other: PeerCapabilities?): PeerCapabilities {
        val dynamicBits = (other?.rawValue ?: 0L) and DYNAMIC_RUNTIME_MASK.rawValue
        return if (dynamicBits == 0L) this else PeerCapabilities(rawValue or dynamicBits)
    }

    /** Replaces dynamic runtime capability bits ([DYNAMIC_RUNTIME_MASK]) with those from [other]. */
    fun replacingDynamicRuntimeFrom(other: PeerCapabilities?): PeerCapabilities {
        val staticBits = rawValue and DYNAMIC_RUNTIME_MASK.rawValue.inv()
        val dynamicBits = (other?.rawValue ?: 0L) and DYNAMIC_RUNTIME_MASK.rawValue
        return PeerCapabilities(staticBits or dynamicBits)
    }

    fun encoded(): ByteArray {
        var remaining = rawValue
        val bytes = mutableListOf<Byte>()
        do {
            bytes += remaining.toByte()
            remaining = remaining ushr 8
        } while (remaining != 0L)
        return bytes.toByteArray()
    }

    companion object {
        val NONE = PeerCapabilities(0)

        val PREKEYS = PeerCapabilities(1L shl 0)
        val WIFI_BULK = PeerCapabilities(1L shl 1)
        val GATEWAY = PeerCapabilities(1L shl 2)
        val GROUPS = PeerCapabilities(1L shl 3)
        val BOARD = PeerCapabilities(1L shl 4)
        val VOUCH = PeerCapabilities(1L shl 5)
        val MESH_DIAGNOSTICS = PeerCapabilities(1L shl 6)
        val BRIDGE = PeerCapabilities(1L shl 7)

        /** Noise-encrypted private BitchatFilePacket using payload type 0x20. */
        val PRIVATE_MEDIA = PeerCapabilities(1L shl 8)

        val PRIVATE_MEDIA_RECEIPTS = PeerCapabilities(1L shl 9)

        /** Reserved by iOS; decode it but do not advertise or act on it. */
        val NON_DESTRUCTIVE_NOISE_REPLACEMENT = PeerCapabilities(1L shl 10)

        /**
         * Speaks the Cashu nearby payment messages including the direct `SELECT`
         * (docs/cashu-nearby.md). Bits 20–22 were used by unreleased test builds; do not reassign them.
         */
        val CASHU_NEARBY = PeerCapabilities(1L shl 23)

        /** Capabilities implemented by the shared mesh code, all that the watch app has. */
        val SHARED_SUPPORTED = PeerCapabilities(PRIVATE_MEDIA.rawValue or GROUPS.rawValue)

        /** Capabilities implemented by the phone app. */
        val LOCAL_SUPPORTED = PeerCapabilities(SHARED_SUPPORTED.rawValue or CASHU_NEARBY.rawValue)

        /**
         * Dynamic runtime capabilities that a user can toggle on or off while a Noise session
         * remains established. Static capabilities are proven once per Noise generation via
         * `PEER_STATE` (`0x21`), whereas these bits may also be updated by verified `ANNOUNCE`s.
         */
        val DYNAMIC_RUNTIME_MASK = PeerCapabilities(GATEWAY.rawValue or BRIDGE.rawValue)

        /**
         * Decode the low 64 bits and ignore any future extension bytes, which
         * is the same forward-compatible behavior used by iOS.
         */
        fun decode(data: ByteArray): PeerCapabilities {
            var rawValue = 0L
            data.take(8).forEachIndexed { index, byte ->
                rawValue = rawValue or ((byte.toLong() and 0xFF) shl (8 * index))
            }
            return PeerCapabilities(rawValue)
        }
    }
}

/** An announcement TLV not understood by this build, retained verbatim. */
@Parcelize
class UnknownAnnouncementTLV(
    val type: Int,
    val value: ByteArray
) : Parcelable {
    init {
        require(type in 0..0xFF) { "TLV type must fit in one byte" }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is UnknownAnnouncementTLV && type == other.type && value.contentEquals(other.value))

    override fun hashCode(): Int = 31 * type + value.contentHashCode()
}
