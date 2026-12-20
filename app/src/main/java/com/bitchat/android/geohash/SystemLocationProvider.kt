package com.bitchat.android.geohash

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.util.Log
import androidx.core.app.ActivityCompat

/**
 * Answers only while [isAllowed]: the app's location consent by default. Crew Mode passes its
 * own, which does not depend on location channels.
 */
internal class SystemLocationProvider(
    private val context: Context,
    private val isAllowed: () -> Boolean = { LiveLocationPrivacyGate.isEnabled }
) : LocationProvider {

    companion object {
        private const val TAG = "SystemLocationProvider"
    }

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = android.os.Handler(Looper.getMainLooper())
    
    // Map to keep track of listeners to unregister them later
    private val activeListeners = mutableMapOf<(Location) -> Unit, LocationListener>()
    private val activeOneShotListeners = mutableMapOf<(Location?) -> Unit, LocationListener>()
    private val activeOneShotRunnables = mutableMapOf<(Location?) -> Unit, Runnable>()
    private val activeOneShotCancellationSignals = mutableMapOf<(Location?) -> Unit, CancellationSignal>()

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
            var bestLocation: Location? = null
            val providers = locationManager.getProviders(true)
            for (provider in providers) {
                val location = locationManager.getLastKnownLocation(provider)
                if (location != null) {
                    if (bestLocation == null || location.time > bestLocation.time) {
                        bestLocation = location
                    }
                }
            }
            callback(bestLocation.takeIf { isAllowed() })
        } catch (e: Exception) {
            Log.e(TAG, "Error getting last-known location")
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
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )

            var providerFound = false
            for (provider in providers) {
                if (locationManager.isProviderEnabled(provider)) {
                    Log.d(TAG, "Requesting fresh location from $provider")
                    
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val cancellationSignal = CancellationSignal()
                        synchronized(activeOneShotCancellationSignals) {
                            activeOneShotCancellationSignals[callback] = cancellationSignal
                        }
                        try {
                            locationManager.getCurrentLocation(
                                provider,
                                cancellationSignal,
                                context.mainExecutor
                            ) { location ->
                                synchronized(activeOneShotCancellationSignals) {
                                    activeOneShotCancellationSignals.remove(callback)
                                }
                                callback(location.takeIf { isAllowed() })
                            }
                        } catch (e: Exception) {
                            synchronized(activeOneShotCancellationSignals) {
                                activeOneShotCancellationSignals.remove(callback)
                            }
                            cancellationSignal.cancel()
                            throw e
                        }
                    } else {
                        // For older versions, use requestSingleUpdate with timeout mechanism
                        val timeoutRunnable = Runnable {
                            Log.w(TAG, "Location request timed out")
                            synchronized(activeOneShotListeners) {
                                val listener = activeOneShotListeners.remove(callback)
                                activeOneShotRunnables.remove(callback)
                                if (listener != null) {
                                    try {
                                        locationManager.removeUpdates(listener)
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Error removing timed-out listener")
                                    }
                                }
                            }
                            callback(null)
                        }

                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                synchronized(activeOneShotListeners) {
                                    activeOneShotListeners.remove(callback)
                                    val runnable = activeOneShotRunnables.remove(callback)
                                    if (runnable != null) {
                                        handler.removeCallbacks(runnable)
                                    }
                                }
                                try {
                                    locationManager.removeUpdates(this)
                                } catch (e: Exception) {
                                    Log.e(TAG, "Error removing updates in callback")
                                }
                                callback(location.takeIf { isAllowed() })
                            }
                            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                            override fun onProviderEnabled(provider: String) {}
                            override fun onProviderDisabled(provider: String) {}
                        }

                        synchronized(activeOneShotListeners) {
                            activeOneShotListeners[callback] = listener
                            activeOneShotRunnables[callback] = timeoutRunnable
                        }
                        
                        locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                        handler.postDelayed(timeoutRunnable, 30000L) // 30s timeout
                    }
                    providerFound = true
                    break
                }
            }

            if (!providerFound) {
                Log.w(TAG, "No location providers available for fresh location")
                callback(null)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting fresh location")
            callback(null)
        }
    }

    @SuppressLint("MissingPermission")
    override fun requestLocationUpdates(
        intervalMs: Long,
        minDistanceMeters: Float,
        callback: (Location) -> Unit
    ) {
        if (!hasLocationPermission()) return

        try {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (isAllowed()) callback(location)
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }

            // Store the listener so we can remove it later
            synchronized(activeListeners) {
                activeListeners[callback] = listener
            }

            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            var registered = false
            
            for (provider in providers) {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(
                        provider,
                        intervalMs,
                        minDistanceMeters,
                        listener,
                        Looper.getMainLooper()
                    )
                    registered = true
                    Log.d(TAG, "Registered updates for $provider")
                }
            }
            
            if (!registered) {
                Log.w(TAG, "No providers enabled for continuous updates")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error requesting location updates")
        }
    }

    override fun removeLocationUpdates(callback: (Location) -> Unit) {
        try {
            val listener = synchronized(activeListeners) {
                activeListeners.remove(callback)
            }
            
            if (listener != null) {
                locationManager.removeUpdates(listener)
                Log.d(TAG, "Removed location updates")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing updates")
        }
    }

    override fun cancel() {
        try {
            // Cancel continuous updates
            synchronized(activeListeners) {
                for ((_, listener) in activeListeners) {
                    try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                }
                activeListeners.clear()
            }

            // Cancel one-shot requests
            synchronized(activeOneShotListeners) {
                for ((_, listener) in activeOneShotListeners) {
                    try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                }
                activeOneShotListeners.clear()
                
                for ((_, runnable) in activeOneShotRunnables) {
                    handler.removeCallbacks(runnable)
                }
                activeOneShotRunnables.clear()
            }
            synchronized(activeOneShotCancellationSignals) {
                activeOneShotCancellationSignals.values.forEach { it.cancel() }
                activeOneShotCancellationSignals.clear()
            }
            Log.d(TAG, "Cancelled all system location requests")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling system provider")
        }
    }
}
