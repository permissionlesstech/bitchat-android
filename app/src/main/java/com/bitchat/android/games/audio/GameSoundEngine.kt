package com.bitchat.android.games.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Sandbox-safe procedural sound effect synthesizer for Mesh Games v1.
 *
 * Scripts may request only allowlisted sound IDs via `{ type: "sound", id: "..." }`.
 * Audio samples are synthesized in-memory as 16-bit PCM (zero binary asset bloat, zero
 * external network/file decoding surface) and played asynchronously on `Dispatchers.IO`.
 */
class GameSoundEngine(
    private val playbackEnabled: Boolean = true
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pcmCache = ConcurrentHashMap<GameSoundId, ShortArray>()

    private val _soundEnabled = MutableStateFlow(true)
    val soundEnabled: StateFlow<Boolean> = _soundEnabled.asStateFlow()

    fun toggleSound() {
        _soundEnabled.value = !_soundEnabled.value
    }

    fun setSoundEnabled(enabled: Boolean) {
        _soundEnabled.value = enabled
    }

    fun play(rawId: String, delayMs: Long = 0L) {
        if (!playbackEnabled || !_soundEnabled.value) return
        val id = GameSoundId.fromWireId(rawId) ?: return
        val clampedDelay = delayMs.coerceIn(0L, 1_000L)
        scope.launch {
            if (clampedDelay > 0L) delay(clampedDelay)
            if (!_soundEnabled.value) return@launch
            val pcm = pcmCache.computeIfAbsent(id, ::synthesize)
            playPcm(pcm)
        }
    }

    fun resetForPanic() {
        _soundEnabled.value = true
        pcmCache.clear()
    }

    private fun playPcm(samples: ShortArray) {
        runCatching {
            val byteCount = samples.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(byteCount)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            try {
                track.write(samples, 0, samples.size)
                track.play()
                val durationMs = (samples.size * 1000L) / SAMPLE_RATE + 40L
                Thread.sleep(durationMs)
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    internal fun synthesize(id: GameSoundId): ShortArray = when (id) {
        GameSoundId.CHESS_SELECT -> renderWoodTap(durationMs = 24, baseHz = 420.0, overtoneHz = 980.0, gain = 0.28, decayRate = 180.0)
        GameSoundId.CHESS_MOVE -> renderWoodTap(durationMs = 52, baseHz = 235.0, overtoneHz = 590.0, gain = 0.65, decayRate = 85.0)
        GameSoundId.CHESS_CAPTURE -> mixAtOffset(
            primary = renderWoodTap(durationMs = 58, baseHz = 290.0, overtoneHz = 760.0, gain = 0.78, decayRate = 78.0),
            secondary = renderWoodTap(durationMs = 45, baseHz = 185.0, overtoneHz = 460.0, gain = 0.55, decayRate = 92.0),
            offsetMs = 24
        )
        GameSoundId.CHESS_CASTLE -> mixAtOffset(
            primary = renderWoodTap(durationMs = 50, baseHz = 230.0, overtoneHz = 570.0, gain = 0.62, decayRate = 88.0),
            secondary = renderWoodTap(durationMs = 52, baseHz = 265.0, overtoneHz = 640.0, gain = 0.62, decayRate = 85.0),
            offsetMs = 72
        )
        GameSoundId.CHESS_CHECK -> mixAtOffset(
            primary = renderWoodTap(durationMs = 55, baseHz = 250.0, overtoneHz = 620.0, gain = 0.68, decayRate = 80.0),
            secondary = renderChime(durationMs = 150, freqs = doubleArrayOf(880.0, 1318.5), gain = 0.36, decayRate = 24.0),
            offsetMs = 15
        )
        GameSoundId.CHESS_GAME_OVER -> mixAtOffset(
            primary = renderChime(durationMs = 140, freqs = doubleArrayOf(523.25, 659.25), gain = 0.42, decayRate = 18.0),
            secondary = renderChime(durationMs = 240, freqs = doubleArrayOf(659.25, 783.99, 1046.5), gain = 0.45, decayRate = 12.0),
            offsetMs = 110
        )
        GameSoundId.UI_CLICK -> renderWoodTap(durationMs = 20, baseHz = 520.0, overtoneHz = 1100.0, gain = 0.25, decayRate = 200.0)
    }

    /** Synthesizes a woody knock: short deterministic micro-transient + damped wooden body partials. */
    private fun renderWoodTap(
        durationMs: Int,
        baseHz: Double,
        overtoneHz: Double,
        gain: Double,
        decayRate: Double
    ): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        var lfsr = 0x5EED_1234
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-decayRate * t)
            // Deterministic micro-click transient during first 3.5 ms (wood contact)
            lfsr = lfsr xor (lfsr shl 13)
            lfsr = lfsr xor (lfsr ushr 17)
            lfsr = lfsr xor (lfsr shl 5)
            val noise = (lfsr and 0xFFFF) / 32768.0 - 1.0
            val click = if (t < 0.0035) noise * exp(-700.0 * t) * 0.55 else 0.0
            val body = (
                sin(2.0 * PI * baseHz * t) * 0.62 +
                    sin(2.0 * PI * overtoneHz * t) * 0.28 +
                    sin(2.0 * PI * (overtoneHz * 1.92) * t) * 0.10
                ) * env
            val sample = ((body + click) * gain).coerceIn(-1.0, 1.0)
            out[i] = (sample * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun renderChime(
        durationMs: Int,
        freqs: DoubleArray,
        gain: Double,
        decayRate: Double
    ): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        val norm = 1.0 / freqs.size.coerceAtLeast(1)
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val attack = (t / 0.004).coerceAtMost(1.0)
            val env = attack * exp(-decayRate * t)
            var sum = 0.0
            for (f in freqs) sum += sin(2.0 * PI * f * t)
            val sample = (sum * norm * env * gain).coerceIn(-1.0, 1.0)
            out[i] = (sample * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun mixAtOffset(primary: ShortArray, secondary: ShortArray, offsetMs: Int): ShortArray {
        val offsetSamples = (SAMPLE_RATE * offsetMs) / 1000
        val total = maxOf(primary.size, offsetSamples + secondary.size)
        val out = ShortArray(total)
        for (i in 0 until total) {
            val a = if (i < primary.size) primary[i].toInt() else 0
            val j = i - offsetSamples
            val b = if (j in secondary.indices) secondary[j].toInt() else 0
            out[i] = (a + b).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    companion object {
        const val SAMPLE_RATE = 44_100
    }
}

enum class GameSoundId(val wireId: String) {
    CHESS_SELECT("chess_select"),
    CHESS_MOVE("chess_move"),
    CHESS_CAPTURE("chess_capture"),
    CHESS_CASTLE("chess_castle"),
    CHESS_CHECK("chess_check"),
    CHESS_GAME_OVER("chess_game_over"),
    UI_CLICK("ui_click");

    companion object {
        fun fromWireId(id: String): GameSoundId? =
            entries.find { it.wireId == id.trim().lowercase() }
    }
}
