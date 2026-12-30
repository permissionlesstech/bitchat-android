package com.bitchat.android.onboarding

/** What stands between the user and nearby chat, in the order they resolve it. */
enum class NearbyStatus {
    NEEDS_PERMISSION,
    BLUETOOTH_OFF,

    /** Android 11 and older only: a Bluetooth scan finds nothing while device location is off. */
    LOCATION_OFF,

    /** Nothing to ask for: nearby chat works, or this device or its settings rule Bluetooth out. */
    READY
}

fun nearbyStatus(
    bleEnabled: Boolean,
    permissionsGranted: Boolean,
    bluetoothOn: Boolean,
    scanNeedsLocation: Boolean,
    locationOn: Boolean
): NearbyStatus = when {
    !bleEnabled -> NearbyStatus.READY
    !permissionsGranted -> NearbyStatus.NEEDS_PERMISSION
    !bluetoothOn -> NearbyStatus.BLUETOOTH_OFF
    scanNeedsLocation && !locationOn -> NearbyStatus.LOCATION_OFF
    else -> NearbyStatus.READY
}
