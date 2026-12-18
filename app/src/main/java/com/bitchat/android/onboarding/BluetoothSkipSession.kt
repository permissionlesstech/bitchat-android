package com.bitchat.android.onboarding

import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * Tracks whether the user explicitly skipped the Bluetooth check during the current Activity
 * session (survives configuration changes, resets on full process/Activity exit).
 */
@ActivityRetainedScoped
class BluetoothSkipSession @Inject constructor() {
    private val _isSkipped = MutableStateFlow(false)
    val isSkipped: StateFlow<Boolean> = _isSkipped.asStateFlow()

    fun skip() {
        _isSkipped.value = true
    }

    fun reset() {
        _isSkipped.value = false
    }
}
