package com.bitchat.android.features.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.util.Log
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.mesh.LiveVideoIngress
import com.bitchat.android.mesh.LiveVideoSink
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.util.Date
import java.util.UUID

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

/**
 * Diagnostics for Mesh Lab: when each unit of a stream was released, shown and heard.
 * Every entry starts with the unit's stream time in ms; the other values are `System.nanoTime()`.
 */
class LiveVideoPlayoutTrace {
    /** `[ptsMs, released by the assembler]` */
    val videoUnits = ArrayList<LongArray>()
    val audioUnits = ArrayList<LongArray>()
    /** `[ptsMs, handed to the display, render timestamp asked for or 0]` */
    val videoFrames = ArrayList<LongArray>()
    /** `[ptsMs, reaches the speaker]` */
    val audioPlayed = ArrayList<LongArray>()
    /** `[wire sequence, arrival nanoTime, arrival wall clock ms, sender's packet timestamp ms]` */
    val packets = ArrayList<LongArray>()

    @Synchronized
    fun add(list: ArrayList<LongArray>, vararg values: Long) {
        if (list.size < MAX_ENTRIES) list.add(values)
    }

    @Synchronized
    fun copy(list: ArrayList<LongArray>): List<LongArray> = list.toList()

    private companion object {
        const val MAX_ENTRIES = 20_000
    }
}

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

/**
 * Receiver for live video: bounded per-stream assembly, decoding for the bubble/full-screen
 * viewer, optional audio, a locally reconstructed MP4, and replacement by the sender's
 * finalized file. Mirrors [com.bitchat.android.features.voice.LiveVoiceManager].
 */
class LiveVideoManager private constructor(private val context: Context) : LiveVideoSink {
    companion object {
        private const val TAG = "LiveVideoManager"
        private const val MAX_CONCURRENT_STREAMS = 4
        private const val MAX_STREAM_BYTES = 24L * 1_024 * 1_024
        private const val INBOUND_BYTES_PER_SECOND = 96_000
        private const val INBOUND_ALLOWANCE_SECONDS = 3.0
        /** Silence after which a stream shows as reconnecting (it stays open). */
        private const val QUIET_AFTER_MS = 4_000L
        /** Silence after which a stream without END is closed; later packets reopen it. */
        private const val DEFAULT_RECONNECT_WINDOW_MS = 90_000L
        private const val TICK_MS = 50L
        private const val INFO_REFRESH_MS = 500L
        private const val FROZEN_AFTER_MS = 1_500L
        private const val FINISHED_TTL_MS = 30 * 60 * 1_000L
        private const val FINISHED_CAP = 16
        /** How often the viewer of a private stream reports to the streamer. */
        private const val FEEDBACK_INTERVAL_MS = 1_000L
        /** Closest a report asking for a keyframe may follow the one before it. */
        private const val FEEDBACK_URGENT_INTERVAL_MS = 200L
        /** A public stream may have many viewers, so one whose stream is fine reports less. */
        private const val FEEDBACK_QUIET_INTERVAL_MS = 2_000L
        /** After END, the pictures and sound still waiting for their turn are played first. */
        private const val MAX_PLAYOUT_TAIL_MS = 2_500L
        /** Bitrate of the sound in the viewer's own recording. */
        private const val RECORDING_AUDIO_BITRATE = 16_000
        private const val AUDIO_DECODE_WAIT_MS = 300L

        private fun monoMs(): Long = System.nanoTime() / 1_000_000L

        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: LiveVideoManager? = null

        fun getInstance(context: Context): LiveVideoManager = instance ?: synchronized(this) {
            instance ?: LiveVideoManager(context.applicationContext).also {
                instance = it
                LiveVideoIngress.sink = it
            }
        }

        fun tryGetInstance(): LiveVideoManager? = instance

        internal fun promoteSingleSegment(source: File, target: File): File {
            val samePath = runCatching { source.canonicalFile == target.canonicalFile }
                .getOrElse { source.absolutePath == target.absolutePath }
            if (samePath) return target
            target.delete()
            return if (source.renameTo(target)) target else source
        }

        private const val PARTIAL_PREFIX = "video_live_"

        /** Whether [fileName] is a recording that is still being written while its stream runs. */
        fun isPartialRecording(fileName: String): Boolean = fileName.startsWith(PARTIAL_PREFIX)

        fun streamIDFromVideoFileName(fileName: String): String? {
            if (!fileName.startsWith("video_")) return null
            val id = fileName.removePrefix("video_").take(16)
            return id.takeIf { value ->
                value.length == 16 && value.all { it.digitToIntOrNull(16) != null }
            }?.lowercase()
        }
    }

    private data class StreamKey(val peerID: String, val isPrivate: Boolean, val streamID: String)

