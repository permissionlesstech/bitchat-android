package com.bitchat.watch.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Tactile accents for the watch's important moments. Uses predefined vibration effects so
 * the feel stays consistent with the rest of Wear OS.
 */
object WearHaptics {
    /** Firm knock: recording started, message received. */
    fun knock(context: Context) = vibrate(context, VibrationEffect.EFFECT_HEAVY_CLICK)

    /** Crisp click: recording stopped, message sent. */
    fun click(context: Context) = vibrate(context, VibrationEffect.EFFECT_CLICK)

    /** Double tap: destructive/cancel confirmation. */
    fun reject(context: Context) = vibrate(context, VibrationEffect.EFFECT_DOUBLE_CLICK)

    /** Light tick: small confirmations. */
    fun tick(context: Context) = vibrate(context, VibrationEffect.EFFECT_TICK)

    /** Someone asks for help: unlike anything else, and long enough to be felt on the move. */
    fun alarm(context: Context) = vibrate(context, VibrationEffect.createWaveform(ALARM_MS, -1))

    /** Pause and pulse in turns; the notification of a check-in feels the same. */
    val ALARM_MS = longArrayOf(0, 220, 120, 220, 120, 420)

    private fun vibrate(context: Context, effect: Int) =
        vibrate(context, VibrationEffect.createPredefined(effect))

    private fun vibrate(context: Context, effect: VibrationEffect) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        } ?: return
        vibrator.vibrate(effect)
    }
}
