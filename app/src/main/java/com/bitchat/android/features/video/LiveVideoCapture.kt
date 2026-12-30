package com.bitchat.android.features.video

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.Image
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Destination for one live stream's packets. Calls come from the capture's sender thread. */
fun interface LiveVideoTarget {
    fun send(packet: ByteArray)

    /** Packets queued on the busiest outbound link (0 when unknown); drives congestion control. */
    fun backlog(): Int = 0

    /** Packets per second the route carries before any viewer has reported on it. */
    fun packetBudgetPerSecond(): Int = 24

    /** The one peer a private stream goes to; null for the public mesh. */
    val peerID: String? get() = null

    companion object {
        fun of(
            send: (ByteArray) -> Unit,
            backlog: () -> Int,
            packetBudget: () -> Int,
            peerID: String? = null
        ): LiveVideoTarget = object : LiveVideoTarget {
            override fun send(packet: ByteArray) = send(packet)
            override fun backlog(): Int = backlog()
            override fun packetBudgetPerSecond(): Int = packetBudget()
            override val peerID: String? = peerID
        }
    }
}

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

/** Live captures by stream, so a viewer's report finds the stream it is about. */
internal object LiveVideoSenders {
    private val active = java.util.concurrent.ConcurrentHashMap<String, LiveVideoCapture>()

    fun register(capture: LiveVideoCapture) {
        active[VideoBurstPacket.streamIDHex(capture.streamID)] = capture
    }

    fun unregister(capture: LiveVideoCapture) {
        active.remove(VideoBurstPacket.streamIDHex(capture.streamID), capture)
    }

    /** Hands a report to the capture it names; false when this phone streams nothing like it. */
    fun onFeedback(
        streamID: String,
        peerID: String,
        isPrivate: Boolean,
        feedback: VideoBurstPacket.Kind.Feedback
    ): Boolean = active[streamID]?.onFeedback(peerID, isPrivate, feedback) ?: false
}

/**
 * Encodes camera (or synthetic) pictures and microphone audio, streams them as
 * [VideoBurstPacket]s when [target] is set, and muxes the same pictures with AAC sound into an
 * MP4 (`video_<streamID>.mp4`) that the caller can send as the reliable final file.
 *
 * With a null [target] it only records, which is how short video clips are made; those stay
 * H.264 Baseline so every player opens them.
 */
