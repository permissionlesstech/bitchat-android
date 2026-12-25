package com.bitchat.android.features.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Encoded output of [VideoEncoder]; [annexB] is exactly what the codec produced. */
class EncodedVideoFrame(val annexB: ByteArray, val ptsUs: Long, val keyframe: Boolean)

/** Which encoder a capture asks for. Anything a phone cannot do falls back toward the last entry. */
enum class VideoEncoderChoice {
    /** Live streams: HEVC on a hardware encoder, else H.264 High, else H.264 Baseline. */
    BEST,
    HEVC,
    H264_HIGH,
    /** Recorded clips, which every player must open. */
    H264_BASELINE
}

/**
 * Video encoder fed with YUV pictures through `getInputImage`, which works for every
 * flexible-YUV encoder regardless of its native planar/semi-planar layout.
 *
 * A live encoder is asked for two temporal layers: every other picture is then predicted only
 * from the layer below and nothing is predicted from it, so it can be lost, or dropped under
 * pressure, at the cost of that one picture.
 *
 * [encode] and [drain] may be called from different threads (MediaCodec allows it).
 */
class VideoEncoder(
    val width: Int,
    val height: Int,
    private val fps: Int,
    bitrate: Int,
    keyframeIntervalSeconds: Int,
    choice: VideoEncoderChoice = VideoEncoderChoice.H264_BASELINE,
    temporalLayers: Boolean = false
) {
    companion object {
        private const val TAG = "VideoEncoder"
        private const val TEMPORAL_LAYERS = "android.generic.2"
    }

    private class Attempt(val codec: LiveVideoCodec, val profile: Int, val level: Int)

    private val codec: MediaCodec
    private val scaler = YuvScaler(width, height)
    private var linearSemiPlanar: Boolean? = null
    private var inputStride: Int = width
    private var inputSliceHeight: Int = height
    @Volatile private var parameterSets: ByteArray? = null
    @Volatile var outputFormat: MediaFormat? = null
        private set
    @Volatile var currentBitrate: Int = bitrate
        private set

    /** What the stream is actually encoded with, after fallbacks. */
    var videoCodec: LiveVideoCodec = LiveVideoCodec.H264_ANNEX_B
        private set
    var encoderName: String = ""
        private set

    init {
        val h264High = Attempt(
            LiveVideoCodec.H264_ANNEX_B,
            MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
            MediaCodecInfo.CodecProfileLevel.AVCLevel31
        )
        val h264Baseline = Attempt(
            LiveVideoCodec.H264_ANNEX_B,
            MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
            MediaCodecInfo.CodecProfileLevel.AVCLevel31
        )
        val hevc = Attempt(
            LiveVideoCodec.HEVC_ANNEX_B,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain,
            MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31
        )
        val attempts = when (choice) {
            VideoEncoderChoice.BEST, VideoEncoderChoice.HEVC -> listOf(hevc, h264High, h264Baseline)
            VideoEncoderChoice.H264_HIGH -> listOf(h264High, h264Baseline)
            VideoEncoderChoice.H264_BASELINE -> listOf(h264Baseline)
        }
        val format = { attempt: Attempt, extras: Boolean, layers: Boolean, colorFormat: Int ->
            MediaFormat.createVideoFormat(LiveVideoBitstream.mime(attempt.codec), width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyframeIntervalSeconds)
                if (extras) {
                    setInteger(MediaFormat.KEY_PROFILE, attempt.profile)
                    setInteger(MediaFormat.KEY_LEVEL, attempt.level)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                if (layers) setString(MediaFormat.KEY_TEMPORAL_LAYERING, TEMPORAL_LAYERS)
            }
        }
        var created: MediaCodec? = null
        for (attempt in attempts) {
            // A software HEVC encoder costs more battery than the airtime it saves is worth.
            val hardwareOnly = attempt.codec == LiveVideoCodec.HEVC_ANNEX_B
            created = createConfigured(attempt.codec, hardwareOnly, temporalLayers) { extras, layers, color ->
                format(attempt, extras, layers, color)
            }
            if (created != null) {
                videoCodec = attempt.codec
                break
            }
        }
        codec = created ?: MediaCodec.createEncoderByType(LiveVideoBitstream.MIME_H264).also {
            linearSemiPlanar = null
            videoCodec = LiveVideoCodec.H264_ANNEX_B
            it.configure(
                format(h264Baseline, false, false, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible),
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
            )
        }
        codec.start()
        if (linearSemiPlanar != null) {
            runCatching {
                val actual = codec.inputFormat
                if (actual.containsKey(MediaFormat.KEY_STRIDE)) inputStride = actual.getInteger(MediaFormat.KEY_STRIDE)
                if (actual.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) inputSliceHeight = actual.getInteger(MediaFormat.KEY_SLICE_HEIGHT)
            }
        }
    }

    private fun createConfigured(
        videoCodec: LiveVideoCodec,
        hardwareOnly: Boolean,
        temporalLayers: Boolean,
        format: (extras: Boolean, layers: Boolean, colorFormat: Int) -> MediaFormat
    ): MediaCodec? {
        val mime = LiveVideoBitstream.mime(videoCodec)
        val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } }
            .filter { info -> !hardwareOnly || info.isHardwareAcceleratedCompat() }
            .filter { info ->
                runCatching {
                    info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) == true
                }.getOrDefault(false)
            }
            .sortedBy { info -> if (info.isHardwareAcceleratedCompat()) 0 else 1 }
        for (info in candidates) {
            val capabilities = info.getCapabilitiesForType(mime)
            // Prefer linear NV12/I420 ByteBuffer input to bypass slow gralloc getInputImage() locks on vendor codecs.
            val supportedFormats = capabilities.colorFormats
            val preferredFormat = when {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar in supportedFormats ->
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar in supportedFormats ->
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                else -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            }
            // CBR keeps each second's airtime predictable on a link with no spare capacity.
            val cbr = capabilities.encoderCapabilities?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            ) == true
            fun attempt(extras: Boolean, layers: Boolean, color: Int): MediaFormat = format(extras, layers, color).apply {
                if (extras && cbr) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
            }
            val codec = runCatching { MediaCodec.createByCodecName(info.name) }.getOrNull() ?: continue
            var chosenColor = preferredFormat
            var configured = Result.failure<Unit>(IllegalStateException("not configured"))
            if (temporalLayers) {
                configured = runCatching {
                    codec.configure(attempt(true, true, preferredFormat), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
                if (configured.isFailure) codec.reset()
            }
            if (configured.isFailure) {
                configured = runCatching {
                    codec.configure(attempt(true, false, preferredFormat), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }
            // A different codec with its profile beats this one without it, so the plain
            // retries are kept for the last resort only.
            if (configured.isFailure && videoCodec == LiveVideoCodec.H264_ANNEX_B) {
                configured = runCatching {
                    // Retry concrete color format without optional low-latency / profile / CBR extras.
                    codec.reset()
                    codec.configure(attempt(false, false, preferredFormat), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }.recoverCatching {
                    // Final fallback to flexible YUV.
                    codec.reset()
                    chosenColor = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    codec.configure(attempt(false, false, chosenColor), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }
            if (configured.isSuccess) {
                linearSemiPlanar = when (chosenColor) {
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar -> true
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> false
                    else -> null
                }
                encoderName = info.name
                Log.i(TAG, "Using ${info.name} for ${width}x$height (linearSemiPlanar=$linearSemiPlanar)")
                return codec
            }
            codec.release()
        }
        return null
    }

    /** Queues one picture; returns false when the encoder had no free input (frame dropped). */
    fun encode(source: YuvSource, ptsUs: Long, timeoutUs: Long = 0L): Boolean {
        val index = codec.dequeueInputBuffer(timeoutUs)
        if (index < 0) return false
        val semiPlanar = linearSemiPlanar
        if (semiPlanar != null) {
            val buffer = codec.getInputBuffer(index)
            if (buffer != null) {
                val bytes = scaler.writeIntoBuffer(source, buffer, inputStride, inputSliceHeight, semiPlanar)
                codec.queueInputBuffer(index, 0, bytes, ptsUs, 0)
                return true
            }
        }
        val image = codec.getInputImage(index)
        if (image == null) {
            codec.queueInputBuffer(index, 0, 0, ptsUs, 0)
            return false
        }
        scaler.writeInto(source, image)
        codec.queueInputBuffer(index, 0, width * height * 3 / 2, ptsUs, 0)
        return true
    }

    fun signalEndOfStream() {
        val index = codec.dequeueInputBuffer(100_000L)
        if (index >= 0) codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    fun requestKeyframe() {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun setBitrate(bitrate: Int) {
        if (bitrate == currentBitrate) return
        currentBitrate = bitrate
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate) }) }
    }

    /**
     * Pulls available output. Returns true once end-of-stream was seen. [onFrame] receives the
     * raw access unit; [withParameterSets] prefixes SPS/PPS to keyframes for the wire.
     * [waitUs] applies to each poll, so a positive value also waits for more output.
     */
    fun drain(waitUs: Long, onFrame: (EncodedVideoFrame) -> Unit): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = codec.dequeueOutputBuffer(info, waitUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    val endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also(buffer::get)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            parameterSets = bytes
                        } else {
                            onFrame(EncodedVideoFrame(bytes, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0))
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (endOfStream) return true
                }
            }
        }
    }

    /** Parameter sets + keyframe for the wire, so any keyframe is decodable on its own. */
    fun withParameterSets(frame: EncodedVideoFrame): ByteArray {
        val clean = LiveVideoBitstream.withoutFiller(videoCodec, frame.annexB)
        if (!frame.keyframe) return clean
        if (LiveVideoBitstream.hasParameterSets(videoCodec, frame.annexB)) return frame.annexB
        val csd = parameterSets ?: outputFormat?.let { format ->
            val first = format.getByteBuffer("csd-0")?.toByteArray() ?: return@let null
            // H.264 splits SPS and PPS over two buffers; HEVC keeps all three sets in the first.
            if (videoCodec == LiveVideoCodec.HEVC_ANNEX_B) return@let first
            val second = format.getByteBuffer("csd-1")?.toByteArray() ?: return@let null
            first + second
        } ?: return frame.annexB
        return csd + clean
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

/** AAC-LC 16 kHz mono encoder producing raw (ADTS-less) access units, as live voice does. */
class AacEncoder(bitrate: Int) {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val SAMPLES_PER_FRAME = 1_024
        private const val TIMEOUT_US = 10_000L

        /** AudioSpecificConfig for AAC-LC, 16 kHz (index 8), mono. */
        fun mediaFormat(): MediaFormat =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x14, 0x08)))
            }
    }

    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        configure(
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLES_PER_FRAME * 4)
            },
            null,
            null,
            MediaCodec.CONFIGURE_FLAG_ENCODE
        )
        start()
    }

    /** Queues PCM; blocks briefly on backpressure while draining output through [onFrame]. */
    fun encode(samples: ShortArray, count: Int, ptsUs: Long, endOfStream: Boolean, onFrame: (ByteArray, Long) -> Unit) {
        val deadline = System.nanoTime() + 1_000_000_000L
        while (true) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val input = codec.getInputBuffer(index) ?: error("AAC encoder returned a null input buffer")
                input.clear()
                input.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, 0, count)
                codec.queueInputBuffer(index, 0, count * 2, ptsUs, if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                drain(endOfStream, onFrame)
                return
            }
            drain(false, onFrame)
            if (System.nanoTime() > deadline) error("AAC encoder input remained unavailable")
        }
    }

    private fun drain(endOfStream: Boolean, onFrame: (ByteArray, Long) -> Unit) {
        val info = MediaCodec.BufferInfo()
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0L)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || ++idle > 100) return
                continue
            }
            if (index < 0) continue
            idle = 0
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                onFrame(ByteArray(info.size).also(buffer::get), info.presentationTimeUs)
            }
            val ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            codec.releaseOutputBuffer(index, false)
            if (ended) return
        }
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

