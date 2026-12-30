package com.bitchat.android.features.video

/** What a [LiveVideoCapture] has done so far. */
data class LiveVideoCaptureStats(
    val elapsedMs: Long,
    val framesOffered: Int,
    val framesEncoded: Int,
    val framesDropped: Int,
    val videoUnits: Int,
    val audioUnits: Int,
    val packetsSent: Int,
    val parityPackets: Int,
    val bytesSent: Long,
    /** Mean wall time to convert and queue one picture into the encoder. */
    val meanEncodeMs: Double,
    val videoBitrate: Int,
    val congestionSkippedUnits: Int,
    val congestionEpisodes: Int,
    val maxBacklog: Int,
    val staleDropped: Int,
    val videoCodec: LiveVideoCodec = LiveVideoCodec.H264_ANNEX_B,
    val audioCodec: LiveVideoAudioCodec = LiveVideoAudioCodec.NONE,
    val encoderName: String = "",
    /** Bytes the video encoder produced, before packet headers and parity. */
    val videoBytes: Long = 0,
    val audioBytes: Long = 0,
    val keyframes: Int = 0,
    /** Pictures nothing is predicted from, which may be lost or dropped alone. */
    val discardableUnits: Int = 0,
    /** Audio units not sent because the microphone heard only silence. */
    val silentAudioUnits: Int = 0,
    val packetRate: Double = 0.0,
    /** Viewer reports received, and the queue delay in the latest one (-1: none fresh). */
    val feedbackReports: Int = 0,
    val reportedDelayMs: Int = -1,
    val keyframeRequests: Int = 0
) {
    val sendKbps: Double get() = if (elapsedMs <= 0) 0.0 else bytesSent * 8.0 / elapsedMs
}
