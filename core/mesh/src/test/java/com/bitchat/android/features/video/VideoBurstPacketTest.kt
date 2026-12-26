package com.bitchat.android.features.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoBurstPacketTest {
    private val streamID = ByteArray(8) { (it + 1).toByte() }
    private val config = LiveVideoConfig(
        LiveVideoCodec.H264_ANNEX_B,
        width = 144,
        height = 192,
        fps = 8,
        bitrateKbps = 24,
        audioCodec = LiveVideoAudioCodec.OPUS_16K_MONO,
        repairWindowMs = 800
    )

    private fun hex(value: String): ByteArray =
        value.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun everyKindRoundTrips() {
        val entries = listOf(
            LiveVideoEntry(LiveVideoTrack.VIDEO, true, 7, 1_000, 0, 2, ByteArray(40) { 1 }),
            LiveVideoEntry(LiveVideoTrack.AUDIO, false, 9, 1_064, 0, 1, byteArrayOf(5, 6, 7)),
            LiveVideoEntry(LiveVideoTrack.VIDEO, false, 8, 1_125, 0, 1, byteArrayOf(8), discardable = true, referenceBack = 1),
            LiveVideoEntry(LiveVideoTrack.VIDEO, false, 9, 1_250, 0, 1, byteArrayOf(9), referenceBack = 2)
        )
        val kinds = listOf(
            VideoBurstPacket.Kind.Start(config),
            VideoBurstPacket.Kind.Data(3, 1, VideoBurstPacket.encodeEntries(entries)),
            VideoBurstPacket.Kind.Parity(3, 0, 4, 2, ByteArray(60) { it.toByte() }),
            VideoBurstPacket.Kind.End(12_345, 99, 190, 777),
            VideoBurstPacket.Kind.Canceled,
            VideoBurstPacket.Kind.Feedback(needsKeyframe = true, queueDelayMs = 420, received = 37, expected = 40),
            VideoBurstPacket.Kind.Start(config.copy(videoCodec = LiveVideoCodec.HEVC_ANNEX_B))
        )
        kinds.forEachIndexed { sequence, kind ->
            val packet = VideoBurstPacket.create(streamID, sequence, kind)!!
            val decoded = VideoBurstPacket.decode(packet.encode())
            assertNotNull(decoded)
            assertArrayEquals(streamID, decoded!!.streamID)
            assertEquals(sequence, decoded.sequence)
            assertEquals(kind, decoded.kind)
        }
        val region = (kinds[1] as VideoBurstPacket.Kind.Data).entriesRegion
        assertEquals(entries, LiveVideoEntry.decodeAll(region))
    }

    @Test
    fun goldenVectorsMatchSpecification() {
        // START: version 1, H.264, 144x192, 8 fps, 24 kbit/s, Opus, repair window 800 ms.
        assertArrayEquals(
            hex("0102030405060708 0000 01 01 01 0090 00C0 08 0018 02 0320"),
            VideoBurstPacket.create(streamID, 0, VideoBurstPacket.Kind.Start(config))!!.encode()
        )
        // START for an HEVC stream with AAC sound and a 480 ms repair window.
        assertArrayEquals(
            hex("0102030405060708 0000 01 01 02 01E0 0280 1E 0168 01 01E0"),
            VideoBurstPacket.create(
                streamID,
                0,
                VideoBurstPacket.Kind.Start(
                    LiveVideoConfig(LiveVideoCodec.HEVC_ANNEX_B, 480, 640, 30, 360, LiveVideoAudioCodec.AAC_LC_16K_MONO, 480)
                )
            )!!.encode()
        )
        // DATA with a picture predicted from the one before it (flags 0x10: referenceBack 1) ...
        assertArrayEquals(
            hex("0102030405060708 0007 00 0002 01 10 0002 0000007D 00 01 0002 CAFE"),
            VideoBurstPacket.create(
                streamID,
                7,
                VideoBurstPacket.Kind.Data(
                    2,
                    1,
                    VideoBurstPacket.encodeEntries(listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 2, 125, 0, 1, hex("CAFE"))))
                )
            )!!.encode()
        )
        // ... and one nothing is predicted from, two units after its reference (flags 0x28).
        assertArrayEquals(
            hex("0102030405060708 0008 00 0002 02 28 0003 000000FA 00 01 0001 7F"),
            VideoBurstPacket.create(
                streamID,
                8,
                VideoBurstPacket.Kind.Data(
                    2,
                    2,
                    VideoBurstPacket.encodeEntries(
                        listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 3, 250, 0, 1, hex("7F"), discardable = true, referenceBack = 2))
                    )
                )
            )!!.encode()
        )
        // FEEDBACK: keyframe needed, packets queue 420 ms, 37 of 40 arrived.
        assertArrayEquals(
            hex("0102030405060708 0004 05 01 01A4 0025 0028"),
            VideoBurstPacket.create(streamID, 4, VideoBurstPacket.Kind.Feedback(true, 420, 37, 40))!!.encode()
        )
        // An Opus audio unit: two packets, each behind its length.
        assertArrayEquals(hex("03 0A0B0C 02 0D0E"), LiveAudioFrames.pack(listOf(hex("0A0B0C"), hex("0D0E"))))
        val entry = LiveVideoEntry(LiveVideoTrack.VIDEO, true, 1, 64, 0, 1, hex("DEADBE"))
        assertArrayEquals(
            hex("0102030405060708 0005 00 0002 00 04 0001 00000040 00 01 0003 DEADBE"),
            VideoBurstPacket.create(
                streamID,
                5,
                VideoBurstPacket.Kind.Data(2, 0, VideoBurstPacket.encodeEntries(listOf(entry)))
            )!!.encode()
        )
        assertArrayEquals(
            hex("0102030405060708 0006 03 0002 00 01 01 0003 AABBCC"),
            VideoBurstPacket.create(
                streamID,
                6,
                VideoBurstPacket.Kind.Parity(2, 0, 1, 1, hex("AABBCC"))
            )!!.encode()
        )
        assertArrayEquals(
            hex("0102030405060708 002A 02 00000A80 0010 0029 002A"),
            VideoBurstPacket.create(streamID, 42, VideoBurstPacket.Kind.End(2_688, 16, 41, 42))!!.encode()
        )
        assertArrayEquals(
            hex("0102030405060708 0003 04"),
            VideoBurstPacket.create(streamID, 3, VideoBurstPacket.Kind.Canceled)!!.encode()
        )
    }

    @Test
    fun malformedPacketsAreRejected() {
        val start = VideoBurstPacket.create(streamID, 0, VideoBurstPacket.Kind.Start(config))!!.encode()
        assertNull(VideoBurstPacket.decode(start.copyOf(start.size - 1)))
        assertNull(VideoBurstPacket.decode(start + byteArrayOf(0)))
        assertNull(VideoBurstPacket.decode(start.copyOf().also { it[11] = 0x09 }))
        // Unknown video codec, unknown audio codec, repair window beyond its limit.
        assertNull(VideoBurstPacket.decode(start.copyOf().also { it[12] = 0x03 }))
        assertNull(VideoBurstPacket.decode(start.copyOf().also { it[20] = 0x03 }))
        assertNull(VideoBurstPacket.decode(start.copyOf().also { it[21] = 0x7F }))
        assertNull(VideoBurstPacket.decode(start.copyOf().also { it[10] = 0x07 }))
        assertNull(VideoBurstPacket.decode(ByteArray(VideoBurstPacket.MAX_PACKET_BYTES + 1)))

        val entry = LiveVideoEntry(LiveVideoTrack.AUDIO, false, 1, 0, 0, 1, byteArrayOf(1, 2))
        val data = VideoBurstPacket.create(
            streamID,
            1,
            VideoBurstPacket.Kind.Data(0, 0, VideoBurstPacket.encodeEntries(listOf(entry)))
        )!!.encode()
        // Truncated entry, the reserved flag bit, keyframe audio, and zero-length entries.
        assertNull(VideoBurstPacket.decode(data.copyOf(data.size - 1)))
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[14] = 0x81.toByte() }))
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[14] = 0x05 }))
        // Sound is never discardable and never names a reference.
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[14] = 0x09 }))
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[14] = 0x11 }))
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[24] = 0; it[23] = 0 }))
        // Fragment index beyond its count.
        assertNull(VideoBurstPacket.decode(data.copyOf().also { it[21] = 1 }))
    }

    @Test
    fun maximalPacketsStayWithinBudget() {
        val fullEntry = LiveVideoEntry(
            LiveVideoTrack.VIDEO,
            false,
            1,
            0,
            0,
            1,
            ByteArray(VideoBurstPacket.MAX_ENTRIES_REGION - LiveVideoEntry.HEADER_SIZE) { 7 }
        )
        val data = VideoBurstPacket.create(
            streamID,
            1,
            VideoBurstPacket.Kind.Data(0, 0, VideoBurstPacket.encodeEntries(listOf(fullEntry)))
        )!!.encode()
        val parity = VideoBurstPacket.create(
            streamID,
            2,
            VideoBurstPacket.Kind.Parity(0, 0, 1, 1, ByteArray(VideoBurstPacket.MAX_ENTRIES_REGION + 2))
        )!!.encode()
        assertTrue(data.size <= VideoBurstPacket.MAX_PACKET_BYTES)
        assertEquals(VideoBurstPacket.MAX_PACKET_BYTES, parity.size)
        assertNull(
            VideoBurstPacket.create(
                streamID,
                2,
                VideoBurstPacket.Kind.Parity(0, 0, 1, 1, ByteArray(VideoBurstPacket.MAX_ENTRIES_REGION + 3))
            )
        )
    }

    @Test
    fun pictureFlagsMustBeConsistent() {
        fun region(flags: Int) = hex("%02X 0001 00000040 00 01 0001 AA".format(flags))
        // A keyframe names no reference and is never discardable.
        assertNotNull(LiveVideoEntry.decodeAll(region(0x04)))
        assertNull(LiveVideoEntry.decodeAll(region(0x14)))
        assertNull(LiveVideoEntry.decodeAll(region(0x0C)))
        // Any other picture names one, 1 to 7 units back.
        assertNull(LiveVideoEntry.decodeAll(region(0x00)))
        assertNull(LiveVideoEntry.decodeAll(region(0x08)))
        assertEquals(7, LiveVideoEntry.decodeAll(region(0x70))!!.single().referenceBack)
        assertTrue(LiveVideoEntry.decodeAll(region(0x18))!!.single().discardable)
    }

    @Test
    fun feedbackMustBeWellFormed() {
        val feedback = VideoBurstPacket.create(streamID, 4, VideoBurstPacket.Kind.Feedback(false, 0, 10, 10))!!.encode()
        assertTrue(VideoBurstPacket.isFeedback(feedback))
        assertEquals(VideoBurstPacket.PRIORITY_CONTROL, VideoBurstPacket.priorityOf(feedback))
        assertNull(VideoBurstPacket.decode(feedback.copyOf(feedback.size - 1)))
        assertNull(VideoBurstPacket.decode(feedback + byteArrayOf(0)))
        // Unknown flag bits, and more packets received than expected.
        assertNull(VideoBurstPacket.decode(feedback.copyOf().also { it[11] = 0x02 }))
        assertNull(VideoBurstPacket.create(streamID, 4, VideoBurstPacket.Kind.Feedback(false, 0, 11, 10)))
        assertNull(VideoBurstPacket.create(streamID, 4, VideoBurstPacket.Kind.Feedback(false, 70_000, 1, 1)))
    }

    @Test
    fun startRejectsARepairWindowBeyondItsLimit() {
        assertNull(
            VideoBurstPacket.create(
                streamID,
                0,
                VideoBurstPacket.Kind.Start(config.copy(repairWindowMs = VideoBurstPacket.MAX_REPAIR_WINDOW_MS + 1))
            )
        )
    }

    @Test
    fun transportsRankParityBelowMediaBelowControl() {
        val entry = LiveVideoEntry(LiveVideoTrack.AUDIO, false, 1, 0, 0, 1, byteArrayOf(1, 2))
        val data = VideoBurstPacket.create(streamID, 1, VideoBurstPacket.Kind.Data(0, 0, VideoBurstPacket.encodeEntries(listOf(entry))))!!.encode()
        val parity = VideoBurstPacket.create(streamID, 2, VideoBurstPacket.Kind.Parity(0, 0, 1, 1, byteArrayOf(1, 2, 3)))!!.encode()
        val end = VideoBurstPacket.create(streamID, 3, VideoBurstPacket.Kind.End(1_000, 1, 1, 3))!!.encode()
        assertEquals(VideoBurstPacket.PRIORITY_MEDIA, VideoBurstPacket.priorityOf(data))
        assertEquals(VideoBurstPacket.PRIORITY_PARITY, VideoBurstPacket.priorityOf(parity))
        assertEquals(VideoBurstPacket.PRIORITY_CONTROL, VideoBurstPacket.priorityOf(end))
        assertEquals(false, VideoBurstPacket.isFeedback(data))
    }

    @Test
    fun opusUnitsUnpackToTheirPackets() {
        val packets = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4), byteArrayOf(5, 6))
        val unit = LiveAudioFrames.pack(packets)!!
        val unpacked = LiveAudioFrames.unpack(unit)!!
        assertEquals(3, unpacked.size)
        packets.forEachIndexed { index, packet -> assertArrayEquals(packet, unpacked[index]) }
        // A length that runs past the end, an empty packet, and too many packets.
        assertNull(LiveAudioFrames.unpack(byteArrayOf(3, 1, 2)))
        assertNull(LiveAudioFrames.unpack(byteArrayOf(0)))
        assertNull(LiveAudioFrames.pack(List(LiveAudioFrames.MAX_PACKETS_PER_UNIT + 1) { byteArrayOf(1) }))
        assertNull(LiveAudioFrames.pack(listOf(ByteArray(256))))
    }
}
