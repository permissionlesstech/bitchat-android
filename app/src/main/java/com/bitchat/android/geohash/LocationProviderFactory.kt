package com.bitchat.android.geohash

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/**
 * Fused location where Google Play services are available, the platform's otherwise. It answers
 * only while [isAllowed], the app's location consent unless the caller has its own.
 */
internal fun createLocationProvider(
    context: Context,
    isAllowed: () -> Boolean = { LiveLocationPrivacyGate.isEnabled }
): LocationProvider {
    val availability = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
    }.getOrElse { ConnectionResult.SERVICE_MISSING }
    return if (availability == ConnectionResult.SUCCESS) {
        FusedLocationProvider(context, isAllowed)
    } else {
        SystemLocationProvider(context, isAllowed = isAllowed)
    }
}