class LiveVideoCapture(
    private val outputDirectory: File,
    private val target: LiveVideoTarget?,
    val quality: LiveVideoQuality,
    private val audioEnabled: Boolean,
    val streamID: ByteArray = VideoBurstPacket.makeStreamID(),
    /** Debug Mesh Lab feeds a moving test card and a tone so tests never capture the room. */
    private val synthetic: Boolean = false,
    private val encoderChoice: VideoEncoderChoice = VideoEncoderChoice.BEST,
    /** Opus for the live sound where the phone has an encoder; AAC otherwise. */
    private val preferOpus: Boolean = true,
    /** Debug Mesh Lab: the tone pauses every other second, as speech does. */
    private val syntheticTonePauses: Boolean = false,
    /** Opens the microphone, already recording, or throws. Null: a tone takes its place. */
    private val microphone: (() -> AudioRecord)? = if (synthetic) null else ::openMicrophone
) {
    companion object {
        private const val TAG = "LiveVideoCapture"
        internal const val MIN_VALID_DURATION_MS = 1_000L
        private const val UNIT_QUEUE_CAPACITY = 512
        private const val PACING_HEADROOM = 1.8
        private const val PACING_BURST_PACKETS = 6
        private const val SENDER_DRAIN_TIMEOUT_MS = 8_000L
        /** Packets older than this in the pacing queue are dropped: they would arrive stale. */
        private const val OUTBOUND_DEADLINE_MS = 1_200L
        private const val DEFAULT_PACKET_BUDGET = 24
        /** How far viewer reports may raise the packet rate above what the transport promised. */
        private const val MAX_PACKET_RATE_GAIN = 4
        private const val MAX_PACKET_RATE = 400
        /** A keyframe is expensive; viewers get at most one per this long by asking. */
        private const val KEYFRAME_REQUEST_INTERVAL_MS = 1_500L
        private const val SYNTHETIC_TONE_HZ = 440.0
        private const val SYNTHETIC_SOURCE_FPS = 30
        /** Sound in one audio unit: three 20 ms Opus packets share one entry header. */
        private const val AUDIO_UNIT_US = 60_000L
        private const val DEFAULT_CAMERA_PERIOD_NS = 33_333_333L

        fun fileNameFor(streamID: ByteArray): String = "video_${VideoBurstPacket.streamIDHex(streamID)}.mp4"
    }

    private class Report(val viewer: String, val feedback: VideoBurstPacket.Kind.Feedback)

    private val running = AtomicBoolean(false)
    private val senderRunning = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val framesOffered = AtomicInteger()
    private val framesEncoded = AtomicInteger()
    private val framesDropped = AtomicInteger()
    private val packetsSent = AtomicInteger()
    private val bytesSent = AtomicLong()
    private val encodeNanos = AtomicLong()
    private val congestionSkipped = AtomicInteger()
    private val maxBacklog = AtomicInteger()
    private val staleDropped = AtomicInteger()
    private val videoBytes = AtomicLong()
    private val audioBytes = AtomicLong()
    private val keyframes = AtomicInteger()
    private val silentAudioUnits = AtomicInteger()
    private val feedbackReports = AtomicInteger()
    private val keyframeRequests = AtomicInteger()
    private val reports = java.util.concurrent.ConcurrentLinkedQueue<Report>()
    @Volatile private var congestion = LiveVideoCongestionController(quality.videoBitrate)
    @Volatile private var effectiveFpsScale = 1.0
    private val units = LinkedBlockingQueue<LiveMediaUnit>(UNIT_QUEUE_CAPACITY)
    @Volatile private var config: LiveVideoConfig? = null
    @Volatile private var packetizer: VideoStreamPacketizer? = null

    private var encoder: VideoEncoder? = null
    @Volatile private var encoderName = ""
    private var aac: AacEncoder? = null
    private var opus: OpusEncoder? = null
    private var audioRecord: AudioRecord? = null
    private var writer: Mp4Writer? = null
    private var outputFile: File? = null
    private var startNs = 0L
    // Camera thread only: pictures are picked by the sensor's own clock.
    private var firstSensorNs = 0L
    private var firstSensorAtNs = 0L
    private var lastSensorNs = 0L
    private var lastAcceptedSensorNs = 0L
    private var cameraPeriodNs = DEFAULT_CAMERA_PERIOD_NS
    @Volatile private var endPacketDuration: Long? = null
    @Volatile private var canceledStream = false
    @Volatile private var stopRequestedNs = 0L
    private var boost: com.bitchat.android.mesh.LiveMediaLinkBoost.Hold? = null
    private var videoDrainThread: Thread? = null
    private var audioThread: Thread? = null
    private var syntheticThread: Thread? = null
    private var senderThread: Thread? = null

    /** Whether this capture has sound. Known once [start] returns: the microphone may not open. */
    @Volatile var hasAudio = false
        private set

    val isRunning: Boolean get() = running.get()
    val outputWidth: Int get() = quality.width
    val outputHeight: Int get() = quality.height

    fun setMuted(value: Boolean) = muted.set(value)

    fun elapsedMs(): Long = if (startNs == 0L) 0L else (System.nanoTime() - startNs) / 1_000_000L

    fun stats(): LiveVideoCaptureStats {
        val packets = packetizer
        val controller = congestion
        return LiveVideoCaptureStats(
            elapsedMs = elapsedMs(),
            framesOffered = framesOffered.get(),
            framesEncoded = framesEncoded.get(),
            framesDropped = framesDropped.get(),
            videoUnits = packets?.unitsEmitted(LiveVideoTrack.VIDEO) ?: 0,
            audioUnits = packets?.unitsEmitted(LiveVideoTrack.AUDIO) ?: 0,
            packetsSent = packetsSent.get(),
            parityPackets = packets?.parityPackets ?: 0,
            bytesSent = bytesSent.get(),
            meanEncodeMs = framesEncoded.get().takeIf { it > 0 }?.let { encodeNanos.get() / 1e6 / it } ?: 0.0,
            videoBitrate = controller.bitrate,
            congestionSkippedUnits = congestionSkipped.get(),
            congestionEpisodes = controller.skipEpisodes,
            maxBacklog = maxBacklog.get(),
            staleDropped = staleDropped.get(),
            videoCodec = config?.videoCodec ?: LiveVideoCodec.H264_ANNEX_B,
            audioCodec = config?.audioCodec ?: LiveVideoAudioCodec.NONE,
            encoderName = encoderName,
            videoBytes = videoBytes.get(),
            audioBytes = audioBytes.get(),
            keyframes = keyframes.get(),
            discardableUnits = packets?.discardableUnits ?: 0,
            silentAudioUnits = silentAudioUnits.get(),
            packetRate = controller.packetRate,
            feedbackReports = feedbackReports.get(),
            reportedDelayMs = controller.reportedDelayMs,
            keyframeRequests = keyframeRequests.get()
        )
    }

    /**
     * A viewer's report, from the mesh thread. A private stream listens to its one viewer
     * only; a public stream to any verified peer, since it cannot know who is watching.
     */
    internal fun onFeedback(peerID: String, isPrivate: Boolean, feedback: VideoBurstPacket.Kind.Feedback): Boolean {
        val sink = target ?: return false
        if (!running.get()) return false
        val viewer = sink.peerID
        if (isPrivate != (viewer != null) || (viewer != null && viewer != peerID)) return false
        if (reports.size < 64) reports.add(Report(peerID, feedback))
        return true
    }

    @SuppressLint("MissingPermission")
    fun start(): File? {
        if (running.get()) return outputFile
        return try {
            outputDirectory.mkdirs()
            val file = File(outputDirectory, fileNameFor(streamID))
            file.delete()
            outputFile = file
            val live = target != null
            val videoEncoder = VideoEncoder(
                quality.width,
                quality.height,
                quality.fps,
                quality.videoBitrate,
                quality.keyframeIntervalSeconds,
                choice = if (live) encoderChoice else VideoEncoderChoice.H264_BASELINE,
                temporalLayers = live
            )
            encoder = videoEncoder
            encoderName = videoEncoder.encoderName
            var audioCodec = LiveVideoAudioCodec.NONE
            if (audioEnabled) {
                // The file always gets AAC; the stream gets Opus when the phone can make it.
                aac = AacEncoder(quality.audioBitrate)
                audioCodec = LiveVideoAudioCodec.AAC_LC_16K_MONO
                if (live && preferOpus && OpusPackets.encoderAvailable()) {
                    opus = runCatching { OpusEncoder(quality.audioBitrate) }.getOrNull()
                    if (opus != null) audioCodec = LiveVideoAudioCodec.OPUS_16K_MONO
                }
                // Last, or what it hears while the encoders start would shift the sound.
                if (microphone != null && !startMicrophone(microphone)) {
                    aac?.release()
                    aac = null
                    opus?.release()
                    opus = null
                    audioCodec = LiveVideoAudioCodec.NONE
                }
            }
            hasAudio = aac != null
            // An audio track that never gets a sample can spoil the whole MP4, so leave it out.
            writer = Mp4Writer(file, hasAudio)
            val streamConfig = LiveVideoConfig(
                videoEncoder.videoCodec,
                quality.width,
                quality.height,
                quality.fps,
                quality.videoBitrate / 1_000,
                audioCodec,
                quality.fec.repairWindowMs
            )
            config = streamConfig
            packetizer = VideoStreamPacketizer(streamID, streamConfig, quality.fec)
            startNs = System.nanoTime()
            running.set(true)
            if (target != null) {
                // Only the links this stream uses are sped up: the peer's for a private stream.
                boost = com.bitchat.android.mesh.LiveMediaLinkBoost.acquire(target.peerID)
                LiveVideoSenders.register(this)
                senderRunning.set(true)
                senderThread = Thread(::senderLoop, "bitchat-video-sender").also(Thread::start)
            }
            videoDrainThread = Thread(::videoDrainLoop, "bitchat-video-encoder").also(Thread::start)
            if (hasAudio) audioThread = Thread(::audioLoop, "bitchat-video-audio").also(Thread::start)
            if (synthetic) syntheticThread = Thread(::syntheticLoop, "bitchat-video-synthetic").also(Thread::start)
            file
        } catch (error: Exception) {
            Log.w(TAG, "Live video capture unavailable: ${error.message}")
            running.set(false)
            senderRunning.set(false)
            releaseTransport()
            releaseCodecs()
            outputFile?.delete()
            outputFile = null
            null
        }
    }

    /**
     * Called from the camera analyzer thread; keeps the pictures the adapted frame rate asks for.
     *
     * Pictures are chosen and stamped by the sensor's clock, not by when the callback happened
     * to run: the callback jitters by tens of milliseconds, and a viewer that shows pictures at
     * their stamped times would reproduce that jitter as uneven motion.
     */
    fun offerFrame(image: Image, rotationDegrees: Int) {
        if (!running.get() || synthetic) return
        val sensorNs = image.timestamp.takeIf { it > 0L } ?: System.nanoTime()
        val ptsUs = acceptFrame(sensorNs) ?: return
        framesOffered.incrementAndGet()
        val source = runCatching { YuvSource.fromImage(image, rotationDegrees) }.getOrNull() ?: return
        encodeFrame(source, ptsUs)
    }

    /**
     * Decides whether the picture the sensor took at [sensorNs] is encoded; returns its stream
     * time in microseconds, or null to leave it out. A camera delivers pictures at its own
     * steady rate, so taking the first one at or after each interval yields every second, third
     * or fourth picture: an even rhythm at a rate the camera divides into.
     */
    private fun acceptFrame(sensorNs: Long): Long? {
        if (firstSensorNs == 0L) {
            firstSensorNs = sensorNs
            firstSensorAtNs = System.nanoTime() - startNs
        }
        if (lastSensorNs != 0L) {
            val period = sensorNs - lastSensorNs
            if (period <= 0L) return null
            if (period < 500_000_000L) cameraPeriodNs += (period - cameraPeriodNs) / 8
        }
        lastSensorNs = sensorNs
        val effectiveFps = (quality.fps * effectiveFpsScale).coerceAtLeast(2.0)
        val intervalNs = (1_000_000_000.0 / effectiveFps).toLong()
        // A tenth of a camera period of slack: the sensor's own spacing wobbles a little.
        if (lastAcceptedSensorNs != 0L && sensorNs - lastAcceptedSensorNs < intervalNs - cameraPeriodNs / 10) return null
        lastAcceptedSensorNs = sensorNs
        return ((firstSensorAtNs + (sensorNs - firstSensorNs)) / 1_000L).coerceAtLeast(0L)
    }

    fun requestKeyframe() {
        encoder?.requestKeyframe()
    }

    /** Stops capture. Returns the finalized MP4, or null when canceled or too short. */
    fun stop(canceled: Boolean): File? {
        stopRequestedNs = System.nanoTime()
        val wasRunning = running.getAndSet(false)
        if (wasRunning) {
            runCatching { audioRecord?.stop() }
            runCatching { syntheticThread?.join(2_000L) }
            runCatching { audioThread?.join(3_000L) }
            runCatching { encoder?.signalEndOfStream() }
            runCatching { videoDrainThread?.join(3_000L) }
        }
        syntheticThread = null
        audioThread = null
        videoDrainThread = null
        val durationMs = elapsedMs()
        val writerOk = writer?.finish() == true
        // Keep the live stream's END/CANCELED wire outcome independent of local MP4 muxer health,
        // so a sender storage or muxer failure never makes viewers delete their own valid recording.
        val streamValid = !canceled && durationMs >= MIN_VALID_DURATION_MS
        val fileValid = streamValid && writerOk
        if (target != null) {
            if (streamValid) endPacketDuration = durationMs else canceledStream = true
            senderRunning.set(false)
            runCatching { senderThread?.join(SENDER_DRAIN_TIMEOUT_MS) }
            if (senderThread?.isAlive == true) senderThread?.interrupt()
            senderThread = null
        }
        releaseTransport()
        releaseCodecs()
        val file = outputFile
        outputFile = null
        if (!fileValid) {
            file?.delete()
            return null
        }
        return file
    }

    private fun encodeFrame(source: YuvSource, ptsUs: Long) {
        val videoEncoder = encoder ?: return
        val started = System.nanoTime()
        val queued = runCatching { videoEncoder.encode(source, ptsUs, timeoutUs = 5_000L) }.getOrDefault(false)
        if (queued) {
            encodeNanos.addAndGet(System.nanoTime() - started)
            framesEncoded.incrementAndGet()
        } else {
            framesDropped.incrementAndGet()
        }
    }

    private fun videoDrainLoop() {
        val videoEncoder = encoder ?: return
        try {
            var ended = false
            while (!ended) {
                ended = videoEncoder.drain(10_000L) { frame ->
                    val mp4 = writer
                    if (mp4 != null) {
                        videoEncoder.outputFormat?.let(mp4::setVideoFormat)
                        mp4.writeVideo(frame.annexB, frame.ptsUs, frame.keyframe)
                    }
                    if (target != null) {
                        val data = videoEncoder.withParameterSets(frame)
                        val unit = LiveMediaUnit(
                            LiveVideoTrack.VIDEO,
                            frame.ptsUs / 1_000L,
                            frame.keyframe,
                            data,
                            discardable = !frame.keyframe &&
                                LiveVideoBitstream.isDiscardable(videoEncoder.videoCodec, data)
                        )
                        videoBytes.addAndGet(data.size.toLong())
                        if (frame.keyframe) keyframes.incrementAndGet()
                        if (!units.offer(unit)) Log.w(TAG, "Unit queue full; dropping video frame")
                    }
                }
                // After stop, give the encoder two seconds to deliver end-of-stream.
                val stopNs = stopRequestedNs
                if (!running.get() && stopNs != 0L && System.nanoTime() - stopNs > 2_000_000_000L) break
            }
        } catch (error: Exception) {
            Log.w(TAG, "Video encoder stopped: ${error.message}")
        }
    }

    /** False on a device without a working microphone, where the pictures are still worth having. */
    private fun startMicrophone(open: () -> AudioRecord): Boolean = try {
        audioRecord = open()
        true
    } catch (error: Exception) {
        Log.w(TAG, "No microphone; recording without sound: ${error.message}")
        false
    }

    private fun audioLoop() {
        val fileEncoder = aac ?: return
        val liveEncoder = opus
        val pcm = ShortArray(OpusEncoder.FRAME_SAMPLES)
        val frameNs = pcm.size * 1_000_000_000L / LiveAudio.SAMPLE_RATE
        val offsetUs = (System.nanoTime() - startNs) / 1_000L
        var totalSamples = 0L
        var nextSyntheticNs = System.nanoTime() + frameNs
        // A steady test tone is exactly what the gate takes for a room's hum, so the lab
        // gates only the tone that pauses.
        val gate = if (liveEncoder != null && (microphone != null || syntheticTonePauses)) LiveAudioGate() else null
        /** Whether each 20 ms frame given to the Opus encoder is worth sending, oldest first. */
        val worthSending = ArrayDeque<Boolean>()
        val unitPackets = ArrayList<ByteArray>(LiveAudioFrames.MAX_PACKETS_PER_UNIT)
        var unitStartUs = 0L
        var unitUs = 0L
        var unitWorthSending = false
        var liveOutUs = 0L
        fun offerLive(data: ByteArray, ptsUs: Long) {
            audioBytes.addAndGet(data.size.toLong())
            if (!units.offer(LiveMediaUnit(LiveVideoTrack.AUDIO, ptsUs / 1_000L, false, data))) {
                Log.w(TAG, "Unit queue full; dropping audio frame")
            }
        }
        val emitFile: (ByteArray, Long) -> Unit = { frame, ptsUs ->
            writer?.writeAudio(frame, ptsUs)
            // Without an Opus encoder the stream carries the file's AAC frames.
            if (target != null && liveEncoder == null) offerLive(frame, ptsUs)
        }
        val emitLive: (ByteArray, Long) -> Unit = { packet, _ ->
            val packetUs = OpusPackets.durationUs(packet).takeIf { it > 0L } ?: 20_000L
            var wanted = false
            repeat((packetUs / 20_000L).toInt().coerceAtLeast(1)) {
                wanted = (worthSending.removeFirstOrNull() ?: true) || wanted
            }
            if (unitPackets.isEmpty()) unitStartUs = offsetUs + liveOutUs
            liveOutUs += packetUs
            if (packet.size <= 0xFF) {
                unitPackets += packet
                unitWorthSending = unitWorthSending || wanted
            }
            unitUs += packetUs
            if (unitUs >= AUDIO_UNIT_US || unitPackets.size >= LiveAudioFrames.MAX_PACKETS_PER_UNIT) {
                if (unitWorthSending) {
                    LiveAudioFrames.pack(unitPackets)?.let { offerLive(it, unitStartUs) }
                } else {
                    silentAudioUnits.incrementAndGet()
                }
                unitPackets.clear()
                unitUs = 0L
                unitWorthSending = false
            }
        }
        try {
            while (running.get()) {
                val read = if (microphone == null) {
                    val wait = nextSyntheticNs - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
                    nextSyntheticNs += frameNs
                    val paused = syntheticTonePauses && (totalSamples / LiveAudio.SAMPLE_RATE) % 2 == 1L
                    pcm.indices.forEach { index ->
                        val phase = 2.0 * PI * SYNTHETIC_TONE_HZ * (totalSamples + index) / LiveAudio.SAMPLE_RATE
                        pcm[index] = if (paused) 0 else (sin(phase) * 6_000).roundToInt().toShort()
                    }
                    pcm.size
                } else {
                    audioRecord?.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING) ?: break
                }
                if (read <= 0) continue
                if (muted.get()) pcm.fill(0, 0, read)
                val ptsUs = offsetUs + totalSamples * 1_000_000L / LiveAudio.SAMPLE_RATE
                totalSamples += read
                fileEncoder.encode(pcm, read, ptsUs, endOfStream = false, onFrame = emitFile)
                if (liveEncoder != null && target != null) {
                    worthSending.addLast(gate?.pass(LiveAudio.level(pcm, read)) ?: true)
                    liveEncoder.encode(pcm, read, ptsUs, endOfStream = false, onPacket = emitLive)
                }
            }
            val ptsUs = offsetUs + totalSamples * 1_000_000L / LiveAudio.SAMPLE_RATE
            fileEncoder.encode(pcm, 0, ptsUs, endOfStream = true, onFrame = emitFile)
            if (liveEncoder != null && target != null) {
                liveEncoder.encode(pcm, 0, ptsUs, endOfStream = true, onPacket = emitLive)
                if (unitPackets.isNotEmpty() && unitWorthSending) {
                    LiveAudioFrames.pack(unitPackets)?.let { offerLive(it, unitStartUs) }
                }
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Audio capture stopped: ${error.message}")
        }
    }

    private fun syntheticLoop() {
        val pattern = SyntheticVideoPattern(quality.width, quality.height)
        // Pictures come at a camera's rate and pass through the same choice a camera's do.
        val sourceIntervalNs = 1_000_000_000L / SYNTHETIC_SOURCE_FPS
        val began = System.nanoTime()
        var tick = 0L
        try {
            while (running.get()) {
                val sensorNs = began + tick * sourceIntervalNs
                val wait = sensorNs - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
                tick++
                val ptsUs = acceptFrame(sensorNs) ?: continue
                framesOffered.incrementAndGet()
                // The card moves with time, not with how many pictures were kept.
                val index = ((sensorNs - began) * quality.fps / 1_000_000_000L).toInt()
                encodeFrame(pattern.frame(index), ptsUs)
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun senderLoop() {
        val sink = target ?: return
        val packets = packetizer ?: return
        // The pacer never sends faster than the controller's packet rate, so the queue in front
        // of it is ours to observe; the queues behind it, deep in the Bluetooth stack, are not,
        // and for those the controller relies on what viewers report.
        val totalBitrate = if (hasAudio) quality.totalBitrate else quality.videoBitrate
        val presetBytesPerSecond = totalBitrate / 8.0 * (1.0 + quality.fec.parityRatio) * PACING_HEADROOM
        fun budget() = runCatching { sink.packetBudgetPerSecond() }.getOrDefault(DEFAULT_PACKET_BUDGET).coerceAtLeast(4)
        fun highWater(rate: Double) = (rate * 6 / 10).toInt().coerceIn(6, 16)
        fun skipWater(rate: Double) = (rate * 3 / 2).toInt().coerceIn(18, 30)
        val promised = budget()
        val controller = LiveVideoCongestionController(
            maxBitrate = quality.videoBitrate,
            highWater = highWater(promised.toDouble()),
            skipWater = skipWater(promised.toDouble()),
            initialPacketRate = promised,
            maxPacketRate = (promised * MAX_PACKET_RATE_GAIN).coerceAtMost(maxOf(MAX_PACKET_RATE, promised)),
            otherBitrate = if (hasAudio) quality.audioBitrate else 0,
            parityRatio = quality.fec.parityRatio
        )
        congestion = controller
        var packetsPerSecond = controller.packetRate
        var bytesPerSecond = minOf(presetBytesPerSecond, packetsPerSecond * VideoBurstPacket.MAX_PACKET_BYTES)
        val byteBurst = PACING_BURST_PACKETS * VideoBurstPacket.MAX_PACKET_BYTES.toDouble()
        var byteTokens = byteBurst
        var packetTokens = PACING_BURST_PACKETS.toDouble()
        var lastRefill = System.nanoTime()
        data class QueuedPacket(val queuedAtMs: Long, val data: ByteArray, val isControl: Boolean, val isParity: Boolean)
        val outbound = ArrayDeque<QueuedPacket>()
        fun nowMs() = (System.nanoTime() - startNs) / 1_000_000L
        fun enqueue(queued: List<ByteArray>, isControl: Boolean = false) {
            val now = nowMs()
            queued.forEach { bytes ->
                val isParity = !isControl && VideoBurstPacket.priorityOf(bytes) == VideoBurstPacket.PRIORITY_PARITY
                outbound.addLast(QueuedPacket(now, bytes, isControl, isParity))
            }
        }
        /** Under queue pressure, shed queued parity first so source shards never expire. */
        fun shedParityIfCongested(highWater: Int) {
            if (outbound.size < highWater) return
            val iter = outbound.iterator()
            while (iter.hasNext() && outbound.size >= highWater) {
                if (iter.next().isParity) {
                    iter.remove()
                    staleDropped.incrementAndGet()
                }
            }
        }
        /** Sends what the token buckets allow; returns ms until the next send is possible. */
        fun drainPaced(): Long {
            while (outbound.isNotEmpty()) {
                val item = outbound.first()
                // Always drop stale media packets past deadline (even during the final drain), while
                // preserving control packets (START/END/CANCELED) so receivers close cleanly.
                if (!item.isControl && nowMs() - item.queuedAtMs > OUTBOUND_DEADLINE_MS) {
                    outbound.removeFirst()
                    staleDropped.incrementAndGet()
                    continue
                }
                val now = System.nanoTime()
                val elapsed = (now - lastRefill) / 1e9
                lastRefill = now
                byteTokens = minOf(byteBurst, byteTokens + elapsed * bytesPerSecond)
                packetTokens = minOf(PACING_BURST_PACKETS.toDouble(), packetTokens + elapsed * packetsPerSecond)
                if (byteTokens < item.data.size || packetTokens < 1.0) {
                    val byteWait = (item.data.size - byteTokens).coerceAtLeast(0.0) / bytesPerSecond
                    val packetWait = (1.0 - packetTokens).coerceAtLeast(0.0) / packetsPerSecond
                    return (maxOf(byteWait, packetWait) * 1_000).toLong().coerceIn(1L, 50L)
                }
                byteTokens -= item.data.size
                packetTokens -= 1.0
                outbound.removeFirst()
                runCatching { sink.send(item.data) }
                packetsSent.incrementAndGet()
                bytesSent.addAndGet(item.data.size.toLong())
            }
            return 20L
        }
        var lastCongestionCheck = 0L
        val sentHistory = ArrayDeque<LongArray>()
        var awaitingKeyframe = false
        var lastKeyframeRequestMs = Long.MIN_VALUE / 2
        var lastKeyframeMs = Long.MIN_VALUE / 2
        fun askForKeyframe(now: Long) {
            // One was just sent or asked for: a second would only cost airtime.
            if (now - lastKeyframeRequestMs < KEYFRAME_REQUEST_INTERVAL_MS ||
                now - lastKeyframeMs < KEYFRAME_REQUEST_INTERVAL_MS
            ) return
            lastKeyframeRequestMs = now
            keyframeRequests.incrementAndGet()
            encoder?.requestKeyframe()
        }
        fun admit(unit: LiveMediaUnit, now: Long): Boolean {
            if (unit.track != LiveVideoTrack.VIDEO) return true
            if (unit.keyframe && !controller.skipping) {
                awaitingKeyframe = false
                lastKeyframeMs = now
                return true
            }
            // While the link is far behind (and until a fresh keyframe once it drains) video is
            // dropped at the source: queued deltas would only arrive stale. Audio keeps flowing.
            if (controller.skipping || awaitingKeyframe) {
                congestionSkipped.incrementAndGet()
                return false
            }
            // A queue that is filling up loses the pictures nothing depends on first.
            if (unit.discardable && outbound.size >= highWater(packetsPerSecond)) {
                congestionSkipped.incrementAndGet()
                return false
            }
            return true
        }
        try {
            enqueue(packets.start(), isControl = true)
            var wait = 0L
            while (senderRunning.get() || units.isNotEmpty()) {
                val unit = units.poll(wait.coerceIn(1L, 20L), TimeUnit.MILLISECONDS)
                val now = nowMs()
                while (true) {
                    val report = reports.poll() ?: break
                    feedbackReports.incrementAndGet()
                    val feedback = report.feedback
                    controller.onFeedback(report.viewer, feedback.queueDelayMs, feedback.received, feedback.expected, now)
                    if (feedback.needsKeyframe && !controller.skipping) askForKeyframe(now)
                }
                if (now - lastCongestionCheck >= 250L) {
                    lastCongestionCheck = now
                    val linkBacklog = runCatching { sink.backlog() }.getOrDefault(0)
                    val backlog = maxOf(linkBacklog, outbound.size)
                    maxBacklog.accumulateAndGet(backlog, ::maxOf)
                    // Packets sent over the last second, from the counts of the last few checks.
                    sentHistory.addLast(longArrayOf(now, packetsSent.get().toLong()))
                    while (sentHistory.size > 5) sentHistory.removeFirst()
                    val oldest = sentHistory.first()
                    val sentRate = if (now - oldest[0] >= 750L) {
                        (packetsSent.get() - oldest[1]) * 1_000.0 / (now - oldest[0])
                    } else {
                        -1.0
                    }
                    val decision = controller.onBacklog(backlog, now, sentRate)
                    packetsPerSecond = decision.packetRate
                    bytesPerSecond = minOf(presetBytesPerSecond, packetsPerSecond * VideoBurstPacket.MAX_PACKET_BYTES)
                    controller.updateWatermarks(highWater(packetsPerSecond), skipWater(packetsPerSecond))
                    encoder?.setBitrate(decision.bitrate)
                    effectiveFpsScale = decision.fpsScale
                    packets.parityScale = decision.parityScale
                    if (decision.parityScale <= 0.0) shedParityIfCongested(highWater(packetsPerSecond))
                    if (decision.skipVideo) awaitingKeyframe = true
                    if (decision.requestKeyframe || (awaitingKeyframe && !decision.skipVideo) || packets.needsKeyframe) {
                        askForKeyframe(now)
                    }
                }
                if (unit != null && unit.data.isNotEmpty() && admit(unit, now)) enqueue(packets.add(unit, now))
                enqueue(packets.tick(nowMs()))
                wait = drainPaced()
            }
            val duration = endPacketDuration
            if (duration != null && !canceledStream) {
                val tail = packets.finish(duration, nowMs())
                // Last 3 packets are END copies; keep them marked as control so they are never dropped.
                val endStart = (tail.size - 3).coerceAtLeast(0)
                if (endStart > 0) enqueue(tail.subList(0, endStart), isControl = false)
                enqueue(tail.subList(endStart, tail.size), isControl = true)
            } else {
                packets.cancel()?.let { enqueue(listOf(it), isControl = true) }
            }
            val deadline = System.nanoTime() + SENDER_DRAIN_TIMEOUT_MS * 1_000_000L
            while (outbound.isNotEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(drainPaced().coerceAtMost(20L))
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Live video sender stopped: ${error.message}")
        }
    }

    private fun releaseTransport() {
        LiveVideoSenders.unregister(this)
        boost?.let(com.bitchat.android.mesh.LiveMediaLinkBoost::release)
        boost = null
    }

    private fun releaseCodecs() {
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        encoder?.release()
        encoder = null
        aac?.release()
        aac = null
        opus?.release()
        opus = null
    }
}

@SuppressLint("MissingPermission")
private fun openMicrophone(): AudioRecord {
    val minBuffer = AudioRecord.getMinBufferSize(
        AacEncoder.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT
    )
    if (minBuffer <= 0) error("AudioRecord buffer unavailable: $minBuffer")
    val record = AudioRecord(
        MediaRecorder.AudioSource.CAMCORDER,
        AacEncoder.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        max(minBuffer * 4, AacEncoder.SAMPLES_PER_FRAME * 16)
    )
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        error("AudioRecord did not initialize")
    }
    try {
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) error("AudioRecord did not start")
    } catch (error: Exception) {
        record.release()
        throw error
    }
    return record
}
