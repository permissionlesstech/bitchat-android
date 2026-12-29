package com.bitchat.android.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Visual theme style for the Android phone client, paired with [ThemePreference] brightness.
 *
 * Both styles share the same modern bubble/card layout and Sans + Mono typography:
 * - [Paper]: warm neutral off-white / charcoal surfaces with monochrome ink actions and bubbles.
 * - [Matrix]: pure white / true OLED black surfaces with phosphor/emerald green actions and bubbles.
 */
enum class ChatUiMode(internal val persistedName: String) {
    /** Warm neutral Soft Paper theme (migrated from the legacy `"Bubbles"` persisted value). */
    Paper("Bubbles"),
    /** Phosphor/emerald green Matrix theme (migrated from the legacy `"Matrix"` persisted value). */
    Matrix("Matrix");

    val isPaper: Boolean get() = this == Paper
    val isMatrix: Boolean get() = this == Matrix

    companion object {
        /** Parses persisted preference strings, accepting both current and legacy names. */
        fun fromPersisted(value: String?): ChatUiMode = when {
            value.equals("Matrix", ignoreCase = true) -> Matrix
            value.equals("Paper", ignoreCase = true) -> Paper
            value.equals("Bubbles", ignoreCase = true) -> Paper
            else -> Paper
        }
    }
}

/**
 * SharedPreferences-backed manager for the visual theme style ([ChatUiMode.Paper] or
 * [ChatUiMode.Matrix]) with a [StateFlow]. Keeps the legacy `"chat_ui_mode"` key so existing
 * installs migrate cleanly.
 */
object ChatUiModeManager {
    internal const val PREFS_NAME = "bitchat_settings"
    internal const val KEY_CHAT_UI_MODE = "chat_ui_mode"

    private val _modeFlow = MutableStateFlow(ChatUiMode.Paper)
    val modeFlow: StateFlow<ChatUiMode> = _modeFlow

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_CHAT_UI_MODE, null)
        _modeFlow.value = ChatUiMode.fromPersisted(saved)
    }

    fun set(context: Context, mode: ChatUiMode) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CHAT_UI_MODE, mode.persistedName).apply()
        _modeFlow.value = mode
    }
}
