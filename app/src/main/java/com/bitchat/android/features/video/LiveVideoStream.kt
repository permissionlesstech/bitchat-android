package com.bitchat.android.features.video

import android.graphics.Bitmap
import android.media.MediaFormat
import android.view.Surface
import com.bitchat.android.features.voice.PttAudioPlayer
import com.bitchat.android.mesh.LiveMediaLinkBoost
import com.bitchat.android.model.BitchatMessage
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.nio.ByteBuffer

/**
 * One stream that is being received: assembles, decodes, plays and records it. Guarded by the lock
 * of [LiveVideoManager], except for its audio and surfaces, which have their own.
 */
internal class LiveVideoStream(
    val key: VideoStreamKey,
    val nickname: String,
    val message: BitchatMessage,
    var file: File,
    val startedAtMs: Long,
    /** Recordings of earlier sessions of this stream, joined in on finalize. */
    val earlierSegments: List<RecordedSegment> = emptyList()
) {
    var reconnecting = false
    private var linkBoostHeld = false
    private var firstVideoPtsUs: Long? = null
    val assembler = VideoStreamAssembler()
    val wireSequences = WireSequenceWindow()
    @Volatile var config: LiveVideoConfig? = null
        private set
    @Volatile var decoder: LiveVideoDecoder? = null
        private set
    private val audioLock = Any()
    private var audio: PttAudioPlayer? = null
    private var writer: AsyncMp4Writer? = null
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
                needsBitmap = { frames.subscriptionCount.value > 0 }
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
        if (unit.keyframe && writer == null) {
            val csd = H264NalUnits.parameterSets(unit.data)
            if (csd != null) {
                writer = AsyncMp4Writer(file, config.hasAudio).also { writer ->
                    writer.setVideoFormat(
                        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, config.width, config.height).apply {
                            setByteBuffer("csd-0", ByteBuffer.wrap(csd.first))
                            setByteBuffer("csd-1", ByteBuffer.wrap(csd.second))
                        }
                    )
                }
            }
        }
        if (writer != null && firstVideoPtsUs == null) firstVideoPtsUs = unit.ptsMs * 1_000L
        writer?.writeVideo(H264NalUnits.withoutParameterSets(unit.data), unit.ptsMs * 1_000L, unit.keyframe)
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
        writer?.writeAudio(unit.data, unit.ptsMs * 1_000L)
        synchronized(audioLock) { audio?.enqueue(listOf(unit.data)) }
    }

    /** Turns the sound on or off. [mayBeHeard] is asked under the lock, so the latest answer wins. */
    fun updateAudio(mayBeHeard: () -> Boolean) {
        synchronized(audioLock) {
            val wanted = config?.hasAudio == true && mayBeHeard()
            if (wanted && audio == null) {
                audio = PttAudioPlayer()
            } else if (!wanted && audio != null) {
                audio?.stop()
                audio = null
            }
        }
    }

    /** Shows and plays out what is buffered. */
    fun finishPlayback() {
        decoder?.finishAndJoin(600L)
        synchronized(audioLock) {
            audio?.finishAfterDrain()
            audio = null
        }
    }

    fun stopPlayback() {
        decoder?.stop()
        synchronized(audioLock) {
            audio?.stop()
            audio = null
        }
    }

    /** Closes the recording. Returns it, or null if there is no picture in it. */
    fun finishRecording(): RecordedSegment? {
        val wroteSegment = writer?.finish() == true
        return if (wroteSegment) RecordedSegment(file, firstVideoPtsUs ?: 0L) else null
    }

    fun acquireLinkBoost() {
        if (!linkBoostHeld) {
            linkBoostHeld = true
            LiveMediaLinkBoost.acquire()
        }
    }

    fun releaseLinkBoost() {
        if (linkBoostHeld) {
            linkBoostHeld = false
            LiveMediaLinkBoost.release()
        }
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
            waitingForKeyframe = waitingForKeyframe,
            frozen = lastFrameMs != 0L && nowMs - lastFrameMs > FROZEN_AFTER_MS,
            reconnecting = reconnecting
        )
    }

    private companion object {
        const val MAX_STREAM_BYTES = 24L * 1_024 * 1_024
        const val INBOUND_BYTES_PER_SECOND = 96_000
        const val INBOUND_ALLOWANCE_SECONDS = 3.0
        const val FROZEN_AFTER_MS = 1_500L
    }
}
