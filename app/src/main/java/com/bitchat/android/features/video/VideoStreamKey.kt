package com.bitchat.android.features.video

import java.io.File
import java.util.Date

/** Identifies one stream: who sends it, where, and which of their streams it is. */
internal data class VideoStreamKey(val peerID: String, val isPrivate: Boolean, val streamID: String)

/** What one session of a stream left on disk. */
internal class RecordedSegment(val file: File, val firstVideoPtsUs: Long)

/** A stream that is over, kept for the finalized file, a late packet or a late cancel. */
internal data class FinishedVideoStream(
    val key: VideoStreamKey,
    val messageID: String,
    val nickname: String,
    val file: File?,
    val timestamp: Date,
    val expiresAtMs: Long,
    val startedAtMs: Long,
    /** False when closed by silence: the sender may still be live, so packets may reopen it. */
    val endedBySender: Boolean,
    val segments: List<RecordedSegment>
)
