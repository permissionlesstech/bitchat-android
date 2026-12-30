package com.bitchat.android.groups.crew

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether this phone tells other crews where it heard their members. It uploads its own location for
 * that, readable by that crew alone, so it is off until the user turns it on. A panic wipe deletes it
 * with the other preferences.
 */
class CrewHelpSetting(context: Context) {
    private val prefs = context.getSharedPreferences("bitchat_crew", Context.MODE_PRIVATE)
    private val _isOn = MutableStateFlow(prefs.getBoolean(KEY_HELPS_FIND, false))
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    fun set(on: Boolean) {
        _isOn.value = on
        prefs.edit { putBoolean(KEY_HELPS_FIND, on) }
    }

    private companion object {
        const val KEY_HELPS_FIND = "helps_find"
    }
}
