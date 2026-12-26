package com.bitchat.android.features.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class H264NalUnitsTest {
    private val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1E)
    private val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x38, 0x80.toByte())
    private val idr = byteArrayOf(0x65, 0x11, 0x22, 0x33)
    private val filler = byteArrayOf(0x0C, 0xFF.toByte(), 0xFF.toByte(), 0x80.toByte())

    @Test
    fun splitsMixedStartCodes() {
        val data = byteArrayOf(0, 0, 0, 1) + sps + byteArrayOf(0, 0, 1) + pps + byteArrayOf(0, 0, 0, 1) + idr
        val nals = H264NalUnits.split(data)
        assertEquals(3, nals.size)
        assertArrayEquals(idr, nals[2])
        assertEquals(H264NalUnits.TYPE_IDR, H264NalUnits.type(nals[2]))
    }

    @Test
    fun liftsParameterSetsAndStripsThemForMuxing() {
        val keyframe = H264NalUnits.join(listOf(sps, pps, idr))
        val (csd0, csd1) = H264NalUnits.parameterSets(keyframe)!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + sps, csd0)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + pps, csd1)
        assertArrayEquals(H264NalUnits.join(listOf(idr)), H264NalUnits.withoutParameterSets(keyframe))
        assertNull(H264NalUnits.parameterSets(H264NalUnits.join(listOf(idr))))
    }

    @Test
    fun dropsFillerOnly() {
        val unit = H264NalUnits.join(listOf(idr, filler))
        assertArrayEquals(H264NalUnits.join(listOf(idr)), H264NalUnits.withoutFiller(unit))
        val clean = H264NalUnits.join(listOf(idr))
        assertArrayEquals(clean, H264NalUnits.withoutFiller(clean))
    }

    private fun hevcNal(type: Int, temporalId: Int, vararg body: Int): ByteArray =
        byteArrayOf((type shl 1).toByte(), (temporalId + 1).toByte()) + body.map { it.toByte() }

    @Test
    fun hevcKeyframeYieldsOneBufferWithAllThreeParameterSets() {
        val vps = hevcNal(32, 0, 1, 2)
        val sps = hevcNal(33, 0, 3, 4)
        val pps = hevcNal(34, 0, 5)
        val idr = hevcNal(19, 0, 9, 9, 9)
        val keyframe = H264NalUnits.join(listOf(vps, sps, pps, idr))
        val csd = LiveVideoBitstream.parameterSets(LiveVideoCodec.HEVC_ANNEX_B, keyframe)!!
        assertEquals(1, csd.size)
        assertArrayEquals(H264NalUnits.join(listOf(vps, sps, pps)), csd[0])
        assertArrayEquals(
            H264NalUnits.join(listOf(idr)),
            LiveVideoBitstream.withoutParameterSets(LiveVideoCodec.HEVC_ANNEX_B, keyframe)
        )
        assertNull(LiveVideoBitstream.parameterSets(LiveVideoCodec.HEVC_ANNEX_B, H264NalUnits.join(listOf(idr))))
    }

    @Test
    fun h264KeyframeYieldsSpsAndPpsBuffers() {
        val sps = byteArrayOf(0x67, 1, 2)
        val pps = byteArrayOf(0x68, 3)
        val idr = byteArrayOf(0x65, 4, 5)
        val csd = LiveVideoBitstream.parameterSets(LiveVideoCodec.H264_ANNEX_B, H264NalUnits.join(listOf(sps, pps, idr)))!!
        assertEquals(2, csd.size)
        assertArrayEquals(H264NalUnits.join(listOf(sps)), csd[0])
        assertArrayEquals(H264NalUnits.join(listOf(pps)), csd[1])
    }

    @Test
    fun pictureNothingIsPredictedFromIsRecognizedInBothCodecs() {
        // H.264: nal_ref_idc (bits 5-6 of the first byte) is 0 for a slice nothing refers to.
        val referenced = H264NalUnits.join(listOf(byteArrayOf(0x41, 1, 2)))
        val unreferenced = H264NalUnits.join(listOf(byteArrayOf(0x01, 1, 2)))
        assertEquals(false, LiveVideoBitstream.isDiscardable(LiveVideoCodec.H264_ANNEX_B, referenced))
        assertEquals(true, LiveVideoBitstream.isDiscardable(LiveVideoCodec.H264_ANNEX_B, unreferenced))
        // HEVC: the upper of two temporal layers.
        val base = H264NalUnits.join(listOf(hevcNal(1, 0, 7)))
        val upper = H264NalUnits.join(listOf(hevcNal(1, 1, 7)))
        assertEquals(false, LiveVideoBitstream.isDiscardable(LiveVideoCodec.HEVC_ANNEX_B, base))
        assertEquals(true, LiveVideoBitstream.isDiscardable(LiveVideoCodec.HEVC_ANNEX_B, upper))
        // Parameter sets alone are not a picture.
        assertEquals(false, LiveVideoBitstream.isDiscardable(LiveVideoCodec.HEVC_ANNEX_B, H264NalUnits.join(listOf(hevcNal(34, 1, 1)))))
    }

    @Test
    fun hevcFillerIsDropped() {
        val slice = hevcNal(1, 0, 7, 7)
        val filler = hevcNal(38, 0, 0xFF, 0xFF)
        assertArrayEquals(
            H264NalUnits.join(listOf(slice)),
            LiveVideoBitstream.withoutFiller(LiveVideoCodec.HEVC_ANNEX_B, H264NalUnits.join(listOf(slice, filler)))
        )
    }
}