    private inner class Stream(
        val key: StreamKey,
        val nickname: String,
        val message: BitchatMessage,
        var file: File,
        val startedAtMs: Long,
        /** Recordings of earlier sessions of this stream, joined in on finalize. */
        val earlierSegments: List<RecordedSegment> = emptyList()
    ) {
        val trace: LiveVideoPlayoutTrace? = traceFor(key.streamID)
        var reconnecting = false
        var linkBoost: com.bitchat.android.mesh.LiveMediaLinkBoost.Hold? = null
        var firstVideoPtsUs: Long? = null
        val assembler = VideoStreamAssembler()
        @Volatile var config: LiveVideoConfig? = null
        @Volatile var decoder: LiveVideoDecoder? = null
        val audioLock = Any()
        var audio: LiveAudioPlayout? = null
        var audioRecorder: LiveAudioRecorder? = null
        @Volatile var writer: AsyncMp4Writer? = null
        /** The stream's ID as it travels, for the reports sent back to the streamer. */
        var wireStreamID: ByteArray? = null
        val queueDelay = LiveQueueDelayEstimator()
        var feedbackSequence = 0
        var lastFeedbackMs = 0L
        var reportedNeedsKeyframe = false
        var receivedSinceFeedback = 0
        var highestSeqAtFeedback = -1L
        /** Latest stream time released; the stream is done playing once its turn has passed. */
        var lastReleasedPtsMs = 0L
        /** Set once the stream ended: when what is still waiting for its turn has played. */
        var finishAtMonoMs: Long? = null
        val surfaceLock = Any()
        /** Stack of attached UI Surfaces (e.g. inline chat bubble underneath full-screen dialog). */
        val surfaces = ArrayList<android.view.Surface>()
        var lastPacketMs = System.currentTimeMillis()
        var lastFrameMs = 0L
        var receivedBytes = 0L
        var meanLuma = 0.0
        var latencyTotalMs = 0L
        var latencySamples = 0
        var maxLatencyMs = 0L
        val frames = MutableStateFlow<LiveVideoFrame?>(null)
        val hasRenderedFrame = MutableStateFlow(false)
        var frameIndex = 0
        var waitingForKeyframe = true
        var decoderStale = false
        /** Monotonic 512-packet sliding bitmap to drop cross-transport duplicates and ancient echoes. */
        var highestWireSeq: Long = -1L
        val seenSeqBits = LongArray(8)
    }

    private fun markWireSequenceIfNew(stream: Stream, seq16: Int): Boolean {
        val highest = stream.highestWireSeq
        val expanded = if (highest < 0L) {
            seq16.toLong()
        } else {
            val base = highest - (highest and 0xFFFFL)
            var candidate = base + seq16
            if (candidate - highest > 0x8000L) candidate -= 0x10000L
            if (highest - candidate > 0x8000L) candidate += 0x10000L
            candidate
        }
        if (highest < 0L) {
            stream.highestWireSeq = expanded
            stream.seenSeqBits[0] = 1L
            return true
        }
        if (expanded > highest) {
            val shift = (expanded - highest).toInt()
            if (shift >= 512) {
                stream.seenSeqBits.fill(0L)
            } else {
                val wordShift = shift ushr 6
                val bitShift = shift and 63
                for (i in 7 downTo 0) {
                    val src = i - wordShift
                    var v = if (src >= 0) stream.seenSeqBits[src] shl bitShift else 0L
                    if (bitShift != 0 && src - 1 >= 0) {
                        v = v or (stream.seenSeqBits[src - 1] ushr (64 - bitShift))
                    }
                    stream.seenSeqBits[i] = v
                }
            }
            stream.highestWireSeq = expanded
            stream.seenSeqBits[0] = stream.seenSeqBits[0] or 1L
            return true
        }
        val age = (highest - expanded).toInt()
        if (age >= 512) return false
        val word = age ushr 6
        val mask = 1L shl (age and 63)
        if ((stream.seenSeqBits[word] and mask) != 0L) return false
        stream.seenSeqBits[word] = stream.seenSeqBits[word] or mask
        return true
    }

