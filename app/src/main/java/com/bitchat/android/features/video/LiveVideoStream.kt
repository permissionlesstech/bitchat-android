package com.bitchat.android.features.video

import android.graphics.Bitmap
import android.media.MediaFormat
import android.view.Surface
import com.bitchat.android.mesh.LiveMediaLinkBoost
import com.bitchat.android.model.BitchatMessage
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * One stream that is being received: assembles, decodes, plays and records it. Guarded by the lock
 * of [LiveVideoManager], except for its sound and surfaces, which have their own.
 */
internal class LiveVideoStream(
    val key: VideoStreamKey,
    val nickname: String,
    val message: BitchatMessage,
    var file: File,
    val startedAtMs: Long,
    /** Recordings of earlier sessions of this stream, joined in on finalize. */
    val earlierSegments: List<RecordedSegment> = emptyList(),
    private val trace: LiveVideoPlayoutTrace? = null
) {
    var reconnecting = false
    private var linkBoost: LiveMediaLinkBoost.Hold? = null
    private var firstVideoPtsUs: Long? = null
    val assembler = VideoStreamAssembler()
    val wireSequences = WireSequenceWindow()
    private val feedback = LiveVideoFeedbackReporter(key)
    /** Latest stream time released; the stream is done playing once its turn has passed. */
    private var lastReleasedPtsMs = 0L
    /** Set once the stream ended: when what is still waiting for its turn has played. */
    var finishAtMonoMs: Long? = null
        private set
    @Volatile var config: LiveVideoConfig? = null
        private set
    @Volatile var decoder: LiveVideoDecoder? = null
        private set
    @Volatile private var writer: AsyncMp4Writer? = null
    private val sound = LiveVideoSound(assembler.clock, ::monoMs, trace, config = { config }, writer = { writer })
    private val surfaceLock = Any()
    /** Stack of attached UI Surfaces (e.g. inline chat bubble underneath full-screen dialog). */
    private val surfaces = ArrayList<Surface>()
    var lastPacketMs = System.currentTimeMillis()
        private set
    private var lastFrameMs = 0L
    private var receivedBytes = 0L
    var meanLuma = 0.0
        private set
    private var latencyTotalMs = 0L
    private var latencySamples = 0
    var maxLatencyMs = 0L
        private set
    val meanLatencyMs: Long get() = if (latencySamples == 0) 0L else latencyTotalMs / latencySamples
    val frames = MutableStateFlow<LiveVideoFrame?>(null)
    val hasRenderedFrame = MutableStateFlow(false)
    private var frameIndex = 0
    private var waitingForKeyframe = true
    private var decoderStale = false

    /** Notes a packet the sender stamped [sentAtMs]; [monoMs] is now on the monotonic clock. */
    fun onPacket(packet: VideoBurstPacket, nowMs: Long, monoMs: Long, sentAtMs: Long) {
        trace?.let { it.add(it.packets, packet.sequence.toLong(), System.nanoTime(), nowMs, sentAtMs) }
        feedback.onPacket(packet.streamID, sentAtMs, monoMs)
    }

    fun reportIfDue(monoMs: Long) {
        if (reconnecting || finishAtMonoMs != null) return
        feedback.reportIfDue(monoMs, assembler.needsKeyframe, wireSequences.highest)
    }

    /**
     * The stream is complete, but what was released last may not be due yet. Returns whether there
     * is something to wait for, and then sets [finishAtMonoMs].
     */
    fun waitForPlayout(monoMs: Long): Boolean {
        val due = assembler.clock.dueMs(lastReleasedPtsMs)
        if (due == null || due <= monoMs) return false
        finishAtMonoMs = minOf(due, monoMs + MAX_PLAYOUT_TAIL_MS)
        return true
    }

    /** Counts [size] more received bytes. Returns false once the stream is over its quota. */
    fun receive(size: Int, nowMs: Long): Boolean {
        receivedBytes += size
        val elapsedSeconds = (nowMs - startedAtMs).coerceAtLeast(0L) / 1_000.0 + INBOUND_ALLOWANCE_SECONDS
        return !(receivedBytes > MAX_STREAM_BYTES || receivedBytes > INBOUND_BYTES_PER_SECOND * elapsedSeconds)
    }

    fun recordArrival(nowMs: Long, sentAtMs: Long) {
        lastPacketMs = nowMs
        val age = (nowMs - sentAtMs).coerceAtLeast(0L)
        latencyTotalMs += age
        latencySamples++
        maxLatencyMs = maxOf(maxLatencyMs, age)
    }

    fun attachSurface(surface: Surface) {
        synchronized(surfaceLock) {
            surfaces.removeAll { it === surface || !it.isValid }
            if (surface.isValid) {
                surfaces.add(surface)
                decoder?.attachSurface(surface)
            }
        }
    }

    fun detachSurface(surface: Surface) {
        synchronized(surfaceLock) {
            val wasTop = surfaces.lastOrNull() === surface
            surfaces.removeAll { it === surface || !it.isValid }
            if (wasTop) {
                val fallback = surfaces.lastOrNull { it.isValid }
                if (fallback != null) {
                    decoder?.attachSurface(fallback)
                } else {
                    decoder?.detachSurface(surface)
                }
            }
        }
    }

    fun configure(config: LiveVideoConfig) {
        if (this.config != null && this.config != config) {
            // A resolution change needs a new decoder; the recording keeps its first geometry.
            decoder?.stop()
            decoder = null
        }
        this.config = config
        if (decoder == null) {
            val created = LiveVideoDecoder(
                onFrame = ::onDecodedFrame,
                onLumaSample = { luma -> meanLuma = luma },
                needsBitmap = { frames.subscriptionCount.value > 0 },
                dueAtMs = assembler.clock::dueMs,
                nowMs = ::monoMs,
                onPresented = trace?.let { trace ->
                    { ptsMs, handedOnNs, dueNs -> trace.add(trace.videoFrames, ptsMs, handedOnNs, dueNs) }
                }
            ).also {
                it.configure(config)
            }
            synchronized(surfaceLock) {
                decoder = created
                surfaces.removeAll { !it.isValid }
                surfaces.lastOrNull()?.let(created::attachSurface)
            }
        } else {
            decoder?.configure(config)
        }
    }

    private fun onDecodedFrame(bitmap: Bitmap?) {
        val index = ++frameIndex
        lastFrameMs = System.currentTimeMillis()
        if (!hasRenderedFrame.value) hasRenderedFrame.value = true
        if (bitmap != null) {
            frames.value = LiveVideoFrame(bitmap, index)
        }
    }

    /** Appends the picture to the recording, which starts at the first keyframe. */
    fun record(unit: LiveVideoOutput.Video, config: LiveVideoConfig) {
        trace?.let { it.add(it.videoUnits, unit.ptsMs, System.nanoTime()) }
        lastReleasedPtsMs = maxOf(lastReleasedPtsMs, unit.ptsMs)
        val codec = config.videoCodec
        if (unit.keyframe && writer == null) {
            val csd = LiveVideoBitstream.parameterSets(codec, unit.data)
            if (csd != null) {
                writer = AsyncMp4Writer(file, config.hasAudio).also { writer ->
                    writer.setVideoFormat(
                        MediaFormat.createVideoFormat(LiveVideoBitstream.mime(codec), config.width, config.height).apply {
                            csd.forEachIndexed { index, bytes -> setByteBuffer("csd-$index", ByteBuffer.wrap(bytes)) }
                        }
                    )
                }
            }
        }
        if (writer != null && firstVideoPtsUs == null) firstVideoPtsUs = unit.ptsMs * 1_000L
        writer?.writeVideo(
            LiveVideoBitstream.withoutParameterSets(codec, unit.data),
            unit.ptsMs * 1_000L,
            unit.keyframe
        )
        if (unit.keyframe) waitingForKeyframe = false
    }

    fun decode(unit: LiveVideoOutput.Video) {
        if (decoderStale) {
            decoder?.resyncAtKeyframe()
            decoderStale = false
        }
        decoder?.submit(unit)
    }

    /** The picture was not decoded, so decoding can only go on from a keyframe. */
    fun skipDecoding() {
        decoderStale = true
    }

    fun playAndRecord(unit: LiveVideoOutput.Audio) {
        trace?.let { it.add(it.audioUnits, unit.ptsMs, System.nanoTime()) }
        lastReleasedPtsMs = maxOf(lastReleasedPtsMs, unit.ptsMs)
        sound.submit(unit)
    }

    /** See [LiveVideoSound.update]. */
    fun updateAudio(mayBeHeard: () -> Boolean) = sound.update(mayBeHeard)

    /** Shows and plays out what is buffered. */
    fun finishPlayback() {
        decoder?.finishAndJoin(600L)
        sound.close(playOut = true)
    }

    fun stopPlayback() {
        decoder?.stop()
        sound.close(playOut = false)
    }

    /** Closes the recording. Returns it, or null if there is no picture in it. */
    fun finishRecording(): RecordedSegment? {
        val wroteSegment = writer?.finish() == true
        return if (wroteSegment) RecordedSegment(file, firstVideoPtsUs ?: 0L) else null
    }

    fun acquireLinkBoost() {
        if (linkBoost == null) {
            // Only the link the stream arrives on needs to be fast; when the streamer is not a
            // direct neighbor the transport speeds up every link instead.
            linkBoost = LiveMediaLinkBoost.acquire(key.peerID)
        }
    }

    fun releaseLinkBoost() {
        linkBoost?.let(LiveMediaLinkBoost::release)
        linkBoost = null
    }

    fun info(nowMs: Long): LiveVideoStreamInfo {
        val stats = assembler.stats()
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(1L)
        val config = config
        return LiveVideoStreamInfo(
            messageID = message.id,
            senderNickname = nickname,
            width = config?.width ?: LiveVideoQuality.LOW.width,
            height = config?.height ?: LiveVideoQuality.LOW.height,
            hasAudio = config?.hasAudio == true,
            startedAtMs = startedAtMs,
            receivedKbps = receivedBytes * 8.0 / elapsed,
            loss = stats.recentLoss,
            waitingForKeyframe = waitingForKeyframe || stats.needsKeyframe,
            frozen = lastFrameMs != 0L && nowMs - lastFrameMs > FROZEN_AFTER_MS,
            reconnecting = reconnecting
        )
    }

    companion object {
        private const val MAX_STREAM_BYTES = 24L * 1_024 * 1_024
        private const val INBOUND_BYTES_PER_SECOND = 96_000
        private const val INBOUND_ALLOWANCE_SECONDS = 3.0
        private const val FROZEN_AFTER_MS = 1_500L
        /** After END, the pictures and sound still waiting for their turn are played first. */
        private const val MAX_PLAYOUT_TAIL_MS = 2_500L

        /** The clock that arrivals and playout are timed by. */
        fun monoMs(): Long = System.nanoTime() / 1_000_000L
    }
}
