package com.bitchat.android.groups.crew

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether crew radars show our own position, read on this device only and never sent. Off until
 * the user turns it on, for every group at once. A panic wipe deletes it with the other
 * preferences.
 */
internal class CrewPositionSetting(context: Context) {
    private val prefs = context.getSharedPreferences("bitchat_crew", Context.MODE_PRIVATE)
    private val _isOn = MutableStateFlow(prefs.getBoolean(KEY_SHOW_POSITION, false))
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    fun set(on: Boolean) {
        _isOn.value = on
        prefs.edit { putBoolean(KEY_SHOW_POSITION, on) }
    }

    private companion object {
        const val KEY_SHOW_POSITION = "show_own_position"
    }
}
