package com.bitchat.android.features.voice

import com.bitchat.android.util.toHexString
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/** iOS-compatible codec identifier carried by a live push-to-talk START packet. */
enum class VoiceBurstCodec(val value: UByte) {
    AAC_LC_16K_MONO(0x01u);

    companion object {
        fun fromValue(value: UByte): VoiceBurstCodec? = entries.firstOrNull { it.value == value }
    }
}

/**
 * One live push-to-talk packet.
 *
 * Wire format (shared with iOS):
 * `[burstID: 8][seq: UInt16 BE][flags: UInt8][groupID?: 16][payload...]`.
 * When flags bit `0x80` (`FLAG_GROUP_SCOPED`) is set, a 16-byte `groupID`
 * immediately follows `flags` before `payload`.
 */
class VoiceBurstPacket private constructor(
    val burstID: ByteArray,
    val sequence: Int,
    val kind: Kind,
    val groupID: ByteArray? = null
) {
    sealed interface Kind {
        data class Start(val codec: VoiceBurstCodec) : Kind
        class Frames(val frames: List<ByteArray>) : Kind {
            override fun equals(other: Any?): Boolean =
                other is Frames && frames.size == other.frames.size &&
                    frames.indices.all { frames[it].contentEquals(other.frames[it]) }

            override fun hashCode(): Int = frames.fold(1) { acc, frame -> 31 * acc + frame.contentHashCode() }
        }
        data class End(val totalDataPackets: Int, val durationMs: Long) : Kind
        data object Canceled : Kind
    }

    fun encode(): ByteArray {
        val output = ByteArrayOutputStream(HEADER_SIZE + (groupID?.size ?: 0) + 16)
        output.write(burstID)
        output.write((sequence ushr 8) and 0xFF)
        output.write(sequence and 0xFF)
        val groupFlag = if (groupID != null) FLAG_GROUP_SCOPED else 0
        when (val packetKind = kind) {
            is Kind.Start -> {
                output.write(FLAG_START or groupFlag)
                if (groupID != null) output.write(groupID)
                output.write(packetKind.codec.value.toInt())
            }
            is Kind.Frames -> {
                output.write(groupFlag)
                if (groupID != null) output.write(groupID)
                packetKind.frames.forEach { frame ->
                    output.write((frame.size ushr 8) and 0xFF)
                    output.write(frame.size and 0xFF)
                    output.write(frame)
                }
            }
            is Kind.End -> {
                output.write(FLAG_END or groupFlag)
                if (groupID != null) output.write(groupID)
                output.write((packetKind.totalDataPackets ushr 8) and 0xFF)
                output.write(packetKind.totalDataPackets and 0xFF)
                output.write(((packetKind.durationMs ushr 24) and 0xFF).toInt())
                output.write(((packetKind.durationMs ushr 16) and 0xFF).toInt())
                output.write(((packetKind.durationMs ushr 8) and 0xFF).toInt())
                output.write((packetKind.durationMs and 0xFF).toInt())
            }
            Kind.Canceled -> {
                output.write(FLAG_CANCELED or groupFlag)
                if (groupID != null) output.write(groupID)
            }
        }
        return output.toByteArray()
    }

    companion object {
        const val BURST_ID_SIZE = 8
        const val GROUP_ID_SIZE = 16
        const val HEADER_SIZE = BURST_ID_SIZE + 2 + 1
        const val MAX_FRAMES_PER_PACKET = 8
        /** Matches iOS `ADTSFramer.maxAACFramePayloadBytes` (13-bit ADTS frame limit: 8191 - 7). */
        const val MAX_FRAME_BYTES = 8_184
        const val MAX_CONTENT_BYTES = 210
        private const val FLAG_START = 0x01
        private const val FLAG_END = 0x02
        private const val FLAG_CANCELED = 0x04
        private const val FLAG_GROUP_SCOPED = 0x80
        private const val FLAG_KIND_MASK = 0x7F
        private val random = SecureRandom()

        fun create(
            burstID: ByteArray,
            sequence: Int,
            kind: Kind,
            groupID: ByteArray? = null
        ): VoiceBurstPacket? {
            if (burstID.size != BURST_ID_SIZE || sequence !in 0..0xFFFF) return null
            if (groupID != null && groupID.size != GROUP_ID_SIZE) return null
            when (kind) {
                is Kind.Frames -> if (
                    kind.frames.isEmpty() ||
                    kind.frames.size > MAX_FRAMES_PER_PACKET ||
                    kind.frames.any { it.isEmpty() || it.size > MAX_FRAME_BYTES }
                ) return null
                is Kind.End -> if (
                    kind.totalDataPackets !in 0..0xFFFF ||
                    kind.durationMs !in 0..0xFFFF_FFFFL
                ) return null
                else -> Unit
            }
            return VoiceBurstPacket(burstID.copyOf(), sequence, kind, groupID?.copyOf())
        }

        fun decode(data: ByteArray): VoiceBurstPacket? {
            if (data.size < HEADER_SIZE) return null
            val burstID = data.copyOfRange(0, BURST_ID_SIZE)
            val sequence = ((data[BURST_ID_SIZE].toInt() and 0xFF) shl 8) or
                (data[BURST_ID_SIZE + 1].toInt() and 0xFF)
            val flags = data[BURST_ID_SIZE + 2].toInt() and 0xFF
            val isGroupScoped = (flags and FLAG_GROUP_SCOPED) != 0
            val kindFlags = flags and FLAG_KIND_MASK

            val groupID: ByteArray?
            val offset: Int
            if (isGroupScoped) {
                val groupEnd = HEADER_SIZE + GROUP_ID_SIZE
                if (data.size < groupEnd) return null
                groupID = data.copyOfRange(HEADER_SIZE, groupEnd)
                offset = groupEnd
            } else {
                groupID = null
                offset = HEADER_SIZE
            }

            val payloadLen = data.size - offset
            val kind: Kind = when (kindFlags) {
                FLAG_START -> {
                    if (payloadLen != 1) return null
                    val codec = VoiceBurstCodec.fromValue(data[offset].toUByte()) ?: return null
                    Kind.Start(codec)
                }
                FLAG_END -> {
                    if (payloadLen != 6) return null
                    val total = ((data[offset].toInt() and 0xFF) shl 8) or
                        (data[offset + 1].toInt() and 0xFF)
                    var duration = 0L
                    repeat(4) { index ->
                        duration = (duration shl 8) or (data[offset + 2 + index].toLong() and 0xFF)
                    }
                    Kind.End(total, duration)
                }
                FLAG_CANCELED -> {
                    if (payloadLen != 0) return null
                    Kind.Canceled
                }
                0 -> {
                    val frames = mutableListOf<ByteArray>()
                    var cursor = offset
                    while (cursor < data.size) {
                        if (data.size - cursor < 2 || frames.size >= MAX_FRAMES_PER_PACKET) return null
                        val length = ((data[cursor].toInt() and 0xFF) shl 8) or
                            (data[cursor + 1].toInt() and 0xFF)
                        cursor += 2
                        if (length <= 0 || length > MAX_FRAME_BYTES || data.size - cursor < length) {
                            return null
                        }
                        frames += data.copyOfRange(cursor, cursor + length)
                        cursor += length
                    }
                    if (frames.isEmpty()) return null
                    Kind.Frames(frames)
                }
                else -> return null
            }
            return create(burstID, sequence, kind, groupID)
        }

        fun makeBurstID(): ByteArray = ByteArray(BURST_ID_SIZE).also(random::nextBytes)

        fun burstIDHex(burstID: ByteArray): String =
            burstID.toHexString()
    }
}

