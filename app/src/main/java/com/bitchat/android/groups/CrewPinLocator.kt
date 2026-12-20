package com.bitchat.android.groups

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationProvider
import com.bitchat.android.geohash.createLocationProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A location fix for a Crew Mode pin. Kept in memory only and never logged. */
internal class CrewFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    /** [SystemClock.elapsedRealtime] when the fix was taken. */
    val elapsedRealtimeMs: Long
)

internal sealed interface CrewFixResult {
    class Found(val fix: CrewFix) : CrewFixResult
    /** No fresh fix arrived in time, for example indoors. */
    data object TimedOut : CrewFixResult
    /** Location is not allowed or is switched off, in the app or on the device. */
    data object Unavailable : CrewFixResult
}

/**
 * Reads the device location for a Crew Mode pin, once, when the user asks for it. Nothing here
 * tracks location in the background or keeps asking for updates.
 *
 * Goes through the app's location consent gate like every other location reader, so turning
 * location off in the app, or a panic wipe, cancels a pending request and forgets the last fix.
 */
internal class CrewPinLocator(
    private val context: Context,
    private val provider: LocationProvider = createLocationProvider(context),
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime
) {
    @Volatile
    private var lastFix: CrewFix? = null

    private val onRevoked: () -> Unit = { forget() }

    init {
        LiveLocationPrivacyGate.addRevocationListener(onRevoked)
    }

    /** The last fix, if it is at most [maxAgeMs] old and location is still allowed. */
    fun recentFix(maxAgeMs: Long = MAX_FIX_AGE_MS): CrewFix? =
        lastFix?.takeIf { LiveLocationPrivacyGate.isEnabled && isFresh(it, maxAgeMs) }

    /** Asks for a fix at most [MAX_FIX_AGE_MS] old and waits up to [FIX_TIMEOUT_MS] for it. */
    suspend fun freshFix(): CrewFixResult {
        val token = LiveLocationPrivacyGate.captureToken() ?: return CrewFixResult.Unavailable
        if (!hasPermission()) return CrewFixResult.Unavailable
        val location = withTimeoutOrNull(FIX_TIMEOUT_MS) { requestLocation() }
        if (!LiveLocationPrivacyGate.accepts(token) || !hasPermission()) {
            return CrewFixResult.Unavailable
        }
        val fix = location?.toFix()?.takeIf { isFresh(it, MAX_FIX_AGE_MS) }
            ?: return CrewFixResult.TimedOut
        lastFix = fix
        return CrewFixResult.Found(fix)
    }

    fun forget() {
        lastFix = null
        provider.cancel()
    }

    private suspend fun requestLocation(): Location? = suspendCancellableCoroutine { continuation ->
        val answered = AtomicBoolean(false)
        continuation.invokeOnCancellation { provider.cancel() }
        provider.requestFreshLocation { location ->
            if (answered.compareAndSet(false, true) && continuation.isActive) {
                continuation.resume(location)
            }
        }
    }

    private fun Location.toFix(): CrewFix? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        val nowMs = elapsedRealtimeMs()
        val ageMs = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000
        return CrewFix(
            latitude,
            longitude,
            if (hasAccuracy()) accuracy else Float.NaN,
            nowMs - ageMs.coerceAtLeast(0)
        )
    }

    private fun isFresh(fix: CrewFix, maxAgeMs: Long) =
        elapsedRealtimeMs() - fix.elapsedRealtimeMs in 0..maxAgeMs

    private fun hasPermission(): Boolean = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    ).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    companion object {
        /** A pin or a check-in carries a fix at most this old. */
        const val MAX_FIX_AGE_MS = 120_000L
        /** How long Update pin waits for the device to find a fix. */
        const val FIX_TIMEOUT_MS = 30_000L

        // Holds the application context only.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: CrewPinLocator? = null

        fun getInstance(context: Context): CrewPinLocator = instance ?: synchronized(this) {
            instance ?: CrewPinLocator(context.applicationContext).also { instance = it }
        }

        /** The battery level for a pin, or null when the device does not report one. */
        fun batteryPercent(context: Context): Int? =
            context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 }
    }
}

/** The pin we send for [fix]. Accuracy is rounded up to whole meters, at least 1. */
internal fun CrewFix.toBeacon(batteryPercent: Int?): CrewLocationBeacon? =
    CrewLocationBeacon.of(
        latitude,
        longitude,
        accuracyMeters = if (accuracyMeters.isFinite()) {
            kotlin.math.ceil(accuracyMeters.toDouble()).toInt().coerceAtLeast(1)
        } else {
            0xFFFF
        },
        headingDegrees = null,
        batteryPercent = batteryPercent
    )
