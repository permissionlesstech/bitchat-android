package com.bitchat.android.features.video

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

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
