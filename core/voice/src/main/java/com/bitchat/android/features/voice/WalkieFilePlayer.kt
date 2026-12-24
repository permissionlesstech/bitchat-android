package com.bitchat.android.features.voice

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

@VisibleForTesting
interface WalkiePlaybackHandle {
    fun stop()
}

/**
 * Decodes and plays a local `.m4a` / `.aac` audio file out loud like a walkie-talkie using
 * [PttAudioPlayer.playbackAttributes], emitting decoded PCM loudness levels and notifying
 * [onFinished] when playback ends or is interrupted.
 */
internal class WalkieFilePlayer(
    private val file: File,
    private val onLevel: ((Float) -> Unit)? = null,
    private val onFinished: ((completedNormally: Boolean, durationMs: Long) -> Unit)? = null
) : WalkiePlaybackHandle {
    companion object {
        private const val TAG = "WalkieFilePlayer"
        private const val DEFAULT_SAMPLE_RATE = 16_000
        private const val DEFAULT_CHANNEL_COUNT = 1
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_SAMPLE_RATE = 96_000
        private const val CODEC_TIMEOUT_US = 10_000L
        private const val MIN_AUDIO_BUFFER_BYTES = 4_096
        private const val MAX_IDLE_POLLS_AFTER_EOS = 200
        private const val OUTPUT_LATENCY_GRACE_MS = 60L
        private const val MAX_DRAIN_WAIT_MS = 1_500L
        /** Hard cap on decoded autoplay duration (60 s max hold + release tail / codec margin). */
        internal const val MAX_AUTOPLAY_DURATION_MS = 65_000L

        private fun channelOutMask(channelCount: Int): Int? = when (channelCount) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> null
        }

        /** One 16-bit sample per channel. */
        private fun frameBytes(channelCount: Int): Int = channelCount.coerceAtLeast(1) * 2

        private fun MediaFormat.integerOrDefault(key: String, default: Int): Int =
            if (containsKey(key)) getInteger(key) else default
    }

    private val stopped = AtomicBoolean(false)
    @Volatile private var activeTrack: AudioTrack? = null
    private val worker = Thread(::playbackLoop, "bitchat-walkie-file-playback").also(Thread::start)

    override fun stop() {
        stopped.set(true)
        activeTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        worker.interrupt()
    }

    private fun playbackLoop() {
        val output = TrackOutput()
        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var completedNormally = false
        var durationMs = 0L
        try {
            if (stopped.get() || !file.isFile) return

            // Codec objects are held before use, so an unplayable file still releases them.
            extractor = MediaExtractor()
            extractor.setDataSource(file.absolutePath)
            val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return
            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return

            val sampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, DEFAULT_SAMPLE_RATE)
            val channelCount = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, DEFAULT_CHANNEL_COUNT)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val decoding = Decoding(extractor, decoder, output, sampleRate, channelCount)
            decoding.run()

            durationMs = decoding.durationMs
            completedNormally = decoding.isComplete && !stopped.get()
            if (completedNormally) {
                output.drain(decoding.sampleRate, decoding.channelCount)
                completedNormally = !stopped.get()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Walkie file playback stopped: ${error.message}")
        } finally {
            stopped.set(true)
            runCatching { onLevel?.invoke(0f) }
            output.release(completedNormally)
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor?.release() }
            runCatching { onFinished?.invoke(completedNormally, durationMs) }
        }
    }

    /** Feeds the decoder from the file and its sound to [output]. Used on the worker only. */
    private inner class Decoding(
        private val extractor: MediaExtractor,
        private val decoder: MediaCodec,
        private val output: TrackOutput,
        sampleRate: Int,
        channelCount: Int
    ) {
        var sampleRate = sampleRate
            private set
        var channelCount = channelCount
            private set
        private val info = MediaCodec.BufferInfo()
        private var inputEnded = false
        private var outputEnded = false
        private var idlePollsAfterEos = 0
        private var decodedSeconds = 0.0
        private var reachedMaxDuration = false

        val durationMs: Long get() = (decodedSeconds * 1_000.0).toLong()

        /** All that may be played was, rather than the decoder having stalled. */
        val isComplete: Boolean get() = outputEnded || reachedMaxDuration

        fun run() {
            while (
                !stopped.get() &&
                !outputEnded &&
                !reachedMaxDuration &&
                idlePollsAfterEos < MAX_IDLE_POLLS_AFTER_EOS
            ) {
                if (!inputEnded) feedInput()
                takeOutput()
            }
        }

        private fun feedInput() {
            val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
            if (inputIndex < 0) return
            val inputBuffer = decoder.getInputBuffer(inputIndex) ?: return
            val sampleSize = extractor.readSampleData(inputBuffer, 0)
            if (sampleSize < 0) {
                decoder.queueInputBuffer(
                    inputIndex,
                    0,
                    0,
                    0L,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
                inputEnded = true
            } else {
                val presentationUs = extractor.sampleTime.coerceAtLeast(0L)
                decoder.queueInputBuffer(inputIndex, 0, sampleSize, presentationUs, 0)
                extractor.advance()
            }
        }

        private fun takeOutput() {
            when (val outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    idlePollsAfterEos = 0
                    onFormatChanged(decoder.outputFormat)
                }
                MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (inputEnded) idlePollsAfterEos++
                }
                else -> if (outputIndex >= 0) {
                    idlePollsAfterEos = 0
                    decoder.getOutputBuffer(outputIndex)?.let(::play)
                    outputEnded = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    decoder.releaseOutputBuffer(outputIndex, false)
                }
            }
        }

        private fun onFormatChanged(format: MediaFormat) {
            val newRate = format.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
            val newChannels = format.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
            if (!output.isOpen || newRate != sampleRate || newChannels != channelCount) {
                sampleRate = newRate
                channelCount = newChannels
                output.release(completedNormally = false)
                if (!stopped.get()) {
                    output.open(sampleRate, channelCount)
                }
            }
        }

        private fun play(decoded: ByteBuffer) {
            if (info.size <= 0 || stopped.get()) return
            decoded.position(info.offset)
            decoded.limit(info.offset + info.size)
            val pcm = ByteArray(info.size)
            decoded.get(pcm)
            onLevel?.invoke(PcmLevel.of(pcm))
            output.write(pcm, sampleRate, channelCount)
            val bytesPerSecond = sampleRate.coerceAtLeast(1).toDouble() * frameBytes(channelCount)
            decodedSeconds += info.size.toDouble() / bytesPerSecond
            if ((decodedSeconds * 1_000.0) >= MAX_AUTOPLAY_DURATION_MS) {
                reachedMaxDuration = true
            }
        }
    }

    /** The [AudioTrack] the sound goes to, opened once its format is known. Used on the worker only. */
    private inner class TrackOutput {
        private var track: AudioTrack? = null
        private var trackBufferBytes = 0
        private var writtenFrames = 0L

        val isOpen: Boolean get() = track != null

        fun open(sampleRate: Int, channelCount: Int): AudioTrack {
            require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) {
                "Unsupported audio sample rate: $sampleRate"
            }
            val channelMask = channelOutMask(channelCount)
                ?: throw IllegalArgumentException("Unsupported audio channel count: $channelCount")
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            require(minBuffer > 0) { "Invalid AudioTrack buffer size: $minBuffer" }
            val bufferSize = minBuffer.coerceAtLeast(MIN_AUDIO_BUFFER_BYTES)
            return AudioTrack.Builder()
                .setAudioAttributes(PttAudioPlayer.playbackAttributes())
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .build()
                .also { created ->
                    // Held before use, so a failing call still releases it.
                    track = created
                    activeTrack = created
                    trackBufferBytes = bufferSize
                    writtenFrames = 0L
                    created.play()
                }
        }

        fun write(pcm: ByteArray, sampleRate: Int, channelCount: Int) {
            val audioTrack = track ?: open(sampleRate, channelCount)
            val written = audioTrack.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
            if (written > 0) {
                writtenFrames += (written / frameBytes(channelCount)).toLong()
            }
        }

        /** Waits until what was written has been heard. */
        fun drain(sampleRate: Int, channelCount: Int) {
            val current = track ?: return
            if (writtenFrames <= 0L || stopped.get()) return
            // AudioTrack.stop() in MODE_STREAM drains buffered frames asynchronously and resets
            // playbackHeadPosition to 0, so measure remaining frames before stopping.
            val headBeforeStop = runCatching {
                current.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            }.getOrDefault(0L)
            val remainingFrames = (writtenFrames - headBeforeStop).coerceAtLeast(0L)
            val bufferFrames = (trackBufferBytes.toLong() / frameBytes(channelCount)).coerceAtLeast(1L)
            val framesToDrain = remainingFrames.coerceAtMost(bufferFrames * 2L)
            val drainWaitMs = (
                (framesToDrain * 1_000L) / sampleRate.coerceAtLeast(1) + OUTPUT_LATENCY_GRACE_MS
                ).coerceIn(0L, MAX_DRAIN_WAIT_MS)
            runCatching { current.stop() }
            if (drainWaitMs > 0L && !stopped.get()) {
                Thread.sleep(drainWaitMs)
            }
        }

        fun release(completedNormally: Boolean) {
            val current = track ?: return
            track = null
            activeTrack = null
            trackBufferBytes = 0
            writtenFrames = 0L
            if (!completedNormally) {
                runCatching { current.pause() }
                runCatching { current.flush() }
            }
            runCatching { current.stop() }
            runCatching { current.release() }
        }
    }
}