/**
 * Fills the holes in a recording's AAC track with silent frames.
 *
 * Players take the sound for their clock and play a track's frames back to back, so where frames
 * are missing they skip the pictures ahead to the next sound. A sender leaves out sound that
 * nobody would hear, and sound gets lost on the way, so a live stream is full of such holes.
 *
 * Time stamps are the sender's word, and a false one must not cost storage. So a recording is
 * filled no further than time went by here, plus [MAX_AHEAD_MS]. Sound beyond that has no place.
 */
internal class AacSilence(
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val write: (frame: ByteArray, ptsUs: Long) -> Unit
) {
    companion object {
        const val FRAME_US = AacEncoder.SAMPLES_PER_FRAME * 1_000_000L / AacEncoder.SAMPLE_RATE
        /** How far a stream may run ahead of this clock, as when its first packets came late. */
        const val MAX_AHEAD_MS = 30_000L
        /** One AAC-LC mono frame without any sound: a zero spectrum, the same at every bitrate. */
        private val FRAME = byteArrayOf(0x00, 0xC8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())
    }

    private var startUs = 0L
    private var startedMs = -1L
    private var endUs = 0L

    /** The recording begins at [ptsUs], with or without sound. Only the first call counts. */
    fun begin(ptsUs: Long) {
        if (startedMs >= 0) return
        startedMs = nowMs()
        startUs = ptsUs
        endUs = ptsUs
    }

    /**
     * Fills up to [ptsUs], to the nearest frame. False when sound at [ptsUs] has no place in the
     * recording: it is from before the first picture, or from a time that cannot have come yet.
     */
    fun fillTo(ptsUs: Long): Boolean {
        if (startedMs < 0 || ptsUs < startUs) return false
        if (ptsUs - startUs > (nowMs() - startedMs + MAX_AHEAD_MS) * 1_000L) return false
        while (ptsUs - endUs >= FRAME_US / 2) {
            write(FRAME, endUs)
            endUs += FRAME_US
        }
        return true
    }

    /** A frame of the stream's own sound was written at [ptsUs]. */
    fun onSound(ptsUs: Long) {
        endUs = maxOf(endUs, ptsUs + FRAME_US)
    }
}

