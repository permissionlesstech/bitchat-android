
package com.bitchat.android.features.voice

import android.content.Context
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Simple MediaRecorder wrapper that records to M4A (AAC) for wide compatibility.
 * The resulting file has MIME audio/mp4.
 */
class VoiceRecorder(
    private val context: Context,
    private val liveTarget: LiveVoiceTarget? = null,
    private val burstID: ByteArray? = null
) {
    companion object { private const val TAG = "VoiceRecorder" }

    private var recorder: MediaRecorder? = null
    private var liveCapture: LiveVoiceCapture? = null
    private val _amplitude = MutableStateFlow(0)
    val amplitude: StateFlow<Int> = _amplitude.asStateFlow()

    private var outFile: File? = null
    private var startedAtMs: Long = 0L
    /** When [finishInput] ended the recording, or 0 while it runs. */
    private var finishedAtMs: Long = 0L

    var burstIDHex: String? = null
        private set

    var lastDurationMs: Long = 0L
        private set

    var streamedLiveOverMesh: Boolean = false
        private set

    val isLive: Boolean
        get() = liveCapture != null && streamedLiveOverMesh

    fun start(): File? {
        stop() // ensure previous session closed
        burstIDHex = null
        lastDurationMs = 0L
        streamedLiveOverMesh = false
        startedAtMs = 0L

        val validBurstID = burstID?.takeIf { it.size == VoiceBurstPacket.BURST_ID_SIZE }
        if (liveTarget != null) {
            val effectiveBurstID = validBurstID?.copyOf() ?: VoiceBurstPacket.makeBurstID()
            val directory = File(context.filesDir, "voicenotes/outgoing")
            val capture = LiveVoiceCapture(directory, liveTarget, effectiveBurstID)
            val liveFile = capture.start()
            if (liveFile != null) {
                liveCapture = capture
                outFile = liveFile
                burstIDHex = VoiceBurstPacket.burstIDHex(effectiveBurstID)
                streamedLiveOverMesh = true
                startedAtMs = System.currentTimeMillis()
                return liveFile
            }
            return startClassic(validBurstID)
        }
        if (validBurstID != null) {
            val effectiveBurstID = validBurstID.copyOf()
            val directory = File(context.filesDir, "voicenotes/outgoing")
            val capture = LiveVoiceCapture(directory, LiveVoiceTarget { }, effectiveBurstID)
            val liveFile = capture.start()
            if (liveFile != null) {
                liveCapture = capture
                outFile = liveFile
                burstIDHex = VoiceBurstPacket.burstIDHex(effectiveBurstID)
                streamedLiveOverMesh = false
                startedAtMs = System.currentTimeMillis()
                return liveFile
            }
            return startClassic(effectiveBurstID)
        }
        return startClassic(null)
    }

    private fun startClassic(classicBurstID: ByteArray?): File? {
        var opened: MediaRecorder? = null
        var target: File? = null
        return try {
            val dir = File(context.filesDir, "voicenotes/outgoing").apply { mkdirs() }
            val hex = classicBurstID
                ?.takeIf { it.size == VoiceBurstPacket.BURST_ID_SIZE }
                ?.let(VoiceBurstPacket::burstIDHex)
            val name = if (hex != null) {
                "voice_$hex.m4a"
            } else {
                "voice_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".m4a"
            }
            val file = File(dir, name)
            target = file
            val rec = MediaRecorder()
            opened = rec
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioChannels(1)
            // Target: 16 kHz AAC @ 20 kbps ≈ 2.5 KB/sec
            // Lower sample rate and bitrate for compact, speech-optimized recordings
            rec.setAudioSamplingRate(16000)
            rec.setAudioEncodingBitRate(20_000)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            outFile = file
            burstIDHex = hex
            streamedLiveOverMesh = false
            startedAtMs = System.currentTimeMillis()
            file
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording: ${e.message}")
            // Without a microphone every attempt ends here, so leave nothing behind.
            runCatching { opened?.release() }
            runCatching { target?.delete() }
            null
        }
    }

    fun pollAmplitude(): Int {
        return try {
            val amp = liveCapture?.pollAmplitude() ?: recorder?.maxAmplitude ?: 0
            _amplitude.value = amp
            amp
        } catch (_: Exception) { 0 }
    }

    fun stop(canceled: Boolean = false): File? {
        liveCapture?.let { capture ->
            val file = capture.stop(canceled)
            val elapsedMs = recordedMs()
            lastDurationMs = if (file != null && !canceled) {
                capture.lastDurationMs.takeIf { it > 0L } ?: elapsedMs
            } else 0L
            liveCapture = null
            outFile = null
            startedAtMs = 0L
            finishedAtMs = 0L
            return file
        }
        releaseRecorder()
        val f = outFile
        val elapsedMs = recordedMs()
        outFile = null
        startedAtMs = 0L
        finishedAtMs = 0L
        if (canceled) {
            lastDurationMs = 0L
            f?.delete()
            return null
        }
        lastDurationMs = if (f != null) elapsedMs else 0L
        return f
    }

    /** Ends the recording at its length limit. [stop] then decides whether it is kept. */
    fun finishInput() {
        if (startedAtMs > 0L && finishedAtMs == 0L) finishedAtMs = System.currentTimeMillis()
        liveCapture?.finishInput() ?: releaseRecorder()
    }

    private fun recordedMs(): Long {
        if (startedAtMs == 0L) return 0L
        val end = if (finishedAtMs > 0L) finishedAtMs else System.currentTimeMillis()
        return (end - startedAtMs).coerceAtLeast(0L)
    }

    private fun releaseRecorder() {
        recorder?.apply {
            try { stop() } catch (_: Exception) {}
            try { reset() } catch (_: Exception) {}
            try { release() } catch (_: Exception) {}
        }
        recorder = null
    }
}
