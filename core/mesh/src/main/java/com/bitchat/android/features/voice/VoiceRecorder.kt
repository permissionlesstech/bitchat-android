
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
    private val liveTarget: LiveVoiceTarget? = null
) {
    companion object { private const val TAG = "VoiceRecorder" }

    private var recorder: MediaRecorder? = null
    private var liveCapture: LiveVoiceCapture? = null
    private val _amplitude = MutableStateFlow(0)
    val amplitude: StateFlow<Int> = _amplitude.asStateFlow()

    private var outFile: File? = null

    val isLive: Boolean
        get() = liveCapture != null

    fun start(): File? {
        stop() // ensure previous session closed
        if (liveTarget != null) {
            val directory = File(context.filesDir, "voicenotes/outgoing")
            val capture = LiveVoiceCapture(directory, liveTarget)
            val liveFile = capture.start()
            if (liveFile != null) {
                liveCapture = capture
                outFile = liveFile
                return liveFile
            }
        }
        return startClassic()
    }

    private fun startClassic(): File? {
        return try {
            val dir = File(context.filesDir, "voicenotes/outgoing").apply { mkdirs() }
            val name = "voice_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".m4a"
            val file = File(dir, name)
            val rec = MediaRecorder()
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
            file
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording: ${e.message}")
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
            liveCapture = null
            outFile = null
            return file
        }
        releaseRecorder()
        val f = outFile
        outFile = null
        if (canceled) {
            f?.delete()
            return null
        }
        return f
    }

    /** Ends the recording at its length limit. [stop] then decides whether it is kept. */
    fun finishInput() {
        liveCapture?.finishInput() ?: releaseRecorder()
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
