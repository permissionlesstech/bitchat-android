package com.bitchat.android.miniapps

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whether mini apps may be heard: one switch for all of them. A panic wipe deletes it with the other preferences. */
class MiniAppSound(context: Context) {
    private val prefs = context.getSharedPreferences("bitchat_mini_apps", Context.MODE_PRIVATE)
    private val _isOn = MutableStateFlow(prefs.getBoolean(KEY_SOUND, true))
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    fun set(on: Boolean) {
        _isOn.value = on
        prefs.edit { putBoolean(KEY_SOUND, on) }
    }

    private companion object {
        const val KEY_SOUND = "sound"
    }
}
