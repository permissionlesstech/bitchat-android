package com.bitchat.android.onboarding

/**
 * System radio state changes observed while the onboarding or chat UI is active.
 */
sealed interface SystemEvent {
    data class BluetoothChanged(val status: BluetoothStatus) : SystemEvent
    data class LocationChanged(val status: LocationStatus) : SystemEvent
}
