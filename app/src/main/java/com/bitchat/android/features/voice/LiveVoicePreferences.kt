package com.bitchat.android.features.voice

import android.content.Context
import androidx.core.content.edit

/**
 * One preference gates live PTT sending and playback; finalized voice notes remain available.
 *
 * Live voice is opt-in: it streams before the press is released and plays strangers out loud,
 * so it stays off until the user turns it on, and a panic wipe returns it to off.
 */
object LiveVoicePreferences {
    private const val PREFERENCES = "bitchat_settings"
    private const val ENABLED = "ptt.liveVoiceEnabled"
    const val DEFAULT_ENABLED = false

    fun isEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(ENABLED, DEFAULT_ENABLED)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit { putBoolean(ENABLED, enabled) }
    }

    /** Forgets the user's choice so the next read returns [DEFAULT_ENABLED]. Used by panic wipe. */
    fun reset(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit { remove(ENABLED) }
    }
}
