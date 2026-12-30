package com.bitchat.android.features.video

import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import com.bitchat.android.features.voice.PttAudioPlayer
import java.util.TreeMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sound of one live video stream being watched.
 *
 * Every unit is decoded as it arrives and played when the stream's [clock] says its moment is
 * due, which is the same clock the pictures follow, so the two stay together. Where a unit is
 * missing, because it was lost or because the sender heard only silence and sent nothing,
 * silence of the same length is played and the sound after it is still on time.
 *
 * [onPcm] receives all decoded sound in stream order, heard or not, for the recording, and
 * [onQuiet] is called once each time none came for [QUIET_MS].
 */
internal class LiveAudioPlayout(
    private val audioCodec: LiveVideoAudioCodec,
    private val clock: LivePlayoutClock,
    private val nowMs: () -> Long,
    private val onPcm: ((LivePcmChunk) -> Unit)? = null,
    private val onQuiet: (() -> Unit)? = null,
    /** Diagnostics: (ptsMs, `System.nanoTime()` at which the chunk reaches the speaker). */
    private val onPlayed: ((Long, Long) -> Unit)? = null,
    /** Diagnostics: play at zero volume. */
    private val silent: Boolean = false
) {
    private companion object {
        const val TAG = "LiveAudioPlayout"
        /** Sound kept queued in the speaker's own buffer, so a late wake-up is not heard. */
        const val TARGET_BUFFER_MS = 100L
        /** Longest wait for the speaker's buffer to play out when a stream ends. */
        const val MAX_TAIL_MS = 400L
        /** How far the sound may be from its clock before it jumps back into step. */
        const val RESYNC_MS = 80L
        /** Chunks this close to the play position continue it without a gap. */
        const val JOIN_TOLERANCE_MS = 5L
        const val SILENCE_STEP_MS = 20L
        const val MAX_PENDING_MS = 4_000L
        const val QUEUE_CAPACITY = 256
        const val QUIET_MS = 5_000L
    }

    private class QueuedUnit(
        val ptsMs: Long,
        val data: ByteArray,
        /** Set on a marker that carries no sound: released once everything before it is decoded. */
        val decoded: java.util.concurrent.CountDownLatch? = null
    )

    private val queue = LinkedBlockingQueue<QueuedUnit>(QUEUE_CAPACITY)
    private val stopped = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    @Volatile private var audible = false
    private val worker = Thread(::loop, "bitchat-video-audio-out").also(Thread::start)

    fun submit(ptsMs: Long, unit: ByteArray) {
        if (stopped.get() || finishing.get()) return
        // A full queue means the thread is stuck; newer sound is worth more than older.
        if (!queue.offer(QueuedUnit(ptsMs, unit))) {
            queue.poll()?.decoded?.countDown()
            queue.offer(QueuedUnit(ptsMs, unit))
        }
    }

    /**
     * Waits until every unit submitted so far went through the decoder (and [onPcm]), so a
     * recording can be closed. False when that took longer than [timeoutMs].
     */
    fun awaitDecoded(timeoutMs: Long): Boolean {
        if (stopped.get() || !worker.isAlive) return true
        val latch = java.util.concurrent.CountDownLatch(1)
        if (!queue.offer(QueuedUnit(0L, ByteArray(0), latch))) return false
        return runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    /** Whether the sound goes to the speaker; decoding for the recording continues either way. */
    fun setAudible(value: Boolean) {
        audible = value
    }

    /** No more sound will come: play what is due, then finish. */
    fun finishAfterDrain() = finishing.set(true)

    fun stop() {
        stopped.set(true)
        worker.interrupt()
    }

    private fun loop() {
        var decoder: LiveAudioDecoder? = null
        var track: AudioTrack? = null
        var framesWritten = 0L
        var playPtsMs: Long? = null
        val pending = TreeMap<Long, LivePcmChunk>()
        var lastPcmMs: Long? = null
        // How full the speaker's buffer is kept: all of it, see openTrack.
        var fillMs = TARGET_BUFFER_MS
        val silence = ShortArray((SILENCE_STEP_MS * LiveAudio.SAMPLES_PER_MS).toInt())

        fun bufferedMs(audioTrack: AudioTrack): Long {
            val head = audioTrack.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            return ((framesWritten and 0xFFFF_FFFFL) - head).coerceAtLeast(0L) / LiveAudio.SAMPLES_PER_MS
        }

        // What is being written to the speaker, and how much of it is still to go. Writes never
        // wait for room: this thread also decodes, and must not fall behind doing it.
        var writing: ShortArray? = null
        var writeFrom = 0
        var writeEnd = 0

        /** Writes on; false when the speaker's buffer is full and the rest has to wait. */
        fun flush(audioTrack: AudioTrack): Boolean {
            val samples = writing ?: return true
            val left = writeEnd - writeFrom
            val written = if (left <= 0) 0 else audioTrack.write(samples, writeFrom, left, AudioTrack.WRITE_NON_BLOCKING)
            if (written < 0) throw IllegalStateException("speaker write failed: $written")
            framesWritten += written
            writeFrom += written
            if (writeFrom < writeEnd) return false
            writing = null
            return true
        }

        fun write(samples: ShortArray, offset: Int, count: Int) {
            if (count <= 0) return
            writing = samples
            writeFrom = offset
            writeEnd = offset + count
        }

        fun releaseTrack() {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            track = null
            framesWritten = 0L
            playPtsMs = null
            writing = null
        }

        /** Tops the speaker's buffer up with whatever the clock says belongs there next. */
        fun playDue(audioTrack: AudioTrack) {
            var guard = 0
            while (guard++ < 64) {
                if (!flush(audioTrack)) return
                val buffered = bufferedMs(audioTrack)
                if (buffered >= fillMs) return
                // What is written now is heard once the buffer in front of it has played.
                val wanted = clock.ptsDueAt(nowMs() + buffered) ?: return
                var position = playPtsMs ?: wanted
                val drift = wanted - position
                if (drift > RESYNC_MS) {
                    // Behind the clock: skip ahead rather than stay late for good.
                    position = wanted
                } else if (drift < -RESYNC_MS) {
                    // Ahead of the clock: hold with silence until the clock catches up.
                    write(silence, 0, minOf(-drift, SILENCE_STEP_MS).toInt() * LiveAudio.SAMPLES_PER_MS)
                    playPtsMs = position
                    continue
                }
                while (pending.isNotEmpty()) {
                    val first = pending.firstEntry()!!.value
                    if (first.ptsMs + first.durationMs > position) break
                    pending.pollFirstEntry()
                }
                val next = pending.firstEntry()?.value
                if (next != null && next.ptsMs <= position + JOIN_TOLERANCE_MS) {
                    pending.pollFirstEntry()
                    val skip = ((position - next.ptsMs).coerceAtLeast(0L) * LiveAudio.SAMPLES_PER_MS).toInt()
                        .coerceAtMost(next.samples.size)
                    onPlayed?.invoke(next.ptsMs, System.nanoTime() + buffered * 1_000_000L)
                    write(next.samples, skip, next.samples.size - skip)
                    position = next.ptsMs + next.durationMs
                } else {
                    val gap = if (next == null) SILENCE_STEP_MS else minOf(SILENCE_STEP_MS, next.ptsMs - position)
                    write(silence, 0, gap.toInt() * LiveAudio.SAMPLES_PER_MS)
                    position += gap
                }
                playPtsMs = position
            }
        }

        try {
            while (!stopped.get()) {
                // Everything that has arrived is decoded before the speaker is topped up.
                var unit = queue.poll(10L, TimeUnit.MILLISECONDS)
                while (unit != null) {
                    val marker = unit.decoded
                    if (marker != null) {
                        marker.countDown()
                    } else {
                        val active = decoder ?: LiveAudioDecoder(audioCodec).also { decoder = it }
                        for (chunk in active.decode(unit.ptsMs, unit.data)) {
                            onPcm?.invoke(chunk)
                            lastPcmMs = nowMs()
                            // Kept even while muted, so unmuting is heard at once.
                            pending[chunk.ptsMs] = chunk
                        }
                        while (pending.size > 1 && pending.lastKey() - pending.firstKey() > MAX_PENDING_MS) {
                            pending.pollFirstEntry()
                        }
                    }
                    unit = queue.poll()
                }
                if (lastPcmMs?.let { nowMs() - it >= QUIET_MS } == true) {
                    onQuiet?.invoke()
                    lastPcmMs = null
                }
                if (audible) {
                    val audioTrack = track ?: openTrack().also {
                        track = it
                        fillMs = (it.bufferSizeInFrames / LiveAudio.SAMPLES_PER_MS).toLong().coerceAtLeast(SILENCE_STEP_MS)
                    }
                    playDue(audioTrack)
                } else {
                    if (track != null) releaseTrack()
                    // Nobody listens: forget sound whose moment has passed.
                    val passed = clock.ptsDueAt(nowMs())
                    while (passed != null && pending.isNotEmpty()) {
                        val first = pending.firstEntry()!!.value
                        if (first.ptsMs + first.durationMs > passed) break
                        pending.pollFirstEntry()
                    }
                }
                if (finishing.get() && queue.isEmpty() && pending.isEmpty()) break
            }
            // Let what is already in the speaker's buffer play out.
            track?.let { audioTrack ->
                if (!stopped.get()) Thread.sleep(bufferedMs(audioTrack).coerceAtMost(MAX_TAIL_MS))
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Live video sound stopped: ${error.message}")
        } finally {
            releaseTrack()
            decoder?.release()
            while (true) {
                val left = queue.poll() ?: break
                left.decoded?.countDown()
            }
        }
    }

    /**
     * A streaming track starts to play only once enough has been written: its whole buffer
     * before Android 12, a threshold that defaults to the buffer it was created with since.
     * What is written is heard one buffer later. So the buffer is made as short as the phone
     * allows down to [TARGET_BUFFER_MS], is always kept full, and the threshold is lowered
     * where there is one.
     */
    private fun openTrack(): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(
            LiveAudio.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val wantedFrames = (TARGET_BUFFER_MS * LiveAudio.SAMPLES_PER_MS).toInt()
        val track = AudioTrack.Builder()
            .setAudioAttributes(PttAudioPlayer.playbackAttributes())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(LiveAudio.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, wantedFrames * 2))
            .build()
        // The phone may have handed out more room than asked for; use only the target.
        runCatching { track.setBufferSizeInFrames(wantedFrames) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                track.setStartThresholdInFrames((SILENCE_STEP_MS * LiveAudio.SAMPLES_PER_MS).toInt())
            }
        }
        if (silent) track.setVolume(0f)
        track.play()
        return track
    }
}
