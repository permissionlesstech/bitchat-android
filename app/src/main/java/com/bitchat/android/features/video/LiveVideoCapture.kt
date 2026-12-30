package com.bitchat.android.features.video

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.Image
import android.media.MediaRecorder
import android.util.Log
import com.bitchat.android.mesh.LiveMediaLinkBoost
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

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
    private val syntheticTonePauses: Boolean = false
) {
    companion object {
        private const val TAG = "LiveVideoCapture"
        internal const val MIN_VALID_DURATION_MS = 1_000L
        private const val SYNTHETIC_TONE_HZ = 440.0
        private const val SYNTHETIC_SOURCE_FPS = 30
        /** Sound in one audio unit: three 20 ms Opus packets share one entry header. */
        private const val AUDIO_UNIT_US = 60_000L
        private const val DEFAULT_CAMERA_PERIOD_NS = 33_333_333L

        fun fileNameFor(streamID: ByteArray): String = "video_${VideoBurstPacket.streamIDHex(streamID)}.mp4"
    }

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val framesOffered = AtomicInteger()
    private val framesEncoded = AtomicInteger()
    private val framesDropped = AtomicInteger()
    private val encodeNanos = AtomicLong()
    private val videoBytes = AtomicLong()
    private val audioBytes = AtomicLong()
    private val keyframes = AtomicInteger()
    private val silentAudioUnits = AtomicInteger()
    @Volatile private var config: LiveVideoConfig? = null
    @Volatile private var packetizer: VideoStreamPacketizer? = null
    /** Set from the start of a live stream on; kept after the end for [stats]. */
    @Volatile private var sender: LiveVideoSender? = null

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
    @Volatile private var stopRequestedNs = 0L
    private var boost: LiveMediaLinkBoost.Hold? = null
    private var videoDrainThread: Thread? = null
    private var audioThread: Thread? = null
    private var syntheticThread: Thread? = null

    val isRunning: Boolean get() = running.get()
    val outputWidth: Int get() = quality.width
    val outputHeight: Int get() = quality.height

    fun setMuted(value: Boolean) = muted.set(value)

    fun elapsedMs(): Long = if (startNs == 0L) 0L else (System.nanoTime() - startNs) / 1_000_000L

    fun stats(): LiveVideoCaptureStats {
        val packets = packetizer
        val live = sender
        return LiveVideoCaptureStats(
            elapsedMs = elapsedMs(),
            framesOffered = framesOffered.get(),
            framesEncoded = framesEncoded.get(),
            framesDropped = framesDropped.get(),
            videoUnits = packets?.unitsEmitted(LiveVideoTrack.VIDEO) ?: 0,
            audioUnits = packets?.unitsEmitted(LiveVideoTrack.AUDIO) ?: 0,
            packetsSent = live?.packetsSent?.get() ?: 0,
            parityPackets = packets?.parityPackets ?: 0,
            bytesSent = live?.bytesSent?.get() ?: 0L,
            meanEncodeMs = framesEncoded.get().takeIf { it > 0 }?.let { encodeNanos.get() / 1e6 / it } ?: 0.0,
            videoBitrate = live?.controller?.bitrate ?: quality.videoBitrate,
            congestionSkippedUnits = live?.congestionSkipped?.get() ?: 0,
            congestionEpisodes = live?.controller?.skipEpisodes ?: 0,
            maxBacklog = live?.maxBacklog?.get() ?: 0,
            staleDropped = live?.staleDropped?.get() ?: 0,
            videoCodec = config?.videoCodec ?: LiveVideoCodec.H264_ANNEX_B,
            audioCodec = config?.audioCodec ?: LiveVideoAudioCodec.NONE,
            encoderName = encoderName,
            videoBytes = videoBytes.get(),
            audioBytes = audioBytes.get(),
            keyframes = keyframes.get(),
            discardableUnits = packets?.discardableUnits ?: 0,
            silentAudioUnits = silentAudioUnits.get(),
            packetRate = live?.controller?.packetRate ?: 0.0,
            feedbackReports = live?.feedbackReports?.get() ?: 0,
            reportedDelayMs = live?.controller?.reportedDelayMs ?: -1,
            keyframeRequests = live?.keyframeRequests?.get() ?: 0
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
        sender?.onFeedback(peerID, feedback)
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
            writer = Mp4Writer(file, audioEnabled)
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
                if (!synthetic) audioRecord = openMicrophone()
            }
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
            val packets = VideoStreamPacketizer(streamID, streamConfig, quality.fec)
            packetizer = packets
            startNs = System.nanoTime()
            running.set(true)
            if (target != null) {
                // Only the links this stream uses are sped up: the peer's for a private stream.
                boost = LiveMediaLinkBoost.acquire(target.peerID)
                val created = LiveVideoSender(target, packets, quality, audioEnabled, startNs, encoder = { encoder })
                sender = created
                LiveVideoSenders.register(this)
                created.start()
            }
            videoDrainThread = Thread(::videoDrainLoop, "bitchat-video-encoder").also(Thread::start)
            if (audioEnabled) audioThread = Thread(::audioLoop, "bitchat-video-audio").also(Thread::start)
            if (synthetic) syntheticThread = Thread(::syntheticLoop, "bitchat-video-synthetic").also(Thread::start)
            file
        } catch (error: Exception) {
            Log.w(TAG, "Live video capture unavailable: ${error.message}")
            running.set(false)
            sender?.abandon()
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
        val effectiveFps = (quality.fps * (sender?.fpsScale ?: 1.0)).coerceAtLeast(2.0)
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
        sender?.finish(durationMs.takeIf { streamValid })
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
                    val live = sender
                    if (live != null) {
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
                        if (!live.offer(unit)) Log.w(TAG, "Unit queue full; dropping video frame")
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
        record.startRecording()
        return record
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
        val gate = if (liveEncoder != null && (!synthetic || syntheticTonePauses)) LiveAudioGate() else null
        /** Whether each 20 ms frame given to the Opus encoder is worth sending, oldest first. */
        val worthSending = ArrayDeque<Boolean>()
        val unitPackets = ArrayList<ByteArray>(LiveAudioFrames.MAX_PACKETS_PER_UNIT)
        var unitStartUs = 0L
        var unitUs = 0L
        var unitWorthSending = false
        var liveOutUs = 0L
        fun offerLive(data: ByteArray, ptsUs: Long) {
            val live = sender ?: return
            audioBytes.addAndGet(data.size.toLong())
            if (!live.offer(LiveMediaUnit(LiveVideoTrack.AUDIO, ptsUs / 1_000L, false, data))) {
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
                val read = if (synthetic) {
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

    private fun releaseTransport() {
        LiveVideoSenders.unregister(this)
        boost?.let(LiveMediaLinkBoost::release)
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
