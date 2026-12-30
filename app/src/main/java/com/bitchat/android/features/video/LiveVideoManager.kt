package com.bitchat.android.features.video

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.Surface
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.mesh.incoming.LiveVideoIngress
import com.bitchat.android.mesh.incoming.LiveVideoSink
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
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
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Receiver for live video: bounded per-stream assembly, decoding for the bubble/full-screen
 * viewer, optional audio, a locally reconstructed MP4, and replacement by the sender's
 * finalized file. Mirrors [com.bitchat.android.features.voice.LiveVoiceManager].
 */
class LiveVideoManager private constructor(private val context: Context) : LiveVideoSink {
    companion object {
        private const val TAG = "LiveVideoManager"
        private const val MAX_CONCURRENT_STREAMS = 4
        /** Silence after which a stream shows as reconnecting (it stays open). */
        private const val QUIET_AFTER_MS = 4_000L
        /** Silence after which a stream without END is closed; later packets reopen it. */
        private const val DEFAULT_RECONNECT_WINDOW_MS = 90_000L
        private const val TICK_MS = 50L
        private const val INFO_REFRESH_MS = 500L
        private const val FINISHED_TTL_MS = 30 * 60 * 1_000L
        private const val FINISHED_CAP = 16

        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: LiveVideoManager? = null

        fun getInstance(context: Context): LiveVideoManager = instance ?: synchronized(this) {
            instance ?: LiveVideoManager(context.applicationContext).also {
                instance = it
                LiveVideoIngress.sink = it
            }
        }

        /** Whether [fileName] is a recording that is still being written while its stream runs. */
        fun isPartialRecording(fileName: String): Boolean = LiveVideoRecordings.isPartial(fileName)

        fun streamIDFromVideoFileName(fileName: String): String? = LiveVideoRecordings.streamID(fileName)
    }

    /** Debug hooks shorten this to exercise reopening a closed stream. */
    @Volatile var reconnectWindowMs: Long = DEFAULT_RECONNECT_WINDOW_MS

    private val traces = LiveVideoPlayoutTraces()
    /** Mesh Lab turns this on to record playout timing; see [playoutTrace]. */
    var traceEnabled: Boolean by traces::enabled

    fun playoutTrace(streamID: String): LiveVideoPlayoutTrace? = traces.find(streamID)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val streams = linkedMapOf<VideoStreamKey, LiveVideoStream>()
    private val streamsByMessageId = ConcurrentHashMap<String, LiveVideoStream>()
    private val finished = linkedMapOf<VideoStreamKey, FinishedVideoStream>()
    private val rows = LiveVideoRows()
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

    fun attachSurface(messageID: String, surface: Surface) {
        streamsByMessageId[messageID]?.attachSurface(surface)
    }

    fun detachSurface(messageID: String, surface: Surface) {
        streamsByMessageId[messageID]?.detachSurface(surface)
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
        val key = VideoStreamKey(peerID, isPrivate, streamHex)
        var stream = streams[key]
        if (stream == null) {
            val closed = finished[key]
            // A stream the sender ended or canceled stays closed; one closed by silence reopens in place.
            if (closed?.endedBySender == true) return true
            if (kind == VideoBurstPacket.Kind.Canceled) {
                cancelInactiveStream(key, closed, nickname, timestampMs)
                return true
            }
            if (kind is VideoBurstPacket.Kind.End) return true
            if (rows.refuses(key)) return true
            if (streams.size >= MAX_CONCURRENT_STREAMS) return false
            stream = if (closed != null) reopenStream(closed) else createStream(key, nickname, timestampMs)
            streams[key] = stream
            streamsByMessageId[stream.message.id] = stream
            _events.tryEmit(LiveVideoEvent.Started(peerID, streamHex, isPrivate))
            ensureTicking()
        }
        // Deduplicate cross-transport copies and reject stale multi-second relay echoes.
        if (!stream.wireSequences.markIfNew(packet.sequence)) {
            return true
        }
        val now = System.currentTimeMillis()
        val mono = LiveVideoStream.monoMs()
        stream.onPacket(packet, nowMs = now, monoMs = mono, sentAtMs = timestampMs)
        if (stream.reconnecting) {
            stream.reconnecting = false
            stream.acquireLinkBoost()
            publishInfo(force = true)
        }
        if (!stream.receive(payload.size, now)) {
            Log.w(TAG, "Dropping over-quota live video stream")
            finalizeStream(stream, endedBySender = true)
            return false
        }
        stream.recordArrival(now, sentAtMs = timestampMs)
        handleOutputs(stream, stream.assembler.onPacket(packet, payload.size, mono))
        return true
    }

