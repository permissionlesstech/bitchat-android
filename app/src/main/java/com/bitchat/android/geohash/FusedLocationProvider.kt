package com.bitchat.android.geohash

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.util.Log
import androidx.core.app.ActivityCompat
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource

/**
 * Answers only while [isAllowed]: the app's location consent by default. Crew Mode passes its
 * own, which does not depend on location channels.
 */
internal class FusedLocationProvider(
    private val context: Context,
    private val isAllowed: () -> Boolean = { LiveLocationPrivacyGate.isEnabled }
) : LocationProvider {

    companion object {
        private const val TAG = "FusedLocationProvider"
    }

    private val fusedLocationClient: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context)
    
    // Map to keep track of callbacks to remove them later
    private val activeCallbacks = mutableMapOf<(Location) -> Unit, LocationCallback>()
    private val activeCurrentLocationRequests = mutableSetOf<CancellationTokenSource>()

    private fun hasLocationPermission(): Boolean {
        return isAllowed() &&
            (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            )
    }

    @SuppressLint("MissingPermission")
    override fun getLastKnownLocation(callback: (Location?) -> Unit) {
        if (!hasLocationPermission()) {
            callback(null)
            return
        }

        try {
            fusedLocationClient.lastLocation
                .addOnSuccessListener { location ->
                    callback(location.takeIf { isAllowed() })
                }
                .addOnFailureListener { e ->
                    Log.e(TAG, "Error getting last-known fused location")
                    callback(null)
                }
        } catch (e: Exception) {
            Log.e(TAG, "Exception getting last-known fused location")
            callback(null)
        }
    }

    @SuppressLint("MissingPermission")
    override fun requestFreshLocation(callback: (Location?) -> Unit) {
        if (!hasLocationPermission()) {
            callback(null)
            return
        }

        try {
            val request = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setDurationMillis(30000)
                .build()
            val cancellation = CancellationTokenSource()

            synchronized(activeCurrentLocationRequests) {
                activeCurrentLocationRequests.add(cancellation)
            }

            fusedLocationClient.getCurrentLocation(request, cancellation.token)
                .addOnSuccessListener { location ->
                    callback(location.takeIf { isAllowed() })
                }
                .addOnFailureListener { e ->
                    Log.e(TAG, "Error getting fresh fused location")
                    callback(null)
                }
                .addOnCompleteListener {
                    synchronized(activeCurrentLocationRequests) {
                        activeCurrentLocationRequests.remove(cancellation)
                    }
                }
        } catch (e: Exception) {
            Log.e(TAG, "Exception getting fresh fused location")
            callback(null)
        }
    }

    @SuppressLint("MissingPermission")
    override fun requestLocationUpdates(
        intervalMs: Long,
        minDistanceMeters: Float,
        savePower: Boolean,
        callback: (Location) -> Unit
    ) {
        if (!hasLocationPermission()) return

        try {
            val request = LocationRequest.Builder(intervalMs)
                .setMinUpdateDistanceMeters(minDistanceMeters)
                .setPriority(
                    if (savePower) Priority.PRIORITY_BALANCED_POWER_ACCURACY else Priority.PRIORITY_HIGH_ACCURACY
                )
                .build()

            val locationCallback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    if (isAllowed()) {
                        result.lastLocation?.let { callback(it) }
                    }
                }
            }

            synchronized(activeCallbacks) {
                activeCallbacks[callback] = locationCallback
            }

            fusedLocationClient.requestLocationUpdates(
                request,
                locationCallback,
                Looper.getMainLooper()
            )
            Log.d(TAG, "Registered fused updates")

        } catch (e: Exception) {
            Log.e(TAG, "Error requesting fused updates")
        }
    }

    override fun removeLocationUpdates(callback: (Location) -> Unit) {
        try {
            val locationCallback = synchronized(activeCallbacks) {
                activeCallbacks.remove(callback)
            }

            if (locationCallback != null) {
                fusedLocationClient.removeLocationUpdates(locationCallback)
                Log.d(TAG, "Removed fused updates")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing fused updates")
        }
    }

    override fun cancel() {
        try {
            synchronized(activeCallbacks) {
                for ((_, locationCallback) in activeCallbacks) {
                    fusedLocationClient.removeLocationUpdates(locationCallback)
                }
                activeCallbacks.clear()
            }
            synchronized(activeCurrentLocationRequests) {
                activeCurrentLocationRequests.forEach { it.cancel() }
                activeCurrentLocationRequests.clear()
            }
            Log.d(TAG, "Cancelled all fused updates")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling fused provider")
        }
    }
}
