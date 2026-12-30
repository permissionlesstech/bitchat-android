package com.bitchat.android.service

import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.bitchat.android.onboarding.NearbyPermissions

/**
 * What the service tells Android it is doing. Location is part of it only while a crew share runs,
 * or the user lets a crew find them or helps others be found, so that nothing else can read it in
 * the background; Android 11 and older also need it to find peers there.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun foregroundServiceTypes(
    meshActive: Boolean,
    locationGranted: Boolean,
    isSharingLocation: Boolean,
    scanNeedsLocation: Boolean = NearbyPermissions.scanNeedsLocation
): Int {
    val location = if (locationGranted && (isSharingLocation || scanNeedsLocation)) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
    } else {
        0
    }
    // With neither, the service was started for something that has just ended; it still has to
    // promote itself once before it stops.
    val connectedDevice = if (meshActive || location == 0) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    } else {
        0
    }
    return connectedDevice or location
}
