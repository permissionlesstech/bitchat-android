package com.bitchat.android.features.video

/** The sound of a stream that is being received: played while it may be heard, and recorded as AAC. */
internal class LiveVideoSound(
    private val clock: LivePlayoutClock,
    private val nowMs: () -> Long,
    private val trace: LiveVideoPlayoutTrace?,
    private val config: () -> LiveVideoConfig?,
    private val writer: () -> AsyncMp4Writer?
) {
    private val lock = Any()
    private var playout: LiveAudioPlayout? = null
    private var recorder: LiveAudioRecorder? = null

    fun submit(unit: LiveVideoOutput.Audio) {
        synchronized(lock) {
            if (recorder == null) {
                // AAC units go into the recording as they are.
                writer()?.writeAudio(unit.data, unit.ptsMs * 1_000L)
            }
            playout?.submit(unit.ptsMs, unit.data)
        }
    }

    /** Turns the sound on or off. [mayBeHeard] is asked under the lock, so the latest answer wins. */
    fun update(mayBeHeard: () -> Boolean) {
        synchronized(lock) {
            val config = config()
            val audible = config?.hasAudio == true && mayBeHeard()
            // Opus is decoded whether or not anyone listens, because the recording needs it as
            // AAC. An AAC stream is recorded as it is and decoded only to be heard.
            val recordsDecoded = config?.audioCodec == LiveVideoAudioCodec.OPUS_16K_MONO
            if (config != null && config.hasAudio && playout == null && (audible || recordsDecoded)) {
                open(config.audioCodec, recordsDecoded)
            }
            playout?.setAudible(audible)
            if (!audible && !recordsDecoded && playout != null) {
                playout?.stop()
                playout = null
            }
        }
    }

    private fun open(audioCodec: LiveVideoAudioCodec, recordsDecoded: Boolean) {
        val opened = if (recordsDecoded) {
            runCatching {
                LiveAudioRecorder(RECORDING_BITRATE) { frame, ptsUs -> writer()?.writeAudio(frame, ptsUs) }
            }.getOrNull()
        } else {
            null
        }
        recorder = opened
        playout = LiveAudioPlayout(
            audioCodec = audioCodec,
            clock = clock,
            nowMs = nowMs,
            onPcm = opened?.let { active -> { chunk -> runCatching { active.write(chunk) } } },
            onQuiet = opened?.let { active -> { runCatching { active.rest() } } },
            onPlayed = trace?.let { trace ->
                { ptsMs, heardNs -> trace.add(trace.audioPlayed, ptsMs, heardNs) }
            },
            silent = trace != null
        )
    }

    /** Stops the sound. [playOut] lets what is already due be heard first. */
    fun close(playOut: Boolean) {
        synchronized(lock) {
            val playing = playout
            val recording = recorder
            playout = null
            recorder = null
            // The recording gets every unit that arrived before it is closed.
            if (recording != null) playing?.awaitDecoded(DECODE_WAIT_MS)
            if (playOut) playing?.finishAfterDrain() else playing?.stop()
            recording?.finish()
        }
    }

    private companion object {
        /** Bitrate of the sound in the viewer's own recording. */
        const val RECORDING_BITRATE = 16_000
        const val DECODE_WAIT_MS = 300L
    }
}
