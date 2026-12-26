package com.bitchat.android.features.video

import java.io.File

/** Names the recordings of received streams and turns their sessions into one replay file. */
internal object LiveVideoRecordings {
    private const val PARTIAL_PREFIX = "video_live_"

    fun isPartial(fileName: String): Boolean = fileName.startsWith(PARTIAL_PREFIX)

    fun streamID(fileName: String): String? {
        if (!fileName.startsWith("video_")) return null
        val id = fileName.removePrefix("video_").take(16)
        return id.takeIf { value ->
            value.length == 16 && value.all { it.digitToIntOrNull(16) != null }
        }?.lowercase()
    }

    /** The file a stream is written to while it runs. Each time it reopens it gets another one. */
    fun partialName(key: VideoStreamKey, reopenedSession: Int? = null): String {
        val session = reopenedSession?.let { "_$it" }.orEmpty()
        return "$PARTIAL_PREFIX${key.streamID}_${key.peerID}_${key.scopeSuffix}$session.mp4"
    }

    /** Puts the sessions of a stream together in [directory] and returns the replay file. */
    fun finish(key: VideoStreamKey, segments: List<RecordedSegment>, directory: File?): File {
        val target = File(directory, "video_${key.streamID}_${key.peerID}_${key.scopeSuffix}.mp4")
        if (segments.size == 1) return promoteSingleSegment(segments[0].file, target)
        // Sessions separated by a dropout play back as one video, the gap held as a freeze.
        val joined = File(directory, "video_join_${key.streamID}.mp4")
        val joinedOk = Mp4Segments.join(segments.map { it.file to it.firstVideoPtsUs }, joined)
        if (!joinedOk) {
            joined.delete()
            // Under its final name, as a partial recording is deleted on the next start.
            segments.dropLast(1).forEach { it.file.delete() }
            return promoteSingleSegment(segments.last().file, target)
        }
        segments.forEach { it.file.delete() }
        target.delete()
        return if (joined.renameTo(target)) target else joined
    }

    fun promoteSingleSegment(source: File, target: File): File {
        val samePath = runCatching { source.canonicalFile == target.canonicalFile }
            .getOrElse { source.absolutePath == target.absolutePath }
        if (samePath) return target
        target.delete()
        return if (source.renameTo(target)) target else source
    }

    private val VideoStreamKey.scopeSuffix: String get() = if (isPrivate) "dm" else "mesh"
}
