package com.bitchat.android.onboarding

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class AccessPrompt { NEARBY, NOTIFICATIONS, BACKGROUND_ACTIVITY }

/**
 * Remembers what the user turned down, so nobody is asked twice in a row: a declined prompt gets
 * one second chance a few days later and then stays quiet.
 */
@Singleton
class PromptHistory internal constructor(
    context: Context,
    private val now: () -> Long
) {
    companion object {
        internal const val MAX_ASKS = 2
        internal val SECOND_CHANCE_AFTER_MS = TimeUnit.DAYS.toMillis(3)

        // Written by the onboarding screens of earlier versions.
        private const val LEGACY_NOTIFICATIONS_ASKED =
            "optional_permission_requested_android.permission.POST_NOTIFICATIONS"
        private const val LEGACY_BATTERY_SKIPPED = "battery_optimization_skipped"
    }

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, System::currentTimeMillis)

    // Kept across a panic wipe: these are device choices, not user content.
    private val prefs = context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE)
    private val legacySettings = context.getSharedPreferences("bitchat_settings", Context.MODE_PRIVATE)

    fun hasDeclined(prompt: AccessPrompt): Boolean = declineCount(prompt) > 0

    fun isDue(prompt: AccessPrompt): Boolean {
        val declines = declineCount(prompt)
        return declines == 0 ||
            (declines < MAX_ASKS && now() - prefs.getLong(timeKey(prompt), 0L) >= SECOND_CHANCE_AFTER_MS)
    }

    fun recordDeclined(prompt: AccessPrompt) {
        prefs.edit {
            putInt(countKey(prompt), declineCount(prompt) + 1)
            putLong(timeKey(prompt), now())
        }
    }

    private fun declineCount(prompt: AccessPrompt): Int = prefs.getInt(countKey(prompt), legacyCount(prompt))

    private fun legacyCount(prompt: AccessPrompt): Int = when (prompt) {
        AccessPrompt.NEARBY -> 0
        // Asked for among everything else, before there was anyone to hear from.
        AccessPrompt.NOTIFICATIONS -> if (prefs.getBoolean(LEGACY_NOTIFICATIONS_ASKED, false)) 1 else 0
        // Skipped on a screen that was about nothing else.
        AccessPrompt.BACKGROUND_ACTIVITY ->
            if (legacySettings.getBoolean(LEGACY_BATTERY_SKIPPED, false)) MAX_ASKS else 0
    }

    private fun countKey(prompt: AccessPrompt) = "prompt_declined_count_${prompt.name}"
    private fun timeKey(prompt: AccessPrompt) = "prompt_declined_at_${prompt.name}"
}