    @Synchronized
    override fun absorbFinalizedVideo(message: BitchatMessage): Boolean {
        if (message.type != BitchatMessageType.Video) return false
        val streamID = streamIDFromVideoFileName(File(message.content).name) ?: return false
        val peerID = message.senderPeerID ?: return false
        val key = VideoStreamKey(peerID, message.isPrivate, streamID)
        streams[key]?.let(::finalizeStream)
        pruneFinished()
        val done = finished[key] ?: return false
        val replacement = message.copy(
            id = done.messageID,
            timestamp = done.timestamp,
            sender = done.nickname,
            senderPeerID = peerID,
            isPrivate = message.isPrivate
        )
        rows.replaceWithFinal(key, replacement, arrivedID = message.id)
        done.file?.delete()
        finished.remove(key)
        _events.tryEmit(LiveVideoEvent.Absorbed(peerID, streamID, message.isPrivate, message.content))
        return true
    }

    @Synchronized
    fun reset() {
        streams.values.toList().forEach { cancelStream(it, emit = false) }
        finished.clear()
        publishInfo(force = true)
    }

    private fun createStream(key: VideoStreamKey, nickname: String, timestampMs: Long): LiveVideoStream {
        val file = File(liveDirectory(), LiveVideoRecordings.partialName(key))
        file.delete()
        val message = rows.message(key, UUID.randomUUID().toString().uppercase(), nickname, file, Date(timestampMs))
        val stream = LiveVideoStream(
            key, nickname, message, file, System.currentTimeMillis(), trace = traces.recorderFor(key.streamID)
        )
        open(stream)
        rows.add(key, message)
        return stream
    }

    /** Continues a stream that was closed by silence: same bubble, a new recording segment. */
    private fun reopenStream(closed: FinishedVideoStream): LiveVideoStream {
        finished.remove(closed.key)
        val key = closed.key
        val file = File(liveDirectory(), LiveVideoRecordings.partialName(key, closed.segments.size + 1))
        file.delete()
        val message = rows.message(key, closed.messageID, closed.nickname, file, closed.timestamp)
        val stream = LiveVideoStream(
            key, closed.nickname, message, file, closed.startedAtMs, closed.segments, traces.recorderFor(key.streamID)
        )
        open(stream)
        rows.reopen(key, message)
        return stream
    }

    private fun open(stream: LiveVideoStream) {
        // Watching (and relaying) a stream wants the fast link interval too.
        stream.acquireLinkBoost()
        // Publish live state before the message so the bubble never flashes as a broken file.
        streams[stream.key] = stream
        streamsByMessageId[stream.message.id] = stream
        publishInfo(force = true)
    }