/**
 * MediaMuxer wrapper that tolerates samples arriving before the video format is known, enforces
 * monotonic timestamps per track, and never throws.
 */
class Mp4Writer(private val file: File, private val includeAudio: Boolean) {
    companion object {
        private const val TAG = "Mp4Writer"
        private const val MAX_EARLY_SAMPLES = 256
    }

    private class Sample(val video: Boolean, val data: ByteArray, val ptsUs: Long, val keyframe: Boolean)

    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private val early = ArrayDeque<Sample>()
    private var lastVideoPts = -1L
    private var lastAudioPts = -1L
    var videoSamples = 0
        private set
    var lastPtsUs = 0L
        private set

    @Synchronized
    fun setVideoFormat(format: MediaFormat) {
        if (started) return
        try {
            file.parentFile?.mkdirs()
            file.delete()
            val mediaMuxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrack = mediaMuxer.addTrack(format)
            if (includeAudio) audioTrack = mediaMuxer.addTrack(AacEncoder.mediaFormat())
            mediaMuxer.start()
            muxer = mediaMuxer
            started = true
            while (early.isNotEmpty()) {
                val sample = early.removeFirst()
                write(sample.video, sample.data, sample.ptsUs, sample.keyframe)
            }
        } catch (error: Exception) {
            Log.w(TAG, "MP4 muxer unavailable: ${error.message}")
            runCatching { muxer?.release() }
            muxer = null
        }
    }