/** Greedy packetizer constrained so one Noise-wrapped frame stays out of fragmentation. */
class VoiceBurstPacketizer(
    val burstID: ByteArray,
    private val budget: Int = VoiceBurstPacket.MAX_CONTENT_BYTES
) {
    private val pendingFrames = mutableListOf<ByteArray>()
    private var pendingSize = 0

    var nextSequence: Int = 1
        private set
    var dataPacketCount: Int = 0
        private set
    var droppedFrameCount: Int = 0
        private set

    fun add(frame: ByteArray): List<ByteArray> {
        val frameCost = 2 + frame.size
        if (VoiceBurstPacket.HEADER_SIZE + frameCost > budget) {
            droppedFrameCount++
            return emptyList()
        }
        val output = mutableListOf<ByteArray>()
        if (
            pendingFrames.isNotEmpty() &&
            (VoiceBurstPacket.HEADER_SIZE + pendingSize + frameCost > budget ||
                pendingFrames.size >= VoiceBurstPacket.MAX_FRAMES_PER_PACKET)
        ) {
            output += flush()
        }
        pendingFrames += frame.copyOf()
        pendingSize += frameCost
        return output
    }

    fun flush(): List<ByteArray> {
        if (pendingFrames.isEmpty()) return emptyList()
        val packet = VoiceBurstPacket.create(
            burstID,
            nextSequence,
            VoiceBurstPacket.Kind.Frames(pendingFrames.map(ByteArray::copyOf))
        ) ?: run {
            pendingFrames.clear()
            pendingSize = 0
            return emptyList()
        }
        pendingFrames.clear()
        pendingSize = 0
        nextSequence = (nextSequence + 1) and 0xFFFF
        dataPacketCount = (dataPacketCount + 1).coerceAtMost(0xFFFF)
        return listOf(packet.encode())
    }
}

/** Adds a seven-byte ADTS header to an ADTS-less AAC-LC/16 kHz/mono access unit. */
object AdtsFramer {
    fun frame(payload: ByteArray): ByteArray {
        val frameLength = payload.size + 7
        require(frameLength <= 0x1FFF) { "AAC frame is too large for ADTS" }
        return ByteArray(frameLength).also { output ->
            output[0] = 0xFF.toByte()
            output[1] = 0xF1.toByte()
            output[2] = 0x60.toByte() // AAC-LC, 16 kHz frequency index, mono channel config high bit
            output[3] = (0x40 or ((frameLength ushr 11) and 0x03)).toByte()
            output[4] = ((frameLength ushr 3) and 0xFF).toByte()
            output[5] = (((frameLength and 0x07) shl 5) or 0x1F).toByte()
            output[6] = 0xFC.toByte()
            payload.copyInto(output, destinationOffset = 7)
        }
    }
}
