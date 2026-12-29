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
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Answers only while [isAllowed]: the app's location consent by default. Crew Mode passes its
 * own, which does not depend on location channels.
 */
class SystemLocationProvider(
    private val context: Context,
    /** Raced against each other for one fix, and all heard for updates. */
    private val providers: List<String> =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
    private val isAllowed: () -> Boolean = { LiveLocationPrivacyGate.isEnabled }
) : LocationProvider {

    companion object {
        private const val TAG = "SystemLocationProvider"
    }

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = android.os.Handler(Looper.getMainLooper())
    
    private class OneShotRequest {
        var closed: Boolean = false
        val listeners = mutableListOf<LocationListener>()
        val signals = mutableListOf<CancellationSignal>()
        var timeoutRunnable: Runnable? = null
    }

    private class ContinuousRequest {
        var closed: Boolean = false
        val listeners = mutableListOf<LocationListener>()
    }

    // Map to keep track of listeners to unregister them later (one listener per provider
    // because Android's LocationManager keys listener registrations by listener identity).
    private val activeListeners = mutableMapOf<(Location) -> Unit, ContinuousRequest>()
    private val oneShotRequests = mutableSetOf<OneShotRequest>()

    private fun closeContinuousRequest(request: ContinuousRequest): Boolean {
        val listenersToRemove: List<LocationListener>
        synchronized(activeListeners) {
            if (request.closed) return false
            request.closed = true
            listenersToRemove = request.listeners.toList()
            request.listeners.clear()
        }
        listenersToRemove.forEach { listener ->
            try {
                locationManager.removeUpdates(listener)
            } catch (_: Exception) {
            }
        }
        return true
    }

    /**
     * Atomically transitions [request] to closed, detaching and cleaning up all registered
     * listeners, cancellation signals, and timeout callbacks. Returns `true` only for the
     * single caller that won the transition.
     */
    private fun closeOneShotRequest(request: OneShotRequest): Boolean {
        val listenersToRemove: List<LocationListener>
        val signalsToCancel: List<CancellationSignal>
        val runnableToRemove: Runnable?
        synchronized(oneShotRequests) {
            if (request.closed) return false
            request.closed = true
            oneShotRequests.remove(request)
            listenersToRemove = request.listeners.toList()
            request.listeners.clear()
            signalsToCancel = request.signals.toList()
            request.signals.clear()
            runnableToRemove = request.timeoutRunnable
            request.timeoutRunnable = null
        }
        runnableToRemove?.let { handler.removeCallbacks(it) }
        signalsToCancel.forEach { runCatching { it.cancel() } }
        listenersToRemove.forEach { listener ->
            try {
                locationManager.removeUpdates(listener)
            } catch (e: Exception) {
                Log.e(TAG, "Error removing one-shot listener")
            }
        }
        return true
    }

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
            // Race the providers together so indoor fixes return promptly from
            // network instead of waiting 30s on an unreachable GPS lock. Fall back to passive
            // only if neither active provider is enabled.
            val activeProviders = providers.filter { runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false) }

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

            val request = OneShotRequest()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val remaining = AtomicInteger(selectedProviders.size)
                synchronized(oneShotRequests) {
                    oneShotRequests.add(request)
                }
                fun finish(location: Location?) {
                    if (!closeOneShotRequest(request)) return
                    callback(location.takeIf { isAllowed() })
                }

                for (provider in selectedProviders) {
                    val signal = CancellationSignal()
                    val registered = synchronized(oneShotRequests) {
                        if (request.closed) {
                            false
                        } else {
                            request.signals.add(signal)
                            true
                        }
                    }
                    if (!registered) break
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
                        if (synchronized(oneShotRequests) { request.closed }) {
                            runCatching { signal.cancel() }
                            break
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to query $provider for fresh location")
                        synchronized(oneShotRequests) {
                            request.signals.remove(signal)
                        }
                        runCatching { signal.cancel() }
                        if (remaining.decrementAndGet() <= 0) {
                            finish(null)
                        }
                    }
                }
            } else {
                val timeoutRunnable = Runnable {
                    if (closeOneShotRequest(request)) {
                        Log.w(TAG, "Location request timed out")
                        callback(null)
                    }
                }

                synchronized(oneShotRequests) {
                    request.timeoutRunnable = timeoutRunnable
                    oneShotRequests.add(request)
                }

                var started = 0
                for (provider in selectedProviders) {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (closeOneShotRequest(request)) {
                                callback(location.takeIf { isAllowed() })
                            }
                        }
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    val registered = synchronized(oneShotRequests) {
                        if (request.closed) {
                            false
                        } else {
                            request.listeners.add(listener)
                            true
                        }
                    }
                    if (!registered) break
                    try {
                        Log.d(TAG, "Requesting fresh location from $provider")
                        locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                        started++
                        // If another provider or cancel() closed the request while registration
                        // was in flight, remove this listener immediately so it cannot leak.
                        if (synchronized(oneShotRequests) { request.closed }) {
                            runCatching { locationManager.removeUpdates(listener) }
                            break
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to request single update from $provider")
                        synchronized(oneShotRequests) {
                            request.listeners.remove(listener)
                        }
                    }
                }
                val scheduleTimeout = synchronized(oneShotRequests) {
                    started > 0 && !request.closed
                }
                if (scheduleTimeout) {
                    handler.postDelayed(timeoutRunnable, 30000L) // 30s timeout
                    if (synchronized(oneShotRequests) { request.closed }) {
                        handler.removeCallbacks(timeoutRunnable)
                    }
                } else if (started == 0 && closeOneShotRequest(request)) {
                    callback(null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting fresh location")
            callback(null)
        }
    }

    /** Those that work without GPS and are on, or all of them if there are none. */
    private fun powerSavingProviders(): List<String> = providers
        .filter { it != LocationManager.GPS_PROVIDER }
        .filter { runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false) }
        .ifEmpty { providers }

    @SuppressLint("MissingPermission")
    override fun requestLocationUpdates(
        intervalMs: Long,
        minDistanceMeters: Float,
        savePower: Boolean,
        callback: (Location) -> Unit
    ) {
        if (!hasLocationPermission()) return

        try {
            // Register on every provider that exists (even if one is currently disabled)
            // so enabling GPS later begins delivering fixes automatically without re-subscribing.
            // Use a distinct LocationListener per provider because Android's LocationManager
            // replaces an existing registration when the same listener instance is reused.
            val allProviders = runCatching { locationManager.allProviders }.getOrDefault(emptyList())
            val request = ContinuousRequest()
            val previousRequest = synchronized(activeListeners) {
                activeListeners.put(callback, request)
            }
            if (previousRequest != null) {
                closeContinuousRequest(previousRequest)
            }

            var registeredCount = 0
            for (provider in if (savePower) powerSavingProviders() else providers) {
                val present = provider in allProviders ||
                    runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
                if (present) {
                    val listener = LocationListenerCompat { location ->
                        if (isAllowed()) callback(location)
                    }
                    val attached = synchronized(activeListeners) {
                        if (request.closed || activeListeners[callback] !== request) {
                            false
                        } else {
                            request.listeners.add(listener)
                            true
                        }
                    }
                    if (!attached) break
                    try {
                        if (savePower) {
                            LocationManagerCompat.requestLocationUpdates(
                                locationManager,
                                provider,
                                LocationRequestCompat.Builder(intervalMs)
                                    .setMinUpdateDistanceMeters(minDistanceMeters)
                                    .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
                                    .build(),
                                listener,
                                Looper.getMainLooper()
                            )
                        } else {
                            locationManager.requestLocationUpdates(
                                provider,
                                intervalMs,
                                minDistanceMeters,
                                listener,
                                Looper.getMainLooper()
                            )
                        }
                        registeredCount++
                        if (synchronized(activeListeners) { request.closed }) {
                            runCatching { locationManager.removeUpdates(listener) }
                            break
                        }
                        Log.d(TAG, "Registered updates for $provider")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to register updates for $provider")
                        synchronized(activeListeners) {
                            request.listeners.remove(listener)
                        }
                    }
                }
            }

            if (registeredCount == 0) {
                synchronized(activeListeners) {
                    if (activeListeners[callback] === request) {
                        activeListeners.remove(callback)
                    }
                }
                closeContinuousRequest(request)
                Log.w(TAG, "No providers available for continuous updates")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error requesting location updates")
        }
    }

    override fun removeLocationUpdates(callback: (Location) -> Unit) {
        try {
            val request = synchronized(activeListeners) {
                activeListeners.remove(callback)
            }
            if (request != null && closeContinuousRequest(request)) {
                Log.d(TAG, "Removed location updates")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing updates")
        }
    }

    override fun cancel() {
        try {
            // Cancel continuous updates
            val pendingContinuous = synchronized(activeListeners) {
                val all = activeListeners.values.toList()
                activeListeners.clear()
                all
            }
            pendingContinuous.forEach { closeContinuousRequest(it) }

            // Cancel one-shot requests
            val pendingOneShot = synchronized(oneShotRequests) {
                oneShotRequests.toList()
            }
            pendingOneShot.forEach { closeOneShotRequest(it) }
            Log.d(TAG, "Cancelled all system location requests")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling system provider")
        }
    }
}
