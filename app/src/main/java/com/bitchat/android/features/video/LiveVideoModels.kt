package com.bitchat.android.features.video

import android.graphics.Bitmap

/** What the UI shows for one stream that is currently live. */
data class LiveVideoStreamInfo(
    val messageID: String,
    val senderNickname: String,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val startedAtMs: Long,
    val receivedKbps: Double,
    /** Recent packet loss before FEC, 0.0..1.0. */
    val loss: Double,
    val waitingForKeyframe: Boolean,
    val frozen: Boolean,
    /** No packets for a while: the stream is still open and resumes when they return. */
    val reconnecting: Boolean
)

/** A decoded picture; [index] changes with every frame so Compose redraws a reused Bitmap. */
class LiveVideoFrame(val bitmap: Bitmap, val index: Int)

sealed interface LiveVideoEvent {
    val peerID: String
    val streamID: String
    val isPrivate: Boolean

    data class Started(override val peerID: String, override val streamID: String, override val isPrivate: Boolean) : LiveVideoEvent

    data class Finished(
        override val peerID: String,
        override val streamID: String,
        override val isPrivate: Boolean,
        val packets: Int,
        val bytes: Long,
        val recoveredShards: Int,
        val videoUnits: Int,
        val audioUnits: Int,
        val skippedVideoUnits: Int,
        val decodedFrames: Int,
        val meanLuma: Double,
        /** Packet age on arrival (receiver clock minus sender timestamp; includes clock skew). */
        val meanLatencyMs: Long,
        val maxLatencyMs: Long,
        val path: String?,
        /** False when closed by silence; the stream may reopen if packets return. */
        val endedBySender: Boolean
    ) : LiveVideoEvent

    data class Canceled(override val peerID: String, override val streamID: String, override val isPrivate: Boolean) : LiveVideoEvent

    data class Absorbed(
        override val peerID: String,
        override val streamID: String,
        override val isPrivate: Boolean,
        val finalizedPath: String
    ) : LiveVideoEvent
}
