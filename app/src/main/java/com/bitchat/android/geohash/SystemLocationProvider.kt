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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    
    // Map to keep track of listeners to unregister them later (one listener per provider
    // because Android's LocationManager keys listener registrations by listener identity).
    private val activeListeners = mutableMapOf<(Location) -> Unit, MutableList<LocationListener>>()
    private val activeOneShotListeners = mutableMapOf<(Location?) -> Unit, MutableList<LocationListener>>()
    private val activeOneShotRunnables = mutableMapOf<(Location?) -> Unit, Runnable>()
    private val activeOneShotCancellationSignals = mutableMapOf<(Location?) -> Unit, MutableList<CancellationSignal>>()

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
            // Race GPS and network providers together so indoor fixes return promptly from
            // network instead of waiting 30s on an unreachable GPS lock. Fall back to passive
            // only if neither active provider is enabled.
            val activeProviders = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER
            ).filter { runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false) }

            val selectedProviders = activeProviders.ifEmpty {
                listOf(LocationManager.PASSIVE_PROVIDER).filter {
                    runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false)
                }
            }

            if (selectedProviders.isEmpty()) {
                Log.w(TAG, "No location providers available for fresh location")
                callback(null)
                return
            }

            val answered = AtomicBoolean(false)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val signals = mutableListOf<CancellationSignal>()
                val remaining = AtomicInteger(selectedProviders.size)
                synchronized(activeOneShotCancellationSignals) {
                    activeOneShotCancellationSignals[callback] = signals
                }
                fun finish(location: Location?) {
                    if (!answered.compareAndSet(false, true)) return
                    val toCancel = synchronized(activeOneShotCancellationSignals) {
                        activeOneShotCancellationSignals.remove(callback).orEmpty().toList()
                    }
                    toCancel.forEach { runCatching { it.cancel() } }
                    callback(location.takeIf { isAllowed() })
                }

                var started = 0
                for (provider in selectedProviders) {
                    val signal = CancellationSignal()
                    synchronized(activeOneShotCancellationSignals) {
                        signals.add(signal)
                    }
                    try {
                        Log.d(TAG, "Requesting fresh location from $provider")
                        locationManager.getCurrentLocation(
                            provider,
                            signal,
                            context.mainExecutor
                        ) { location ->
                            if (location != null) {
                                finish(location)
                            } else if (remaining.decrementAndGet() <= 0) {
                                finish(null)
                            }
                        }
                        started++
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to query $provider for fresh location")
                        runCatching { signal.cancel() }
                        if (remaining.decrementAndGet() <= 0 && started == 0) {
                            finish(null)
                        }
                    }
                }
                if (started == 0) {
                    finish(null)
                }
            } else {
                val listeners = mutableListOf<LocationListener>()
                fun cleanupListeners() {
                    val removedListeners = synchronized(activeOneShotListeners) {
                        val list = activeOneShotListeners.remove(callback).orEmpty().toList()
                        activeOneShotRunnables.remove(callback)?.let { handler.removeCallbacks(it) }
                        list
                    }
                    removedListeners.forEach { listener ->
                        try {
                            locationManager.removeUpdates(listener)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error removing one-shot listener")
                        }
                    }
                }

                val timeoutRunnable = Runnable {
                    if (answered.compareAndSet(false, true)) {
                        Log.w(TAG, "Location request timed out")
                        cleanupListeners()
                        callback(null)
                    }
                }

                synchronized(activeOneShotListeners) {
                    activeOneShotListeners[callback] = listeners
                    activeOneShotRunnables[callback] = timeoutRunnable
                }

                var started = 0
                for (provider in selectedProviders) {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (answered.compareAndSet(false, true)) {
                                cleanupListeners()
                                callback(location.takeIf { isAllowed() })
                            }
                        }
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    synchronized(activeOneShotListeners) {
                        listeners.add(listener)
                    }
                    try {
                        Log.d(TAG, "Requesting fresh location from $provider")
                        locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                        started++
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to request single update from $provider")
                    }
                }
                if (started > 0) {
                    handler.postDelayed(timeoutRunnable, 30000L) // 30s timeout
                } else {
                    if (answered.compareAndSet(false, true)) {
                        cleanupListeners()
                        callback(null)
                    }
                }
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
            // Register on all existing GPS/network providers (even if one is currently disabled)
            // so enabling GPS later begins delivering fixes automatically without re-subscribing.
            // Use a distinct LocationListener per provider because Android's LocationManager
            // replaces an existing registration when the same listener instance is reused.
            val allProviders = runCatching { locationManager.allProviders }.getOrDefault(emptyList())
            val candidateProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            val registeredListeners = mutableListOf<LocationListener>()

            for (provider in candidateProviders) {
                val present = provider in allProviders ||
                    runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
                if (present) {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (isAllowed()) callback(location)
                        }
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    try {
                        locationManager.requestLocationUpdates(
                            provider,
                            intervalMs,
                            minDistanceMeters,
                            listener,
                            Looper.getMainLooper()
                        )
                        registeredListeners.add(listener)
                        Log.d(TAG, "Registered updates for $provider")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to register updates for $provider")
                    }
                }
            }

            if (registeredListeners.isNotEmpty()) {
                synchronized(activeListeners) {
                    activeListeners.getOrPut(callback) { mutableListOf() }.addAll(registeredListeners)
                }
            } else {
                Log.w(TAG, "No providers available for continuous updates")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error requesting location updates")
        }
    }

    override fun removeLocationUpdates(callback: (Location) -> Unit) {
        try {
            val listeners = synchronized(activeListeners) {
                activeListeners.remove(callback)
            }

            listeners?.forEach { listener ->
                try {
                    locationManager.removeUpdates(listener)
                } catch (_: Exception) {
                }
            }
            if (!listeners.isNullOrEmpty()) {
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
                for ((_, listeners) in activeListeners) {
                    listeners.forEach { listener ->
                        try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                    }
                }
                activeListeners.clear()
            }

            // Cancel one-shot requests
            synchronized(activeOneShotListeners) {
                for ((_, listeners) in activeOneShotListeners) {
                    listeners.forEach { listener ->
                        try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                    }
                }
                activeOneShotListeners.clear()
                
                for ((_, runnable) in activeOneShotRunnables) {
                    handler.removeCallbacks(runnable)
                }
                activeOneShotRunnables.clear()
            }
            synchronized(activeOneShotCancellationSignals) {
                activeOneShotCancellationSignals.values.forEach { signals ->
                    signals.forEach { runCatching { it.cancel() } }
                }
                activeOneShotCancellationSignals.clear()
            }
            Log.d(TAG, "Cancelled all system location requests")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling system provider")
        }
    }
}