    private data class FinishedStream(
        val key: StreamKey,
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

    private class RecordedSegment(val file: File, val firstVideoPtsUs: Long)

    /** Mesh Lab turns this on to record playout timing; see [playoutTrace]. */
    @Volatile var traceEnabled = false
    private val traces = object : LinkedHashMap<String, LiveVideoPlayoutTrace>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LiveVideoPlayoutTrace>?) = size > 4
    }

    private fun traceFor(streamID: String): LiveVideoPlayoutTrace? =
        if (!traceEnabled) null else synchronized(traces) { traces.getOrPut(streamID, ::LiveVideoPlayoutTrace) }

    fun playoutTrace(streamID: String): LiveVideoPlayoutTrace? = synchronized(traces) { traces[streamID] }

    /** Debug hooks shorten this to exercise reopening a closed stream. */
    @Volatile var reconnectWindowMs: Long = DEFAULT_RECONNECT_WINDOW_MS

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val streams = linkedMapOf<StreamKey, Stream>()
    private val streamsByMessageId = java.util.concurrent.ConcurrentHashMap<String, Stream>()
    private val finished = linkedMapOf<StreamKey, FinishedStream>()
    private val _live = MutableStateFlow<Map<String, LiveVideoStreamInfo>>(emptyMap())
    /** Live streams keyed by chat message ID. */
    val live: StateFlow<Map<String, LiveVideoStreamInfo>> = _live.asStateFlow()
    private val _events = MutableSharedFlow<LiveVideoEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<LiveVideoEvent> = _events.asSharedFlow()
    private val _mutedStreams = MutableStateFlow<Set<String>>(emptySet())
    val mutedStreams: StateFlow<Set<String>> = _mutedStreams.asStateFlow()
    private val _activePublicStreamer = MutableStateFlow<String?>(null)
    /** Nickname of a peer actively streaming live video on the public mesh, if any. */
    val activePublicStreamer: StateFlow<String?> = _activePublicStreamer.asStateFlow()

    @Volatile private var appForeground = true
    @Volatile private var visiblePrivate: Boolean? = null
    @Volatile private var visiblePeerID: String? = null
    private var tickJob: Job? = null
    private var lastInfoPublishMs = 0L

    init {
        liveDirectory().listFiles()
            ?.filter { isPartialRecording(it.name) }
            ?.forEach { it.delete() }
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
        streamsByMessageId.values.forEach(::updateAudio)
    }

    fun showPublicMesh() = setVisible(false, null)
    fun showDirectMessage(peerID: String) = setVisible(true, peerID)
    fun clearVisibleConversation() = setVisible(null, null)

    private fun setVisible(isPrivate: Boolean?, peerID: String?) {
        visiblePrivate = isPrivate
        visiblePeerID = peerID
        streamsByMessageId.values.forEach(::updateAudio)
    }

    fun frames(messageID: String): StateFlow<LiveVideoFrame?>? =
        streamsByMessageId[messageID]?.frames

    fun hasRenderedFrame(messageID: String): StateFlow<Boolean>? =
        streamsByMessageId[messageID]?.hasRenderedFrame

    fun attachSurface(messageID: String, surface: android.view.Surface) {
        val stream = streamsByMessageId[messageID] ?: return
        synchronized(stream.surfaceLock) {
            stream.surfaces.removeAll { it === surface || !it.isValid }
            if (surface.isValid) {
                stream.surfaces.add(surface)
                stream.decoder?.attachSurface(surface)
            }
        }
    }

    fun detachSurface(messageID: String, surface: android.view.Surface) {
        val stream = streamsByMessageId[messageID] ?: return
        synchronized(stream.surfaceLock) {
            val wasTop = stream.surfaces.lastOrNull() === surface
            stream.surfaces.removeAll { it === surface || !it.isValid }
            if (wasTop) {
                val fallback = stream.surfaces.lastOrNull { it.isValid }
                if (fallback != null) {
                    stream.decoder?.attachSurface(fallback)
                } else {
                    stream.decoder?.detachSurface(surface)
                }
            }
        }
    }

    fun setMuted(messageID: String, muted: Boolean) {
        _mutedStreams.value = if (muted) _mutedStreams.value + messageID else _mutedStreams.value - messageID
        streamsByMessageId[messageID]?.let(::updateAudio)
    }

    @Synchronized
    override fun handleFrame(
        peerID: String,
        nickname: String,
        isPrivate: Boolean,
        payload: ByteArray,
        timestampMs: Long
    ): Boolean {
        val packet = VideoBurstPacket.decode(payload) ?: return false
        val streamHex = VideoBurstPacket.streamIDHex(packet.streamID)
        val kind = packet.kind
        if (kind is VideoBurstPacket.Kind.Feedback) {
            // A viewer's report about a stream this phone sends. One about a stream that has
            // ended, or that was never ours, is simply too late: no harm, nothing to do.
            LiveVideoSenders.onFeedback(streamHex, peerID, isPrivate, kind)
            return true
        }
        val key = StreamKey(peerID, isPrivate, streamHex)
        var stream = streams[key]
        if (AppStateStore.isSenderBlocked(peerID)) {
            // The frame is valid, so others nearby may still want it passed on.
            stream?.let { cancelStream(it, emit = false) }
            return true
        }
        if (stream == null) {
            val closed = finished[key]
            // A stream the sender ended or canceled stays closed; one closed by silence reopens in place.
            if (closed?.endedBySender == true) return true
            if (packet.kind == VideoBurstPacket.Kind.Canceled) {
                cancelInactiveStream(key, closed, nickname, timestampMs)
                return true
            }
            if (packet.kind is VideoBurstPacket.Kind.End) return true
            if (!isPrivate && AppStateStore.refusesPublicStream(peerID, BitchatMessageType.Video, streamHex)) return true
            if (streams.size >= MAX_CONCURRENT_STREAMS) return false
            stream = (if (closed != null) reopenStream(closed) else createStream(key, nickname, timestampMs)) ?: return false
            streams[key] = stream
            streamsByMessageId[stream.message.id] = stream
            _events.tryEmit(LiveVideoEvent.Started(peerID, streamHex, isPrivate))
            ensureTicking()
        }
        // Deduplicate cross-transport copies and reject stale multi-second relay echoes.
        if (!markWireSequenceIfNew(stream, packet.sequence)) {
            return true
        }
        val now = System.currentTimeMillis()
        val mono = monoMs()
        stream.trace?.let { it.add(it.packets, packet.sequence.toLong(), System.nanoTime(), now, timestampMs) }
        stream.wireStreamID = packet.streamID
        stream.queueDelay.onPacket(timestampMs, mono)
        stream.receivedSinceFeedback++
        if (stream.reconnecting) {
            stream.reconnecting = false
            acquireLinkBoost(stream)
            publishInfo(force = true)
        }
        stream.receivedBytes += payload.size
        val elapsedSeconds = (now - stream.startedAtMs).coerceAtLeast(0L) / 1_000.0 + INBOUND_ALLOWANCE_SECONDS
        if (stream.receivedBytes > MAX_STREAM_BYTES ||
            stream.receivedBytes > INBOUND_BYTES_PER_SECOND * elapsedSeconds
        ) {
            Log.w(TAG, "Dropping over-quota live video stream")
            finalizeStream(stream, endedBySender = true)
            return false
        }
        stream.lastPacketMs = now
        val age = (now - timestampMs).coerceAtLeast(0L)
        stream.latencyTotalMs += age
        stream.latencySamples++
        stream.maxLatencyMs = maxOf(stream.maxLatencyMs, age)
        handleOutputs(stream, stream.assembler.onPacket(packet, payload.size, mono))
        return true
    }

    /**
     * Tells the streamer how its packets fare: how long they queue on the way, how many are
     * lost, and whether pictures are stuck waiting for a keyframe. The streamer cannot see any
     * of that itself, and sets its rate by it.
     */
    private fun sendFeedbackIfDue(stream: Stream, mono: Long) {
        val send = LiveVideoIngress.feedback ?: return
        val streamID = stream.wireStreamID ?: return
        if (stream.reconnecting || stream.finishAtMonoMs != null) return
        val sinceLast = mono - stream.lastFeedbackMs
        val needsKeyframe = stream.assembler.needsKeyframe
        // A picture just went missing for good: every moment until the streamer hears of it is
        // a moment the picture stands still.
        val urgent = needsKeyframe && !stream.reportedNeedsKeyframe && sinceLast >= FEEDBACK_URGENT_INTERVAL_MS
        if (sinceLast < FEEDBACK_INTERVAL_MS && !urgent) return
        if (stream.receivedSinceFeedback == 0) return
        val expected = if (stream.highestSeqAtFeedback < 0) {
            stream.receivedSinceFeedback.toLong()
        } else {
            stream.highestWireSeq - stream.highestSeqAtFeedback
        }.coerceIn(stream.receivedSinceFeedback.toLong(), 0xFFFFL).toInt()
        val received = stream.receivedSinceFeedback.coerceAtMost(expected)
        val troubled = needsKeyframe || received < expected * 95 / 100
        if (!stream.key.isPrivate && !troubled && sinceLast < FEEDBACK_QUIET_INTERVAL_MS) {
            // Still worth a report at once when the queue is growing; that needs the estimate.
            val peek = stream.queueDelay.peekDelayMs() ?: return
            if (peek < LiveVideoCongestionController.CALM_DELAY_MS) return
        }
        val delay = stream.queueDelay.takeDelayMs() ?: return
        val feedback = VideoBurstPacket.Kind.Feedback(needsKeyframe, delay, received, expected)
        val encoded = VideoBurstPacket.create(streamID, stream.feedbackSequence, feedback)?.encode() ?: return
        stream.feedbackSequence = (stream.feedbackSequence + 1) and 0xFFFF
        stream.lastFeedbackMs = mono
        stream.reportedNeedsKeyframe = needsKeyframe
        stream.receivedSinceFeedback = 0
        stream.highestSeqAtFeedback = stream.highestWireSeq
        runCatching { send(stream.key.peerID, stream.key.isPrivate, encoded) }
    }

    @Synchronized
    override fun absorbFinalizedVideo(message: BitchatMessage): Boolean {
        if (message.type != BitchatMessageType.Video) return false
        val streamID = streamIDFromVideoFileName(File(message.content).name) ?: return false
        val peerID = message.senderPeerID ?: return false
        val live = streams[StreamKey(peerID, message.isPrivate, streamID)]
        if (AppStateStore.isSenderBlocked(peerID)) {
            live?.let { cancelStream(it, emit = false) }
            File(message.content).delete()
            return true
        }
        live?.let(::finalizeStream)
        pruneFinished()
        val entry = finished.entries.firstOrNull {
            it.key.peerID == peerID && it.key.isPrivate == message.isPrivate && it.key.streamID == streamID
        } ?: return false
        val done = entry.value
        val replacement = message.copy(
            id = done.messageID,
            timestamp = done.timestamp,
            sender = done.nickname,
            senderPeerID = peerID,
            isPrivate = message.isPrivate
        )
        if (message.isPrivate) {
            AppStateStore.upsertPrivateMessage(peerID, replacement, shouldMarkPrivateRead(peerID))
        } else {
            val isShown = AppStateStore.absorbPublicRecording(done.messageID, replacement.copy(id = message.id))
            if (!isShown) File(message.content).delete()
        }
        done.file?.delete()
        finished.remove(entry.key)
        _events.tryEmit(LiveVideoEvent.Absorbed(peerID, streamID, message.isPrivate, message.content))
        return true
    }

    /**
     * Ends what a person who was just blocked is streaming. Finished private recordings stay, like
     * the rest of that chat. Closing a recording takes a moment, so none of it runs on the caller.
     */
    fun discardPeer(peerIDs: Collection<String>) {
        val blocked = peerIDs.mapTo(mutableSetOf()) { it.lowercase() }
        scope.launch {
            synchronized(this@LiveVideoManager) {
                streams.values.filter { it.key.peerID.lowercase() in blocked }
                    .forEach { cancelStream(it, emit = false) }
                finished.values.filter { !it.key.isPrivate && it.key.peerID.lowercase() in blocked }
                    .forEach {
                        finished.remove(it.key)
                        it.file?.delete()
                    }
            }
        }
    }

    @Synchronized
    fun reset() {
        streams.values.toList().forEach { cancelStream(it, emit = false) }
        finished.clear()
        publishInfo(force = true)
    }

    private fun createStream(key: StreamKey, nickname: String, timestampMs: Long): Stream? {
        val file = File(liveDirectory(), "$PARTIAL_PREFIX${key.streamID}_${key.peerID}_${if (key.isPrivate) "dm" else "mesh"}.mp4")
        file.delete()
        val message = BitchatMessage(
            id = UUID.randomUUID().toString().uppercase(),
            sender = nickname,
            content = file.absolutePath,
            type = BitchatMessageType.Video,
            timestamp = Date(timestampMs),
            isPrivate = key.isPrivate,
            recipientNickname = AppStateStore.nickname.value.takeIf { key.isPrivate },
            senderPeerID = key.peerID
        )
        val stream = Stream(key, nickname, message, file, System.currentTimeMillis())
        // Watching (and relaying) a stream wants the fast link interval too.
        acquireLinkBoost(stream)
        // Publish live state before the message so the bubble never flashes as a broken file.
        streams[key] = stream
        streamsByMessageId[stream.message.id] = stream
        publishInfo(force = true)
        if (key.isPrivate) {
            AppStateStore.addPrivateMessage(key.peerID, message, shouldMarkPrivateRead(key.peerID))
        } else {
            AppStateStore.addPublicMessage(message, isLive = true)
        }
        return stream
    }

    /** Continues a stream that was closed by silence: same bubble, a new recording segment. */
    private fun reopenStream(closed: FinishedStream): Stream {
        finished.remove(closed.key)
        val key = closed.key
        val file = File(
            liveDirectory(),
            "$PARTIAL_PREFIX${key.streamID}_${key.peerID}_${if (key.isPrivate) "dm" else "mesh"}_${closed.segments.size + 1}.mp4"
        )
        file.delete()
        val message = BitchatMessage(
            id = closed.messageID,
            sender = closed.nickname,
            content = file.absolutePath,
            type = BitchatMessageType.Video,
            timestamp = closed.timestamp,
            isPrivate = key.isPrivate,
            recipientNickname = AppStateStore.nickname.value.takeIf { key.isPrivate },
            senderPeerID = key.peerID
        )
        val stream = Stream(key, closed.nickname, message, file, closed.startedAtMs, closed.segments)
        acquireLinkBoost(stream)
        streams[key] = stream
        streamsByMessageId[stream.message.id] = stream
        publishInfo(force = true)
        if (key.isPrivate) {
            AppStateStore.upsertPrivateMessage(key.peerID, message, shouldMarkPrivateRead(key.peerID))
        } else {
            AppStateStore.upsertPublicMessage(message, isLive = true)
        }
        return stream
    }

    private fun handleOutputs(stream: Stream, outputs: List<LiveVideoOutput>) {
        for (output in outputs) {
            when (output) {
                is LiveVideoOutput.Config -> onConfig(stream, output.config)
                is LiveVideoOutput.Video -> onVideo(stream, output)
                is LiveVideoOutput.Audio -> {
                    stream.trace?.let { it.add(it.audioUnits, output.ptsMs, System.nanoTime()) }
                    stream.lastReleasedPtsMs = maxOf(stream.lastReleasedPtsMs, output.ptsMs)
                    synchronized(stream.audioLock) {
                        if (stream.audioRecorder == null) {
                            // AAC units go into the recording as they are.
                            stream.writer?.writeAudio(output.data, output.ptsMs * 1_000L)
                        }
                        stream.audio?.submit(output.ptsMs, output.data)
                    }
                }
                is LiveVideoOutput.VideoSkipped -> Unit
                is LiveVideoOutput.Ended -> {
                    finishAfterPlayout(stream)
                    return
                }
                LiveVideoOutput.Canceled -> {
                    cancelStream(stream, emit = true)
                    return
                }
            }
        }
        publishInfo(force = false)
    }

    /**
     * The stream is complete, but what was released last is not due yet. Closing now would cut
     * the picture off up to a second early, so the stream closes once its last moment has had
     * its turn. Nobody watches in the background, so there it closes at once.
     */
    private fun finishAfterPlayout(stream: Stream) {
        if (stream.finishAtMonoMs != null) return
        val mono = monoMs()
        val due = stream.assembler.clock.dueMs(stream.lastReleasedPtsMs)
        if (!appForeground || due == null || due <= mono) {
            finalizeStream(stream, endedBySender = true)
            return
        }
        stream.finishAtMonoMs = minOf(due, mono + MAX_PLAYOUT_TAIL_MS)
    }

    private fun onConfig(stream: Stream, config: LiveVideoConfig) {
        if (stream.config != null && stream.config != config) {
            // A resolution change needs a new decoder; the recording keeps its first geometry.
            stream.decoder?.stop()
            stream.decoder = null
        }
        stream.config = config
        if (stream.decoder == null) {
            val decoder = LiveVideoDecoder(
                onFrame = { bitmap -> onDecodedFrame(stream, bitmap) },
                onLumaSample = { luma -> stream.meanLuma = luma },
                needsBitmap = { stream.frames.subscriptionCount.value > 0 },
                dueAtMs = stream.assembler.clock::dueMs,
                nowMs = ::monoMs,
                onPresented = stream.trace?.let { trace ->
                    { ptsMs, handedOnNs, dueNs -> trace.add(trace.videoFrames, ptsMs, handedOnNs, dueNs) }
                }
            ).also {
                it.configure(config)
            }
            synchronized(stream.surfaceLock) {
                stream.decoder = decoder
                stream.surfaces.removeAll { !it.isValid }
                stream.surfaces.lastOrNull()?.let(decoder::attachSurface)
            }
        } else {
            stream.decoder?.configure(config)
        }
        updateAudio(stream)
        publishInfo(force = true)
    }

    private fun onVideo(stream: Stream, unit: LiveVideoOutput.Video) {
        val config = stream.config ?: return
        stream.trace?.let { it.add(it.videoUnits, unit.ptsMs, System.nanoTime()) }
        stream.lastReleasedPtsMs = maxOf(stream.lastReleasedPtsMs, unit.ptsMs)
        val codec = config.videoCodec
        if (unit.keyframe && stream.writer == null) {
            val csd = LiveVideoBitstream.parameterSets(codec, unit.data)
            if (csd != null) {
                stream.writer = AsyncMp4Writer(stream.file, config.hasAudio).also { writer ->
                    writer.setVideoFormat(
                        MediaFormat.createVideoFormat(LiveVideoBitstream.mime(codec), config.width, config.height).apply {
                            csd.forEachIndexed { index, bytes -> setByteBuffer("csd-$index", ByteBuffer.wrap(bytes)) }
                        }
                    )
                }
            }
        }
        if (stream.writer != null && stream.firstVideoPtsUs == null) stream.firstVideoPtsUs = unit.ptsMs * 1_000L
        stream.writer?.writeVideo(
            LiveVideoBitstream.withoutParameterSets(codec, unit.data),
            unit.ptsMs * 1_000L,
            unit.keyframe
        )
        if (unit.keyframe) stream.waitingForKeyframe = false
        // Nobody sees pictures in the background; keep recording but skip the decode work.
        if (appForeground) {
            if (stream.decoderStale) {
                stream.decoder?.resyncAtKeyframe()
                stream.decoderStale = false
            }
            stream.decoder?.submit(unit)
        } else {
            stream.decoderStale = true
        }
    }

    private fun onDecodedFrame(stream: Stream, bitmap: Bitmap?) {
        val index = ++stream.frameIndex
        stream.lastFrameMs = System.currentTimeMillis()
        if (!stream.hasRenderedFrame.value) stream.hasRenderedFrame.value = true
        if (bitmap != null) {
            stream.frames.value = LiveVideoFrame(bitmap, index)
        }
    }

    private fun updateAudio(stream: Stream) {
        synchronized(stream.audioLock) {
            val config = stream.config
            val audible = config?.hasAudio == true && appForeground &&
                LiveVoicePreferences.isEnabled(context) &&
                isVisible(stream.key.isPrivate, stream.key.peerID) &&
                stream.message.id !in _mutedStreams.value
            // Opus is decoded whether or not anyone listens, because the recording needs it as
            // AAC. An AAC stream is recorded as it is and decoded only to be heard.
            val recordsDecoded = config?.audioCodec == LiveVideoAudioCodec.OPUS_16K_MONO
            if (config != null && config.hasAudio && stream.audio == null && (audible || recordsDecoded)) {
                val recorder = if (recordsDecoded) {
                    runCatching {
                        LiveAudioRecorder(RECORDING_AUDIO_BITRATE) { frame, ptsUs -> stream.writer?.writeAudio(frame, ptsUs) }
                    }.getOrNull()
                } else {
                    null
                }
                stream.audioRecorder = recorder
                stream.audio = LiveAudioPlayout(
                    audioCodec = config.audioCodec,
                    clock = stream.assembler.clock,
                    nowMs = ::monoMs,
                    onPcm = recorder?.let { active -> { chunk -> runCatching { active.write(chunk) } } },
                    onQuiet = recorder?.let { active -> { runCatching { active.rest() } } },
                    onPlayed = stream.trace?.let { trace ->
                        { ptsMs, heardNs -> trace.add(trace.audioPlayed, ptsMs, heardNs) }
                    },
                    silent = stream.trace != null
                )
            }
            stream.audio?.setAudible(audible)
            if (!audible && !recordsDecoded && stream.audio != null) {
                stream.audio?.stop()
                stream.audio = null
            }
        }
    }

    /** Stops the stream's sound. [playOut] lets what is already due be heard first. */
    private fun closeAudio(stream: Stream, playOut: Boolean) {
        synchronized(stream.audioLock) {
            val audio = stream.audio
            val recorder = stream.audioRecorder
            stream.audio = null
            stream.audioRecorder = null
            // The recording gets every unit that arrived before it is closed.
            if (recorder != null) audio?.awaitDecoded(AUDIO_DECODE_WAIT_MS)
            if (playOut) audio?.finishAfterDrain() else audio?.stop()
            recorder?.finish()
        }
    }

    private fun ensureTicking() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val keepGoing = synchronized(this@LiveVideoManager) {
                    val now = System.currentTimeMillis()
                    val mono = monoMs()
                    streams.values.toList().forEach { stream ->
                        val quiet = now - stream.lastPacketMs
                        val finishAt = stream.finishAtMonoMs
                        when {
                            finishAt != null -> if (mono >= finishAt) finalizeStream(stream, endedBySender = true)
                            // END arrived and only lost tail units are outstanding: done.
                            quiet >= QUIET_AFTER_MS && stream.assembler.endReceived ->
                                handleOutputs(stream, stream.assembler.flush())
                            // Long silence without END: close it, but packets may still reopen it.
                            quiet >= reconnectWindowMs -> {
                                handleOutputs(stream, stream.assembler.drain())
                                if (streams[stream.key] === stream) finalizeStream(stream, endedBySender = false)
                            }
                            quiet >= QUIET_AFTER_MS -> if (!stream.reconnecting) {
                                stream.reconnecting = true
                                // Release BLE boost while silent so peer scanning/discovery resumes
                                // instead of waiting out the full 90 s reconnect window.
                                releaseLinkBoost(stream)
                                handleOutputs(stream, stream.assembler.drain())
                                publishInfo(force = true)
                            }
                            else -> {
                                handleOutputs(stream, stream.assembler.onTick(mono))
                                if (streams[stream.key] === stream) sendFeedbackIfDue(stream, mono)
                            }
                        }
                    }
                    publishInfo(force = false)
                    streams.isNotEmpty()
                }
                if (!keepGoing) break
            }
        }
    }

    private fun finalizeStream(stream: Stream, endedBySender: Boolean = true) {
        if (AppStateStore.isSenderBlocked(stream.key.peerID)) return cancelStream(stream, emit = false)
        if (streams.remove(stream.key) == null) return
        streamsByMessageId.remove(stream.message.id, stream)
        releaseLinkBoost(stream)
        stream.decoder?.finishAndJoin(600L)
        closeAudio(stream, playOut = true)
        val stats = stream.assembler.stats()
        val wroteSegment = stream.writer?.finish() == true
        val segments = stream.earlierSegments +
            listOfNotNull(stream.file.takeIf { wroteSegment }?.let { RecordedSegment(it, stream.firstVideoPtsUs ?: 0L) })
        val ok = segments.isNotEmpty()
        if (!ok) {
            stream.decoder?.stop()
            removeBubble(stream)
            stream.file.delete()
        } else {
            val target = File(stream.file.parentFile, "video_${stream.key.streamID}_${stream.key.peerID}_${if (stream.key.isPrivate) "dm" else "mesh"}.mp4")
            if (segments.size == 1) {
                stream.file = promoteSingleSegment(segments[0].file, target)
            } else {
                // Sessions separated by a dropout play back as one video, the gap held as a freeze.
                val joined = File(stream.file.parentFile, "video_join_${stream.key.streamID}.mp4")
                val joinedOk = Mp4Segments.join(segments.map { it.file to it.firstVideoPtsUs }, joined)
                if (joinedOk) {
                    segments.forEach { it.file.delete() }
                    target.delete()
                    stream.file = if (joined.renameTo(target)) target else joined
                } else {
                    joined.delete()
                    // Under its final name, as a partial recording is deleted on the next start.
                    segments.dropLast(1).forEach { it.file.delete() }
                    stream.file = promoteSingleSegment(segments.last().file, target)
                }
            }
            val finalized = stream.message.copy(content = stream.file.absolutePath)
            if (stream.key.isPrivate) {
                AppStateStore.upsertPrivateMessage(
                    stream.key.peerID,
                    finalized,
                    shouldMarkPrivateRead(stream.key.peerID)
                )
            } else {
                val isShown = AppStateStore.upsertPublicMessage(finalized)
                if (!isShown) stream.file.delete()
            }
        }
        pruneFinished()
        finished[stream.key] = FinishedStream(
            key = stream.key,
            messageID = stream.message.id,
            nickname = stream.nickname,
            file = stream.file.takeIf { ok },
            timestamp = stream.message.timestamp,
            expiresAtMs = System.currentTimeMillis() + FINISHED_TTL_MS,
            startedAtMs = stream.startedAtMs,
            endedBySender = endedBySender,
            // A reopened stream continues from the finished file, now a single segment.
            segments = if (ok) listOf(RecordedSegment(stream.file, segments.first().firstVideoPtsUs)) else emptyList()
        )
        _events.tryEmit(
            LiveVideoEvent.Finished(
                peerID = stream.key.peerID,
                streamID = stream.key.streamID,
                isPrivate = stream.key.isPrivate,
                packets = stats.packets,
                bytes = stats.bytes,
                recoveredShards = stats.recoveredShards,
                videoUnits = stats.videoUnits,
                audioUnits = stats.audioUnits,
                skippedVideoUnits = stats.skippedVideoUnits,
                decodedFrames = stream.decoder?.framesDecoded ?: 0,
                meanLuma = stream.meanLuma,
                meanLatencyMs = if (stream.latencySamples == 0) 0L else stream.latencyTotalMs / stream.latencySamples,
                maxLatencyMs = stream.maxLatencyMs,
                path = stream.file.absolutePath.takeIf { ok },
                endedBySender = endedBySender
            )
        )
        publishInfo(force = true)
    }

    private fun cancelStream(stream: Stream, emit: Boolean) {
        if (streams.remove(stream.key) == null) return
        streamsByMessageId.remove(stream.message.id, stream)
        releaseLinkBoost(stream)
        stream.decoder?.stop()
        closeAudio(stream, playOut = false)
        stream.writer?.finish()
        removeBubble(stream)
        stream.file.delete()
        stream.earlierSegments.forEach { it.file.delete() }
        if (emit) {
            recordCanceledTerminal(stream.key, stream.message.id, stream.nickname, stream.message.timestamp, stream.startedAtMs)
            _events.tryEmit(LiveVideoEvent.Canceled(stream.key.peerID, stream.key.streamID, stream.key.isPrivate))
        }
        publishInfo(force = true)
    }

    /**
     * Applies a wire CANCELED packet to a stream that is not currently active: removes any
     * silence-closed replay and records a bounded terminal tombstone so late out-of-order media
     * packets cannot recreate the bubble.
     */
    private fun cancelInactiveStream(
        key: StreamKey,
        closed: FinishedStream?,
        nickname: String,
        timestampMs: Long
    ) {
        if (closed != null) {
            removeBubbleById(key.isPrivate, closed.messageID)
            closed.file?.delete()
            closed.segments.forEach { it.file.delete() }
            recordCanceledTerminal(key, closed.messageID, closed.nickname, closed.timestamp, closed.startedAtMs)
            _events.tryEmit(LiveVideoEvent.Canceled(key.peerID, key.streamID, key.isPrivate))
        } else {
            val now = System.currentTimeMillis()
            recordCanceledTerminal(key, "", nickname, Date(timestampMs), now)
        }
    }

    private fun recordCanceledTerminal(
        key: StreamKey,
        messageID: String,
        nickname: String,
        timestamp: Date,
        startedAtMs: Long
    ) {
        pruneFinished()
        finished[key] = FinishedStream(
            key = key,
            messageID = messageID,
            nickname = nickname,
            file = null,
            timestamp = timestamp,
            expiresAtMs = System.currentTimeMillis() + FINISHED_TTL_MS,
            startedAtMs = startedAtMs,
            endedBySender = true,
            segments = emptyList()
        )
    }

    private fun removeBubble(stream: Stream) = removeBubbleById(stream.key.isPrivate, stream.message.id)

    private fun removeBubbleById(isPrivate: Boolean, messageID: String) {
        if (messageID.isEmpty()) return
        if (isPrivate) {
            AppStateStore.removePrivateMessage(messageID, deleteFromStoreIfUnloaded = true)
        } else {
            AppStateStore.removePublicMessage(messageID)
        }
    }

    private fun publishInfo(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastInfoPublishMs < INFO_REFRESH_MS) return
        lastInfoPublishMs = now
        _activePublicStreamer.value = streams.values
            .firstOrNull { !it.key.isPrivate && !it.reconnecting }
            ?.nickname
        _live.value = streams.values.associate { stream ->
            val stats = stream.assembler.stats()
            val elapsed = (now - stream.startedAtMs).coerceAtLeast(1L)
            val config = stream.config
            stream.message.id to LiveVideoStreamInfo(
                messageID = stream.message.id,
                senderNickname = stream.nickname,
                width = config?.width ?: LiveVideoQuality.LOW.width,
                height = config?.height ?: LiveVideoQuality.LOW.height,
                hasAudio = config?.hasAudio == true,
                startedAtMs = stream.startedAtMs,
                receivedKbps = stream.receivedBytes * 8.0 / elapsed,
                loss = stats.recentLoss,
                waitingForKeyframe = stream.waitingForKeyframe || stats.needsKeyframe,
                frozen = stream.lastFrameMs != 0L && now - stream.lastFrameMs > FROZEN_AFTER_MS,
                reconnecting = stream.reconnecting
            )
        }
    }

    private fun acquireLinkBoost(stream: Stream) {
        if (stream.linkBoost == null) {
            // Only the link the stream arrives on needs to be fast; when the streamer is not a
            // direct neighbor the transport speeds up every link instead.
            stream.linkBoost = com.bitchat.android.mesh.LiveMediaLinkBoost.acquire(stream.key.peerID)
        }
    }

    private fun releaseLinkBoost(stream: Stream) {
        stream.linkBoost?.let(com.bitchat.android.mesh.LiveMediaLinkBoost::release)
        stream.linkBoost = null
    }

    private fun pruneFinished() {
        val now = System.currentTimeMillis()
        finished.entries.removeAll { it.value.expiresAtMs <= now }
        while (finished.size >= FINISHED_CAP) finished.remove(finished.keys.first())
    }

    private fun isVisible(isPrivate: Boolean, peerID: String): Boolean =
        appForeground &&
            visiblePrivate == isPrivate &&
            (!isPrivate || visiblePeerID == peerID)

    /** Video may keep playing on Info/Shared Media, while read state follows visible chat thread. */
    private fun shouldMarkPrivateRead(peerID: String): Boolean =
        AppStateStore.isViewingPrivateConversation(peerID)

    private fun liveDirectory(): File = File(context.cacheDir, "files/incoming").apply { mkdirs() }
}
