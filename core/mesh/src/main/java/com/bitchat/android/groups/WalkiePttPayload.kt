package com.bitchat.android.groups

import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString

/**
 * Walkie PTT v1 metadata carried in field `0x0E` inside an encrypted group message, 16 bytes on
 * the wire (`version(u8=1) || flags(u8) || burstID(8) || sequence(u16 BE) || durationMs(u32 BE)`).
 *
 * Only the author's Walkie PTT signature (field `0x0F`) makes this metadata count.
 */
data class WalkiePttPayload(
    val burstID: ByteArray,
    val flags: Int = FLAG_AUTOPLAY_PTT or FLAG_IS_FINAL,
    val sequence: Int = 0,
    val durationMs: Long = 0L
) {
    init {
        require(burstID.size == BURST_ID_LENGTH) {
            "Walkie PTT burstID must be $BURST_ID_LENGTH bytes"
        }
        require((flags and VALID_FLAGS_MASK.inv()) == 0) {
            "Walkie PTT flags contain reserved bits: $flags"
        }
        require(sequence in 0..MAX_UINT16) {
            "Walkie PTT sequence out of range: $sequence"
        }
        require(durationMs in 0L..MAX_UINT32) {
            "Walkie PTT durationMs out of range: $durationMs"
        }
    }

    /** 16 lowercase hex characters representing [burstID]. */
    val burstIDHex: String get() = burstID.hexEncodedString()

    val isAutoplayPtt: Boolean get() = (flags and FLAG_AUTOPLAY_PTT) != 0

    val isFinal: Boolean get() = (flags and FLAG_IS_FINAL) != 0

    fun encode(): ByteArray = ByteArray(WIRE_SIZE).apply {
        this[0] = VERSION.toByte()
        this[1] = flags.toByte()
        burstID.copyInto(this, destinationOffset = 2)
        this[10] = (sequence ushr 8).toByte()
        this[11] = sequence.toByte()
        this[12] = (durationMs ushr 24).toByte()
        this[13] = (durationMs ushr 16).toByte()
        this[14] = (durationMs ushr 8).toByte()
        this[15] = durationMs.toByte()
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is WalkiePttPayload &&
                burstID.contentEquals(other.burstID) &&
                flags == other.flags &&
                sequence == other.sequence &&
                durationMs == other.durationMs)

    override fun hashCode(): Int {
        var result = burstID.contentHashCode()
        result = 31 * result + flags
        result = 31 * result + sequence
        result = 31 * result + durationMs.hashCode()
        return result
    }

    companion object {
        const val WIRE_SIZE = 16
        const val VERSION = 1
        const val FLAG_AUTOPLAY_PTT = 0x01
        const val FLAG_IS_FINAL = 0x02
        const val VALID_FLAGS_MASK = FLAG_AUTOPLAY_PTT or FLAG_IS_FINAL
        const val BURST_ID_LENGTH = 8

        private const val MAX_UINT16 = 0xFFFF
        private const val MAX_UINT32 = 0xFFFF_FFFFL

        /** Null unless [data] is a valid 16-byte Walkie PTT v1 payload with no reserved flags. */
        fun decode(data: ByteArray): WalkiePttPayload? {
            if (data.size != WIRE_SIZE) return null
            val version = data[0].toInt() and 0xFF
            if (version != VERSION) return null
            val flags = data[1].toInt() and 0xFF
            if ((flags and VALID_FLAGS_MASK.inv()) != 0) return null
            val burstID = data.copyOfRange(2, 2 + BURST_ID_LENGTH)
            val sequence = ((data[10].toInt() and 0xFF) shl 8) or (data[11].toInt() and 0xFF)
            val durationMs = ((data[12].toLong() and 0xFFL) shl 24) or
                ((data[13].toLong() and 0xFFL) shl 16) or
                ((data[14].toLong() and 0xFFL) shl 8) or
                (data[15].toLong() and 0xFFL)
            return WalkiePttPayload(
                burstID = burstID,
                flags = flags,
                sequence = sequence,
                durationMs = durationMs
            )
        }

        /** Builds a payload from a 16-hex-character burst ID, clamping [durationMs] to u32 range. */
        fun fromBurstIdHex(
            burstIdHex: String,
            durationMs: Long = 0L,
            flags: Int = FLAG_AUTOPLAY_PTT or FLAG_IS_FINAL,
            sequence: Int = 0
        ): WalkiePttPayload? {
            if (burstIdHex.length != BURST_ID_LENGTH * 2) return null
            if (!burstIdHex.all { it.digitToIntOrNull(16) != null }) return null
            if ((flags and VALID_FLAGS_MASK.inv()) != 0) return null
            if (sequence !in 0..MAX_UINT16) return null
            val burstID = burstIdHex.dataFromHexString()?.takeIf { it.size == BURST_ID_LENGTH }
                ?: return null
            return WalkiePttPayload(
                burstID = burstID,
                flags = flags,
                sequence = sequence,
                durationMs = durationMs.coerceIn(0L, MAX_UINT32)
            )
        }
    }
}