    @Synchronized
    fun writeVideo(data: ByteArray, ptsUs: Long, keyframe: Boolean) = write(true, data, ptsUs, keyframe)

    @Synchronized
    fun writeAudio(data: ByteArray, ptsUs: Long) {
        if (includeAudio) write(false, data, ptsUs, false)
    }

    private fun write(video: Boolean, data: ByteArray, ptsUs: Long, keyframe: Boolean) {
        if (!started) {
            if (video && early.size < MAX_EARLY_SAMPLES) early.addLast(Sample(true, data, ptsUs, keyframe))
            else if (!video && early.size < MAX_EARLY_SAMPLES) early.addLast(Sample(false, data, ptsUs, false))
            return
        }
        val mediaMuxer = muxer ?: return
        val track = if (video) videoTrack else audioTrack
        if (track < 0) return
        val last = if (video) lastVideoPts else lastAudioPts
        if (ptsUs <= last) return
        // MP4 requires the first video sample to be a sync sample.
        if (video && videoSamples == 0 && !keyframe) return
        val info = MediaCodec.BufferInfo().apply {
            set(0, data.size, ptsUs, if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        try {
            mediaMuxer.writeSampleData(track, ByteBuffer.wrap(data), info)
            if (video) {
                lastVideoPts = ptsUs
                videoSamples++
            } else {
                lastAudioPts = ptsUs
            }
            lastPtsUs = maxOf(lastPtsUs, ptsUs)
        } catch (error: Exception) {
            Log.w(TAG, "Dropping sample: ${error.message}")
        }
    }

    /** Finalizes the file; returns false (and deletes it) when nothing playable was written. */
    @Synchronized
    fun finish(): Boolean {
        val mediaMuxer = muxer
        muxer = null
        val ok = mediaMuxer != null && videoSamples > 0 && runCatching { mediaMuxer.stop() }.isSuccess
        runCatching { mediaMuxer?.release() }
        if (!ok) file.delete()
        return ok
    }
}

/**
 * Non-blocking wrapper around [Mp4Writer] that moves MediaMuxer disk I/O off the mesh packet
 * worker onto a dedicated writer thread. [finish] drains queued samples synchronously.
 * With [includeAudio] the sound lasts as long as the pictures; see [AacSilence].
 */
class AsyncMp4Writer(file: File, includeAudio: Boolean) {
    private companion object {
        /**
         * Sound this far behind the pictures is not coming any more. Silence follows them at this
         * distance, so that a long quiet stretch is not left to be filled all at once. Longer
         * than [LiveAudioPlayout] waits before it lets the recorder rest.
         */
        const val SOUND_WAIT_US = 10_000_000L
    }

    private sealed interface Op {
        class Format(val format: MediaFormat) : Op
        class Video(val data: ByteArray, val ptsUs: Long, val keyframe: Boolean) : Op
        class Audio(val data: ByteArray, val ptsUs: Long) : Op
        data object Finish : Op
    }

    private val delegate = Mp4Writer(file, includeAudio)
    private val silence = if (includeAudio) AacSilence(write = delegate::writeAudio) else null
    private val queue = java.util.concurrent.LinkedBlockingQueue<Op>(512)
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var finishResult = false
    private val worker = Thread(::runLoop, "bitchat-mp4-writer").also(Thread::start)

    fun setVideoFormat(format: MediaFormat) {
        if (!closed.get()) queue.offer(Op.Format(format))
    }

    fun writeVideo(data: ByteArray, ptsUs: Long, keyframe: Boolean) {
        if (!closed.get()) queue.offer(Op.Video(data, ptsUs, keyframe))
    }

    fun writeAudio(data: ByteArray, ptsUs: Long) {
        if (!closed.get()) queue.offer(Op.Audio(data, ptsUs))
    }

    fun finish(): Boolean {
        if (closed.compareAndSet(false, true)) {
            if (!queue.offer(Op.Finish)) {
                worker.interrupt()
            }
        }
        runCatching { worker.join(3_000L) }
        return finishResult
    }

    private fun runLoop() {
        try {
            while (true) {
                when (val op = queue.take()) {
                    is Op.Format -> delegate.setVideoFormat(op.format)
                    is Op.Video -> {
                        silence?.begin(op.ptsUs)
                        silence?.fillTo(op.ptsUs - SOUND_WAIT_US)
                        delegate.writeVideo(op.data, op.ptsUs, op.keyframe)
                    }
                    is Op.Audio -> if (silence?.fillTo(op.ptsUs) == true) {
                        delegate.writeAudio(op.data, op.ptsUs)
                        silence.onSound(op.ptsUs)
                    }
                    Op.Finish -> break
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            silence?.fillTo(delegate.lastPtsUs)
            finishResult = delegate.finish()
        }
    }
}

internal fun ByteBuffer.toByteArray(): ByteArray {
    val copy = duplicate()
    copy.rewind()
    return ByteArray(copy.remaining()).also(copy::get)
}

private fun MediaCodecInfo.isHardwareAcceleratedCompat(): Boolean =
    if (android.os.Build.VERSION.SDK_INT >= 29) isHardwareAccelerated else !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")
