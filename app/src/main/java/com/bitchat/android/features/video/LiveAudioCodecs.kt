package com.bitchat.android.features.video

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Sound of a live video stream, as every stage after the decoder sees it: 16 kHz mono PCM. */
object LiveAudio {
    const val SAMPLE_RATE = 16_000
    const val SAMPLES_PER_MS = SAMPLE_RATE / 1_000

    /** Root mean square of [count] samples, 0…32768. */
    fun level(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (index in 0 until count) {
            val sample = samples[index].toDouble()
            sum += sample * sample
        }
        return sqrt(sum / count)
    }
}

/** The few facts about Opus packets this code needs; RFC 6716 section 3.1. */
object OpusPackets {
    private const val MIME = "audio/opus"

    /** Length of [packet] in microseconds, or 0 when its first bytes make no sense. */
    fun durationUs(packet: ByteArray): Long {
        if (packet.isEmpty()) return 0L
        val toc = packet[0].toInt() and 0xFF
        val config = toc ushr 3
        val frameUs = when {
            config < 12 -> longArrayOf(10_000L, 20_000L, 40_000L, 60_000L)[config and 3]
            config < 16 -> if (config and 1 == 0) 10_000L else 20_000L
            else -> longArrayOf(2_500L, 5_000L, 10_000L, 20_000L)[config and 3]
        }
        val frames = when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size < 2) return 0L else packet[1].toInt() and 0x3F
        }
        return frameUs * frames
    }

    /** `OpusHead` for a mono stream; the decoder needs it before the first packet. */
    fun head(): ByteArray = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("OpusHead".toByteArray(Charsets.US_ASCII))
        put(1) // version
        put(1) // channels
        putShort(0) // pre-skip: a viewer may join anywhere, so nothing is skipped
        putInt(LiveAudio.SAMPLE_RATE)
        putShort(0) // output gain
        put(0) // mapping family: mono/stereo
    }.array()

    fun encoderFormat(bitrate: Int): MediaFormat =
        MediaFormat.createAudioFormat(MIME, LiveAudio.SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, OpusEncoder.FRAME_SAMPLES * 8)
        }

    /** Decoders hand back 48 kHz whatever went in, so that is what the format names. */
    fun decoderFormat(): MediaFormat = MediaFormat.createAudioFormat(MIME, 48_000, 1).apply {
        setByteBuffer("csd-0", ByteBuffer.wrap(head()))
        setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0L).apply { flip() })
        setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0L).apply { flip() })
    }

    /** Android gained an Opus encoder with API 29; older phones stream AAC. */
    fun encoderAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(
            MediaFormat.createAudioFormat(MIME, LiveAudio.SAMPLE_RATE, 1)
        ) != null
    }.getOrDefault(false)
}

/** Opus 16 kHz mono encoder; hands out one packet at a time, in order. */
class OpusEncoder(bitrate: Int) {
    companion object {
        /** 20 ms: the frame length the encoder works in. */
        const val FRAME_SAMPLES = 320
        private const val TIMEOUT_US = 10_000L
    }

    private val codec = MediaCodec.createEncoderByType("audio/opus").apply {
        configure(OpusPackets.encoderFormat(bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    }

    /** Queues PCM; blocks briefly on backpressure while draining output through [onPacket]. */
    fun encode(samples: ShortArray, count: Int, ptsUs: Long, endOfStream: Boolean, onPacket: (ByteArray, Long) -> Unit) {
        val deadline = System.nanoTime() + 1_000_000_000L
        while (true) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val input = codec.getInputBuffer(index) ?: error("Opus encoder returned a null input buffer")
                input.clear()
                input.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, 0, count)
                codec.queueInputBuffer(index, 0, count * 2, ptsUs, if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                drain(endOfStream, onPacket)
                return
            }
            drain(false, onPacket)
            if (System.nanoTime() > deadline) error("Opus encoder input remained unavailable")
        }
    }

