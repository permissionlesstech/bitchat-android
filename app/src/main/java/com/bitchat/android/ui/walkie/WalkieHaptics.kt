package com.bitchat.android.ui.walkie

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/** Every moment on the walkie-talkie that the hand should feel. */
internal enum class WalkieHaptic {
    /** Finger lands on the key, before the microphone opens: a switch bottoming out. */
    KEY_DOWN,

    /** The microphone is open: "go ahead". */
    MIC_OPEN,

    /** The finger slid off the key: releasing now drops the audio. */
    CANCEL_ARMED,

    /** Back on the key: releasing sends again. */
    CANCEL_DISARMED,

    /** The note went out: a letter dropping into the box. */
    SENT,

    /** Too short, cancelled or failed: "nope". */
    REJECT,

    /** The tuner's needle passed a station. */
    DETENT,

    /** The needle passed a station where someone is talking right now. */
    DETENT_LIVE,

    /** The tuner came to rest on a new station: a magnet locking. */
    LOCK,

    /** Someone started talking on the tuned channel: the squelch opening. */
    INCOMING
}

/**
 * Plays [WalkieHaptic]s as composed vibration primitives where the device has them (Android 11+),
 * so a click, a thud and a rising swell each feel distinct. Anything the vibrator cannot compose
 * falls back to the closest system haptic constant, which every device supports.
 *
 * Touch-haptics settings are honoured on every path: system constants respect them natively, and
 * composed effects are played as touch feedback (Android 13+) or skipped when the setting is off.
 */
internal class WalkieHaptics(private val view: View) {
    private val vibrator: Vibrator? = view.context.walkieVibrator()
    private val supported: Set<Int> = supportedPrimitives(vibrator)
    private var lastDetentAt = 0L

    fun perform(kind: WalkieHaptic) {
        if (kind == WalkieHaptic.DETENT || kind == WalkieHaptic.DETENT_LIVE) {
            // A fast fling passes many stations a frame apart; a buzz would blur them together.
            val now = SystemClock.uptimeMillis()
            if (now - lastDetentAt < DETENT_MIN_GAP_MS) return
            lastDetentAt = now
        }
        val composed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) composition(kind) else null
        if (composed != null && vibrateComposed(composed)) return
        fallbackConstant(kind)?.let { constant -> runCatching { view.performHapticFeedback(constant) } }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun composition(kind: WalkieHaptic): VibrationEffect? {
        val low = pick(PRIMITIVE_LOW_TICK, VibrationEffect.Composition.PRIMITIVE_TICK)
        val thud = pick(PRIMITIVE_THUD, VibrationEffect.Composition.PRIMITIVE_CLICK)
        val steps: List<Triple<Int?, Float, Int>> = when (kind) {
            WalkieHaptic.KEY_DOWN -> listOf(Triple(pick(VibrationEffect.Composition.PRIMITIVE_CLICK), 1f, 0))
            WalkieHaptic.MIC_OPEN -> listOf(Triple(low, 0.55f, 0))
            WalkieHaptic.CANCEL_ARMED -> listOf(Triple(pick(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL), 0.5f, 0))
            WalkieHaptic.CANCEL_DISARMED -> listOf(Triple(pick(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE), 0.45f, 0))
            WalkieHaptic.SENT -> listOf(
                Triple(thud, 0.85f, 0),
                Triple(pick(VibrationEffect.Composition.PRIMITIVE_TICK), 0.5f, 60)
            )
            WalkieHaptic.REJECT -> listOf(
                Triple(pick(VibrationEffect.Composition.PRIMITIVE_TICK), 0.8f, 0),
                Triple(pick(VibrationEffect.Composition.PRIMITIVE_TICK), 0.8f, 70)
            )
            WalkieHaptic.DETENT -> listOf(Triple(low, 0.45f, 0))
            WalkieHaptic.DETENT_LIVE -> listOf(
                Triple(pick(PRIMITIVE_SPIN, VibrationEffect.Composition.PRIMITIVE_TICK), 0.35f, 0)
            )
            WalkieHaptic.LOCK -> listOf(Triple(thud, 0.65f, 0))
            WalkieHaptic.INCOMING -> listOf(Triple(pick(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE), 0.4f, 0))
        }
        if (steps.any { it.first == null }) return null
        return runCatching {
            val composition = VibrationEffect.startComposition()
            steps.forEach { (primitive, scale, delay) -> composition.addPrimitive(primitive!!, scale, delay) }
            composition.compose()
        }.getOrNull()
    }

    /** The first of [candidates] this vibrator can play, or null. */
    private fun pick(vararg candidates: Int): Int? = candidates.firstOrNull { it in supported }

    private fun vibrateComposed(effect: VibrationEffect): Boolean {
        val vibrator = vibrator ?: return false
        if (!view.isHapticFeedbackEnabled) return true // Off for this view: play nothing at all.
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, touchAttributes())
            } else {
                if (!systemTouchHapticsEnabled(view.context)) return true
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, SONIFICATION)
            }
            true
        }.getOrDefault(false)
    }

    private fun fallbackConstant(kind: WalkieHaptic): Int? = when (kind) {
        WalkieHaptic.KEY_DOWN -> HapticFeedbackConstants.VIRTUAL_KEY
        WalkieHaptic.MIC_OPEN,
        WalkieHaptic.CANCEL_ARMED,
        WalkieHaptic.CANCEL_DISARMED,
        WalkieHaptic.DETENT,
        WalkieHaptic.DETENT_LIVE -> HapticFeedbackConstants.CLOCK_TICK
        WalkieHaptic.SENT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        WalkieHaptic.REJECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        WalkieHaptic.LOCK -> HapticFeedbackConstants.VIRTUAL_KEY
        // A swell has no honest single-tick stand-in; the talker's name already appears.
        WalkieHaptic.INCOMING -> null
    }

    private companion object {
        const val DETENT_MIN_GAP_MS = 28L

        // Android 12 primitives, by value so the class still loads on Android 11.
        const val PRIMITIVE_THUD = 2
        const val PRIMITIVE_SPIN = 3
        const val PRIMITIVE_LOW_TICK = 8

        val SONIFICATION: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        fun touchAttributes(): VibrationAttributes =
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)

        // Every element added to `all` is a VibrationEffect.Composition.PRIMITIVE_* constant;
        // IntArray erases the @IntDef annotation before spreading into arePrimitivesSupported.
        @android.annotation.SuppressLint("WrongConstant")
        fun supportedPrimitives(vibrator: Vibrator?): Set<Int> {
            if (vibrator == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
            if (!vibrator.hasVibrator()) return emptySet()
            val all = buildList {
                add(VibrationEffect.Composition.PRIMITIVE_CLICK)
                add(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE)
                add(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE)
                add(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL)
                add(VibrationEffect.Composition.PRIMITIVE_TICK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(PRIMITIVE_THUD)
                    add(PRIMITIVE_SPIN)
                    add(PRIMITIVE_LOW_TICK)
                }
            }
            val flags = runCatching { vibrator.arePrimitivesSupported(*all.toIntArray()) }.getOrNull()
                ?: return emptySet()
            return all.filterIndexed { index, _ -> flags.getOrElse(index) { false } }.toSet()
        }

        @Suppress("DEPRECATION")
        fun systemTouchHapticsEnabled(context: Context): Boolean = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        }.getOrDefault(true)
    }
}

private fun Context.walkieVibrator(): Vibrator? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
}.getOrNull()

@Composable
internal fun rememberWalkieHaptics(): WalkieHaptics {
    val view = LocalView.current
    return remember(view) { WalkieHaptics(view) }
}
