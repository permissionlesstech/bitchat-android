package com.bitchat.android.features.voice

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.File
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
        private const val CODEC_TIMEOUT_US = 10_000L
        private const val MIN_AUDIO_BUFFER_BYTES = 4_096
        private const val MAX_IDLE_POLLS_AFTER_EOS = 200

        private fun channelOutMask(channelCount: Int): Int = when (channelCount) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> AudioFormat.CHANNEL_OUT_STEREO
        }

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
        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var track: AudioTrack? = null
        var completedNormally = false
        var durationMs = 0L

        fun releaseTrack() {
            val current = track ?: return
            track = null
            activeTrack = null
            if (!completedNormally) {
                runCatching { current.pause() }
                runCatching { current.flush() }
            }
            runCatching { current.stop() }
            runCatching { current.release() }
        }

        fun createTrack(sampleRate: Int, channelCount: Int): AudioTrack {
            val safeRate = sampleRate.coerceAtLeast(8_000)
            val safeChannels = channelCount.coerceAtLeast(1)
            val channelMask = channelOutMask(safeChannels)
            val minBuffer = AudioTrack.getMinBufferSize(
                safeRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(MIN_AUDIO_BUFFER_BYTES)
            return AudioTrack.Builder()
                .setAudioAttributes(PttAudioPlayer.playbackAttributes())
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(safeRate)
                        .setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuffer)
                .build()
                .also { created ->
                    created.play()
                    track = created
                    activeTrack = created
                }
        }

        try {
            if (stopped.get() || !file.isFile) return

            extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
            val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return
            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return

            var sampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, DEFAULT_SAMPLE_RATE)
            var channelCount = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, DEFAULT_CHANNEL_COUNT)

            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(inputFormat, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var idlePollsAfterEos = 0
            var decodedSeconds = 0.0

            while (!stopped.get() && !outputEnded && idlePollsAfterEos < MAX_IDLE_POLLS_AFTER_EOS) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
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
                    }
                }

                when (val outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        idlePollsAfterEos = 0
                        val outFormat = decoder.outputFormat
                        val newRate = outFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        val newChannels = outFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                        if (track == null || newRate != sampleRate || newChannels != channelCount) {
                            sampleRate = newRate
                            channelCount = newChannels
                            releaseTrack()
                            if (!stopped.get()) {
                                createTrack(sampleRate, channelCount)
                            }
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputEnded) idlePollsAfterEos++
                    }
                    else -> if (outputIndex >= 0) {
                        idlePollsAfterEos = 0
                        decoder.getOutputBuffer(outputIndex)?.let { output ->
                            if (info.size > 0 && !stopped.get()) {
                                output.position(info.offset)
                                output.limit(info.offset + info.size)
                                val pcm = ByteArray(info.size)
                                output.get(pcm)
                                onLevel?.invoke(PcmLevel.of(pcm))
                                val audioTrack = track ?: createTrack(sampleRate, channelCount)
                                audioTrack.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                                val bytesPerSecond = sampleRate.coerceAtLeast(1).toDouble() *
                                    channelCount.coerceAtLeast(1) * 2.0
                                decodedSeconds += info.size.toDouble() / bytesPerSecond
                            }
                        }
                        outputEnded = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }

            durationMs = (decodedSeconds * 1_000.0).toLong()
            completedNormally = outputEnded && !stopped.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Walkie file playback stopped: ${error.message}")
        } finally {
            stopped.set(true)
            runCatching { onLevel?.invoke(0f) }
            releaseTrack()
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor?.release() }
            runCatching { onFinished?.invoke(completedNormally, durationMs) }
        }
    }
}