    private fun drain(endOfStream: Boolean, onPacket: (ByteArray, Long) -> Unit) {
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
                onPacket(ByteArray(info.size).also(buffer::get), info.presentationTimeUs)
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
 * Decides which stretches of microphone sound are worth sending.
 *
 * Most of a conversation is one side listening, and a room's background hum costs as many
 * packets as speech does. The gate follows the quietest level it hears as the room's floor
 * and passes sound that rises clearly above it, plus a short tail so word endings survive.
 * Viewers play silence for what was not sent.
 */
class LiveAudioGate(
    private val hangoverFrames: Int = 20,
    private val openingFrames: Int = 25
) {
    private companion object {
        /** Quieter than this is silence in any room (about -51 dBFS). */
        const val MIN_SPEECH_LEVEL = 90.0
        const val SPEECH_OVER_FLOOR = 2.5
        /** Sound this loud is never taken for background, however steady it is. */
        const val MAX_FLOOR = 1_000.0
        const val MIN_FLOOR = 20.0
        /** The floor creeps up so it can follow a room that got noisier: doubles in about 7 s. */
        const val FLOOR_RISE = 1.002
    }

    private var floor = -1.0
    private var frames = 0
    private var sinceActive = Int.MAX_VALUE / 2

    /** Whether the 20 ms frame with RMS [level] (0…32768) should be sent. */
    fun pass(level: Double): Boolean {
        frames++
        floor = if (floor < 0) level else minOf(level, floor * FLOOR_RISE)
        floor = floor.coerceIn(MIN_FLOOR, MAX_FLOOR)
        val speech = level > maxOf(MIN_SPEECH_LEVEL, floor * SPEECH_OVER_FLOOR)
        sinceActive = if (speech) 0 else sinceActive + 1
        // The first moments always go out, so a viewer's sound path starts with the picture.
        return frames <= openingFrames || sinceActive <= hangoverFrames
    }
}

/** Decoded sound: [samples] at 16 kHz mono, starting at stream time [ptsMs]. */
class LivePcmChunk(val ptsMs: Long, val samples: ShortArray) {
    val durationMs: Long get() = samples.size.toLong() / LiveAudio.SAMPLES_PER_MS
}

/**
 * Decodes the audio units of a live stream to 16 kHz mono PCM. One unit goes in, the sound
 * decoded so far comes out; a codec may hold some back until the next unit.
 */
class LiveAudioDecoder(private val audioCodec: LiveVideoAudioCodec) {
    private companion object {
        const val TIMEOUT_US = 10_000L
        const val AAC_UNIT_US = 64_000L
    }

    private val codec: MediaCodec
    private var outputRate = if (audioCodec == LiveVideoAudioCodec.OPUS_16K_MONO) 48_000 else LiveAudio.SAMPLE_RATE
    private var outputChannels = 1
    private val info = MediaCodec.BufferInfo()

    init {
        val format = when (audioCodec) {
            LiveVideoAudioCodec.OPUS_16K_MONO -> OpusPackets.decoderFormat()
            else -> AacEncoder.mediaFormat()
        }
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
            configure(format, null, null, 0)
            start()
        }
    }

    fun decode(ptsMs: Long, unit: ByteArray): List<LivePcmChunk> {
        val output = ArrayList<LivePcmChunk>(4)
        when (audioCodec) {
            LiveVideoAudioCodec.OPUS_16K_MONO -> {
                var ptsUs = ptsMs * 1_000L
                // A malformed unit is dropped whole: its packet boundaries cannot be trusted.
                LiveAudioFrames.unpack(unit)?.forEach { packet ->
                    queue(packet, ptsUs, output)
                    ptsUs += OpusPackets.durationUs(packet).takeIf { it > 0 } ?: 20_000L
                }
            }
            else -> queue(unit, ptsMs * 1_000L, output)
        }
        drain(output)
        return output
    }

    private fun queue(data: ByteArray, ptsUs: Long, output: MutableList<LivePcmChunk>) {
        repeat(20) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val input = codec.getInputBuffer(index) ?: return
                input.clear()
                if (data.size > input.remaining()) {
                    codec.queueInputBuffer(index, 0, 0, ptsUs, 0)
                    return
                }
                input.put(data)
                codec.queueInputBuffer(index, 0, data.size, ptsUs, 0)
                return
            }
            drain(output)
        }
    }

    private fun drain(output: MutableList<LivePcmChunk>) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val pcm = ShortArray(shorts.remaining()).also(shorts::get)
                        val samples = toStreamRate(pcm, outputRate, outputChannels)
                        if (samples.isNotEmpty()) output += LivePcmChunk(info.presentationTimeUs / 1_000L, samples)
                    }
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    /** Mixes to mono and brings [pcm] to 16 kHz by averaging each group of source samples. */
    private fun toStreamRate(pcm: ShortArray, rate: Int, channels: Int): ShortArray {
        val perSample = channels.coerceAtLeast(1)
        val frames = pcm.size / perSample
        if (rate == LiveAudio.SAMPLE_RATE && perSample == 1) return pcm
        val step = rate.toDouble() / LiveAudio.SAMPLE_RATE
        if (step < 1.0) return ShortArray(0)
        val outputFrames = (frames / step).toInt()
        val output = ShortArray(outputFrames)
        for (index in 0 until outputFrames) {
            val from = (index * step).toInt()
            val to = maxOf(from + 1, minOf(frames, ((index + 1) * step).toInt()))
            var sum = 0L
            for (frame in from until to) {
                for (channel in 0 until perSample) sum += pcm[frame * perSample + channel]
            }
            output[index] = (sum / ((to - from) * perSample)).toInt().toShort()
        }
        return output
    }
}

