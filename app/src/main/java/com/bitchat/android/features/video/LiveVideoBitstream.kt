package com.bitchat.android.features.video

/**
 * What the live video path needs to know about an Annex B access unit, for either codec:
 * where the parameter sets are, which NAL units are padding, and whether any later picture
 * is predicted from this one.
 */
object LiveVideoBitstream {
    private const val H264_TYPE_SLICE_FIRST = 1
    private const val H264_TYPE_SLICE_LAST = 5

    private const val HEVC_TYPE_VCL_LAST = 31
    private const val HEVC_TYPE_VPS = 32
    private const val HEVC_TYPE_SPS = 33
    private const val HEVC_TYPE_PPS = 34
    private const val HEVC_TYPE_AUD = 35
    private const val HEVC_TYPE_FILLER = 38

    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    const val MIME_H264 = "video/avc"
    const val MIME_HEVC = "video/hevc"

    fun mime(codec: LiveVideoCodec): String = when (codec) {
        LiveVideoCodec.H264_ANNEX_B -> MIME_H264
        LiveVideoCodec.HEVC_ANNEX_B -> MIME_HEVC
    }

    fun hevcType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else (nal[0].toInt() ushr 1) and 0x3F

    private fun hevcTemporalId(nal: ByteArray): Int = if (nal.size < 2) 0 else (nal[1].toInt() and 0x07) - 1

    private fun isParameterSet(codec: LiveVideoCodec, nal: ByteArray): Boolean = when (codec) {
        LiveVideoCodec.H264_ANNEX_B -> H264NalUnits.type(nal).let { it == H264NalUnits.TYPE_SPS || it == H264NalUnits.TYPE_PPS }
        LiveVideoCodec.HEVC_ANNEX_B -> hevcType(nal).let { it == HEVC_TYPE_VPS || it == HEVC_TYPE_SPS || it == HEVC_TYPE_PPS }
    }

    private fun isDelimiter(codec: LiveVideoCodec, nal: ByteArray): Boolean = when (codec) {
        LiveVideoCodec.H264_ANNEX_B -> H264NalUnits.type(nal) == H264NalUnits.TYPE_AUD
        LiveVideoCodec.HEVC_ANNEX_B -> hevcType(nal) == HEVC_TYPE_AUD
    }

    private fun isFiller(codec: LiveVideoCodec, nal: ByteArray): Boolean = when (codec) {
        LiveVideoCodec.H264_ANNEX_B -> H264NalUnits.type(nal) == H264NalUnits.TYPE_FILLER
        LiveVideoCodec.HEVC_ANNEX_B -> hevcType(nal) == HEVC_TYPE_FILLER
    }

    /**
     * MediaFormat codec-specific data from a keyframe: `csd-0`, `csd-1` (SPS, PPS) for H.264;
     * one `csd-0` holding VPS, SPS and PPS for HEVC. Null when the unit carries no full set.
     */
    fun parameterSets(codec: LiveVideoCodec, accessUnit: ByteArray): List<ByteArray>? {
        val nals = H264NalUnits.split(accessUnit)
        return when (codec) {
            LiveVideoCodec.H264_ANNEX_B -> {
                val sps = nals.firstOrNull { H264NalUnits.type(it) == H264NalUnits.TYPE_SPS } ?: return null
                val pps = nals.firstOrNull { H264NalUnits.type(it) == H264NalUnits.TYPE_PPS } ?: return null
                listOf(START_CODE + sps, START_CODE + pps)
            }
            LiveVideoCodec.HEVC_ANNEX_B -> {
                val vps = nals.firstOrNull { hevcType(it) == HEVC_TYPE_VPS } ?: return null
                val sps = nals.firstOrNull { hevcType(it) == HEVC_TYPE_SPS } ?: return null
                val pps = nals.firstOrNull { hevcType(it) == HEVC_TYPE_PPS } ?: return null
                listOf(START_CODE + vps + START_CODE + sps + START_CODE + pps)
            }
        }
    }

    fun hasParameterSets(codec: LiveVideoCodec, accessUnit: ByteArray): Boolean =
        parameterSets(codec, accessUnit) != null

    /** Access unit with parameter sets and delimiters removed, for MP4 where csd carries them. */
    fun withoutParameterSets(codec: LiveVideoCodec, accessUnit: ByteArray): ByteArray =
        H264NalUnits.join(
            H264NalUnits.split(accessUnit).filter { !isParameterSet(codec, it) && !isDelimiter(codec, it) }
        )

    /** Drops filler NAL units, which some CBR encoders emit to pad the bitrate; pure airtime cost. */
    fun withoutFiller(codec: LiveVideoCodec, accessUnit: ByteArray): ByteArray {
        val nals = H264NalUnits.split(accessUnit)
        if (nals.none { isFiller(codec, it) }) return accessUnit
        return H264NalUnits.join(nals.filter { !isFiller(codec, it) })
    }

    /**
     * True when no later picture is predicted from this one, so losing it costs one picture.
     * H.264 says so per slice (`nal_ref_idc` 0). An HEVC encoder asked for two temporal layers
     * predicts only from the lower layer, so every picture of the upper one qualifies.
     */
    fun isDiscardable(codec: LiveVideoCodec, accessUnit: ByteArray): Boolean {
        val nals = H264NalUnits.split(accessUnit)
        return when (codec) {
            LiveVideoCodec.H264_ANNEX_B -> {
                val slices = nals.filter { H264NalUnits.type(it) in H264_TYPE_SLICE_FIRST..H264_TYPE_SLICE_LAST }
                slices.isNotEmpty() && slices.all { (it[0].toInt() ushr 5) and 0x03 == 0 }
            }
            LiveVideoCodec.HEVC_ANNEX_B -> {
                val slices = nals.filter { hevcType(it) in 0..HEVC_TYPE_VCL_LAST }
                slices.isNotEmpty() && slices.all { hevcTemporalId(it) > 0 }
            }
        }
    }
}