    private fun handleOutputs(stream: LiveVideoStream, outputs: List<LiveVideoOutput>) {
        for (output in outputs) {
            when (output) {
                is LiveVideoOutput.Config -> onConfig(stream, output.config)
                is LiveVideoOutput.Video -> onVideo(stream, output)
                is LiveVideoOutput.Audio -> stream.playAndRecord(output)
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
    private fun finishAfterPlayout(stream: LiveVideoStream) {
        if (stream.finishAtMonoMs != null) return
        if (!appForeground || !stream.waitForPlayout(LiveVideoStream.monoMs())) {
            finalizeStream(stream, endedBySender = true)
        }
    }

    private fun onConfig(stream: LiveVideoStream, config: LiveVideoConfig) {
        stream.configure(config)
        updateAudio(stream)
        publishInfo(force = true)
    }

    private fun onVideo(stream: LiveVideoStream, unit: LiveVideoOutput.Video) {
        val config = stream.config ?: return
        stream.record(unit, config)
        // Nobody sees pictures in the background; keep recording but skip the decode work.
        if (appForeground) stream.decode(unit) else stream.skipDecoding()
    }

    private fun updateAudio(stream: LiveVideoStream) {
        stream.updateAudio {
            appForeground &&
                LiveVoicePreferences.isEnabled(context) &&
                isVisible(stream.key.isPrivate, stream.key.peerID) &&
                stream.message.id !in _mutedStreams.value
        }
    }

    private fun ensureTicking() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val keepGoing = synchronized(this@LiveVideoManager) {
                    val now = System.currentTimeMillis()
                    val mono = LiveVideoStream.monoMs()
                    streams.values.toList().forEach { onTick(it, now, mono) }
                    publishInfo(force = false)
                    streams.isNotEmpty()
                }
                if (!keepGoing) break
            }
        }
    }

    private fun onTick(stream: LiveVideoStream, now: Long, mono: Long) {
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
                stream.releaseLinkBoost()
                handleOutputs(stream, stream.assembler.drain())
                publishInfo(force = true)
            }
            else -> {
                handleOutputs(stream, stream.assembler.onTick(mono))
                if (streams[stream.key] === stream) stream.reportIfDue(mono)
            }
        }
    }

    private fun finalizeStream(stream: LiveVideoStream, endedBySender: Boolean = true) {
        if (streams.remove(stream.key) == null) return
        streamsByMessageId.remove(stream.message.id, stream)
        stream.releaseLinkBoost()
        stream.finishPlayback()
        val stats = stream.assembler.stats()
        val segments = stream.earlierSegments + listOfNotNull(stream.finishRecording())
        val ok = segments.isNotEmpty()
        if (!ok) {
            stream.decoder?.stop()
            rows.remove(stream.key, stream.message.id)
            stream.file.delete()
        } else {
            stream.file = LiveVideoRecordings.finish(stream.key, segments, stream.file.parentFile)
            rows.showRecording(stream.key, stream.message.copy(content = stream.file.absolutePath))
        }
        pruneFinished()
        finished[stream.key] = FinishedVideoStream(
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
                meanLatencyMs = stream.meanLatencyMs,
                maxLatencyMs = stream.maxLatencyMs,
                path = stream.file.absolutePath.takeIf { ok },
                endedBySender = endedBySender
            )
        )
        publishInfo(force = true)
    }

    private fun cancelStream(stream: LiveVideoStream, emit: Boolean) {
        if (streams.remove(stream.key) == null) return
        streamsByMessageId.remove(stream.message.id, stream)
        stream.releaseLinkBoost()
        stream.stopPlayback()
        stream.finishRecording()
        rows.remove(stream.key, stream.message.id)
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
        key: VideoStreamKey,
        closed: FinishedVideoStream?,
        nickname: String,
        timestampMs: Long
    ) {
        if (closed != null) {
            rows.remove(key, closed.messageID)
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
        key: VideoStreamKey,
        messageID: String,
        nickname: String,
        timestamp: Date,
        startedAtMs: Long
    ) {
        pruneFinished()
        finished[key] = FinishedVideoStream(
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

    private fun publishInfo(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastInfoPublishMs < INFO_REFRESH_MS) return
        lastInfoPublishMs = now
        _activePublicStreamer.value = streams.values
            .firstOrNull { !it.key.isPrivate && !it.reconnecting }
            ?.nickname
        _live.value = streams.values.associate { it.message.id to it.info(now) }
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

    private fun liveDirectory(): File = File(context.cacheDir, "files/incoming").apply { mkdirs() }
}