/**
 * Puts decoded stream sound on the time line of a recording and hands it to an AAC encoder.
 *
 * Chunks follow one another without a gap in what is encoded: sound that was never sent, or was
 * lost, becomes silence. Only the ends of a long pause are encoded, however long the sender says
 * it was. Time stamps jump over its middle by whole AAC frames, for [AacSilence] to fill.
 */
internal class LiveAudioTimeline(private val encode: (samples: ShortArray, count: Int, ptsUs: Long) -> Unit) {
    private companion object {
        /** Gaps shorter than this are rounding between packets, not missing sound. */
        const val GAP_TOLERANCE_MS = 10L
        const val FRAME = AacEncoder.SAMPLES_PER_FRAME
        /** Silence before a jump: pushes the last sound out of the encoder, which holds some back. */
        const val FRAMES_BEFORE_JUMP = 3
        /** Silence after a jump: some encoders stamp one more frame with the time before it. */
        const val FRAMES_AFTER_JUMP = 2
    }

    private var startPtsMs = -1L
    /** Where the next sample goes, counted from the first one; includes what was jumped over. */
    private var position = 0L
    private val silence = ShortArray(FRAME)

    /** Stream time at which the next sample goes. */
    val endUs: Long
        get() = startPtsMs.coerceAtLeast(0L) * 1_000L + position * 1_000_000L / LiveAudio.SAMPLE_RATE

    fun write(chunk: LivePcmChunk) {
        if (startPtsMs < 0) startPtsMs = chunk.ptsMs
        val gapMs = chunk.ptsMs - startPtsMs - position / LiveAudio.SAMPLES_PER_MS
        // Sound that overlaps what was written already arrived twice or out of order.
        if (gapMs < -chunk.durationMs) return
        if (gapMs > GAP_TOLERANCE_MS) pause(gapMs * LiveAudio.SAMPLES_PER_MS)
        feed(chunk.samples, chunk.samples.size)
    }

    private fun pause(samples: Long) {
        // The encoder must have no half-filled frame when the time stamps jump.
        val before = (FRAME - position % FRAME) % FRAME + FRAMES_BEFORE_JUMP * FRAME
        val jump = (samples - before - FRAMES_AFTER_JUMP * FRAME).coerceAtLeast(0L) / FRAME * FRAME
        if (jump == 0L) return feedSilence(samples)
        feedSilence(before)
        position += jump
        feedSilence(samples - before - jump)
    }

    private fun feedSilence(samples: Long) {
        var left = samples
        while (left > 0) {
            val count = minOf(left, silence.size.toLong()).toInt()
            feed(silence, count)
            left -= count
        }
    }

    private fun feed(samples: ShortArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val part = minOf(FRAME, count - offset)
            encode(if (offset == 0) samples else samples.copyOfRange(offset, offset + part), part, endUs)
            position += part
            offset += part
        }
    }
}

/**
 * Re-encodes decoded stream sound to AAC for the viewer's own recording, which stays an MP4
 * every player opens. [LiveAudioTimeline] keeps the sound in step with the pictures.
 */
class LiveAudioRecorder(bitrate: Int, private val onFrame: (ByteArray, Long) -> Unit) {
    private val encoder = AacEncoder(bitrate)
    private val timeline = LiveAudioTimeline { samples, count, ptsUs ->
        encoder.encode(samples, count, ptsUs, endOfStream = false, onFrame = onFrame)
    }

    fun write(chunk: LivePcmChunk) = timeline.write(chunk)

    fun finish() {
        runCatching { encoder.encode(ShortArray(0), 0, timeline.endUs, endOfStream = true, onFrame = onFrame) }
        encoder.release()
    }
}
