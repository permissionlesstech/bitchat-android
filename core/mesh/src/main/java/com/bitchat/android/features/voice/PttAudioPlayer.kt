package com.bitchat.android.features.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Speaker output for one live burst. */
@VisibleForTesting
interface LivePlaybackHandle {
    fun enqueue(accessUnits: List<ByteArray>)

    /** No more audio will come: play what is buffered, then finish. */
    fun finishAfterDrain()

    fun stop()
}

/**
 * Small jitter-buffered AAC player for foreground live bursts.
 *
 * [onLevel] receives the loudness (0..1) of each decoded chunk as it is written to the speaker, and
 * a final 0 when playback ends, so a UI can follow the voice it is actually hearing. [onFinished]
 * runs once on the playback thread when the speaker is released, however playback ended. That is
 * later than the end of the burst, because buffered audio is still played out.
 */
class PttAudioPlayer(
    private val onLevel: ((Float) -> Unit)? = null,
    private val onFinished: (() -> Unit)? = null,
    /** Diagnostics: (ptsMs given to [enqueueTimed], nanoTime at which that audio reaches the speaker). */
    private val onPlayed: ((Long, Long) -> Unit)? = null,
    /** Diagnostics: run the speaker at zero volume, so a test tone is timed but not heard. */
    private val silent: Boolean = false
) : LivePlaybackHandle {
    companion object {
        private const val TAG = "PttAudioPlayer"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_DURATION_US = 64_000L
        private const val JITTER_FRAMES = 6
        private const val JITTER_DEADLINE_MS = 500L
        private const val CODEC_TIMEOUT_US = 10_000L
        /** A decoder that never reports its end must not hold the speaker forever. */
        private const val MAX_IDLE_POLLS_AFTER_EOS = 200

        /**
         * Live voice is heard like a walkie-talkie: out loud on the loudspeaker, or on whatever
         * headphones are connected, at media volume. Voice-call usage would route it to the
         * earpiece whenever no headset is attached, where it is inaudible unless the phone is
         * held to the ear.
         */
        fun playbackAttributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val frames = LinkedBlockingQueue<ByteArray>(128)
    private val framePts = java.util.concurrent.ConcurrentLinkedQueue<Long>()
    private var framesWritten = 0L
    private val stopped = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    private val startedAt = System.currentTimeMillis()
    private val worker = Thread(::playbackLoop, "bitchat-ptt-playback").also(Thread::start)

    override fun enqueue(accessUnits: List<ByteArray>) {
        if (stopped.get()) return
        accessUnits.forEach { frames.offer(it.copyOf()) }
    }

    /** Diagnostics twin of [enqueue] that remembers the unit's stream time for [onPlayed]. */
    fun enqueueTimed(ptsMs: Long, accessUnit: ByteArray) {
        if (stopped.get()) return
        if (frames.offer(accessUnit.copyOf())) framePts.add(ptsMs)
    }

    override fun finishAfterDrain() {
        finishing.set(true)
    }

    override fun stop() {
        stopped.set(true)
        worker.interrupt()
    }

    private fun playbackLoop() {
        var decoder: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            while (
                !stopped.get() && frames.size < JITTER_FRAMES &&
                System.currentTimeMillis() - startedAt < JITTER_DEADLINE_MS &&
                !finishing.get()
            ) {
                Thread.sleep(10L)
            }
            if (stopped.get() || (frames.isEmpty() && finishing.get())) return

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, 2)
                // AudioSpecificConfig: AAC-LC, 16 kHz (index 8), mono.
                setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x14, 0x08)))
            }
            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(format, null, null, 0)
                start()
            }
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4_096)
            track = AudioTrack.Builder()
                .setAudioAttributes(playbackAttributes())
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuffer)
                .build()
            if (silent) track.setVolume(0f)
            track.play()

            val info = MediaCodec.BufferInfo()
            var presentationUs = 0L
            var inputEnded = false
            var outputEnded = false
            var idlePollsAfterEos = 0
            while (!stopped.get() && !outputEnded && idlePollsAfterEos < MAX_IDLE_POLLS_AFTER_EOS) {
                if (!inputEnded) {
                    val frame = frames.poll(25L, TimeUnit.MILLISECONDS)
                    if (frame != null) {
                        val index = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (index >= 0) {
                            decoder.getInputBuffer(index)?.apply {
                                clear()
                                put(frame)
                            }
                            decoder.queueInputBuffer(index, 0, frame.size, presentationUs, 0)
                            presentationUs += FRAME_DURATION_US
                        } else {
                            frames.offer(frame)
                        }
                    } else if (finishing.get()) {
                        val index = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (index >= 0) {
                            decoder.queueInputBuffer(
                                index,
                                0,
                                0,
                                presentationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEnded = true
                        }
                    }
                }

                when (val index = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    MediaCodec.INFO_TRY_AGAIN_LATER -> if (inputEnded) idlePollsAfterEos++
                    else -> if (index >= 0) {
                        idlePollsAfterEos = 0
                        decoder.getOutputBuffer(index)?.let { output ->
                            if (info.size > 0) {
                                output.position(info.offset)
                                output.limit(info.offset + info.size)
                                val pcm = ByteArray(info.size)
                                output.get(pcm)
                                onLevel?.invoke(PcmLevel.of(pcm))
                                if (onPlayed != null) {
                                    val pending = (framesWritten - (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)).coerceAtLeast(0L)
                                    framePts.poll()?.let { pts ->
                                        onPlayed.invoke(pts, System.nanoTime() + pending * 1_000_000_000L / SAMPLE_RATE)
                                    }
                                    framesWritten += pcm.size / 2
                                }
                                track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                            }
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(index, false)
                    }
                }
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Live playback stopped: ${error.message}")
        } finally {
            stopped.set(true)
            runCatching { onLevel?.invoke(0f) }
            runCatching { track?.stop() }
            runCatching { track?.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { onFinished?.invoke() }
        }
    }
}

/** Loudness of 16-bit little-endian mono PCM, mapped to 0..1 for display. */
object PcmLevel {
    /** RMS that reads as a full-scale level; ordinary speech sits well under 16-bit full scale. */
    private const val FULL_SCALE_RMS = 9_000.0

    fun of(pcm: ByteArray): Float {
        val samples = pcm.size / 2
        if (samples == 0) return 0f
        var sumSquares = 0.0
        for (i in 0 until samples) {
            val lo = pcm[2 * i].toInt() and 0xFF
            val hi = pcm[2 * i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSquares += sample.toDouble() * sample
        }
        val rms = kotlin.math.sqrt(sumSquares / samples)
        return (rms / FULL_SCALE_RMS).coerceIn(0.0, 1.0).toFloat()
    }
}
