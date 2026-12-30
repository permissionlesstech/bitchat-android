package com.bitchat.android.groups.crew

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.bitchat.android.geohash.LiveLocationAccessPolicy
import com.bitchat.android.geohash.LocationProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A location fix for a Crew Mode pin. Kept in memory only and never logged. */
class CrewFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    /** [SystemClock.elapsedRealtime] when the fix was taken. */
    val elapsedRealtimeMs: Long
)

sealed interface CrewFixResult {
    class Found(val fix: CrewFix) : CrewFixResult
    /** No fresh fix arrived in time, for example indoors. */
    data object TimedOut : CrewFixResult
    /** Location is not allowed or is switched off, in the app or on the device. */
    data object Unavailable : CrewFixResult
}

/**
 * Reads the device location for Crew Mode: one fresh fix when sharing starts, then regular
 * updates while some group shares or a radar centred on us is shown. The last fix is kept in
 * memory only.
 *
 * [CrewLocationConsent] decides when reading is allowed: while some group shares, or while a
 * radar is shown that shows our own position. It revokes reading as soon as neither holds, and
 * on a panic wipe. Revoking cancels a pending request and the updates, refuses a fix
 * that arrives afterwards and forgets the last one.
 */
class CrewPinLocator(
    context: Context,
    /** Makes the provider, which must answer only while the given consent holds. */
    providerFactory: (isAllowed: () -> Boolean) -> LocationProvider,
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
    private val hasPermission: () -> Boolean = { hasPreciseLocationPermission(context) },
    private val isSystemLocationOn: () -> Boolean = { isSystemLocationEnabled(context) }
) {
    // Crew Mode's own gate, which [CrewLocationConsent] opens and closes.
    private val access = LiveLocationAccessPolicy(initialEnabled = false)
    private val provider = providerFactory { access.isEnabled }

    @Volatile
    private var lastFix: CrewFix? = null

    private val _fixUpdates = MutableSharedFlow<CrewFix>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** Emits whenever a fresh location update arrives while consent holds. */
    val fixUpdates: SharedFlow<CrewFix> = _fixUpdates.asSharedFlow()

    /** The consent the running updates were started under, or null when they are not running. */
    @Volatile
    private var updatesToken: Long? = null

    private var updatesIntervalMs = 0L

    @Volatile
    private var updatesSavePower = false

    /**
     * The latest update while [isSavingPower]. It is only good enough to tell whether we are still
     * where the last fix says; see [confirmPlace].
     */
    @Volatile
    var roughFix: CrewFix? = null
        private set

    /** Keeps each update as the last fix, unless consent or hardware access was revoked. */
    private val onUpdate: (Location) -> Unit = { location ->
        val token = updatesToken
        val fix = location.toFix()
        if (token != null && fix != null && hasHardwareAccess()) {
            access.runIfAllowed(token) {
                if (updatesSavePower) {
                    if (fix.accuracyMeters <= MAX_ROUGH_ACCURACY_METERS) {
                        roughFix = fix
                        _fixUpdates.tryEmit(fix)
                    }
                } else if (shouldAcceptFix(lastFix, fix)) {
                    lastFix = fix
                    _fixUpdates.tryEmit(fix)
                }
            }
        }
    }

    val isUpdating: Boolean get() = updatesToken != null

    /** Whether the running updates are rough ones that spare the GPS. */
    val isSavingPower: Boolean get() = isUpdating && updatesSavePower

    val isAllowed: Boolean get() = access.isEnabled

    /** Whether the app may read the location at all. */
    val canRead: Boolean get() = access.isEnabled && hasHardwareAccess()

    private fun hasHardwareAccess(): Boolean = hasPermission() && isSystemLocationOn()

    /** Allows or revokes reading the location. Revoking forgets the last fix. */
    @Synchronized
    fun setAllowed(allowed: Boolean) {
        if (allowed == access.isEnabled) return
        access.update(allowed)
        if (!allowed) {
            lastFix = null
            roughFix = null
            stopUpdates()
            // Also cancels pending one-shot requests.
            provider.cancel()
        }
    }

    /**
     * Asks for a fix every [intervalMs] and keeps the latest, or with [savePower] for a [roughFix],
     * which leaves the last fix as it is. Does nothing while they run like that, or while reading
     * is not allowed; call again once it is.
     */
    @Synchronized
    fun startUpdates(intervalMs: Long, savePower: Boolean = false) {
        if (updatesToken != null && updatesIntervalMs == intervalMs && updatesSavePower == savePower) return
        val token = access.captureToken() ?: return
        if (!hasHardwareAccess()) return
        stopUpdates()
        updatesToken = token
        updatesIntervalMs = intervalMs
        updatesSavePower = savePower
        roughFix = null
        provider.requestLocationUpdates(intervalMs, 0f, savePower, onUpdate)
    }

    @Synchronized
    fun stopUpdates() {
        if (updatesToken == null) return
        updatesToken = null
        provider.removeLocationUpdates(onUpdate)
    }

    /** Takes [rough] as proof that we are still where the last fix says, which counts as new again. */
    fun confirmPlace(rough: CrewFix) {
        val token = updatesToken ?: return
        access.runIfAllowed(token) {
            lastFix = lastFix?.let {
                if (rough.elapsedRealtimeMs <= it.elapsedRealtimeMs) it
                else CrewFix(it.latitude, it.longitude, it.accuracyMeters, rough.elapsedRealtimeMs)
            }
        }
    }

    /** The last fix, if it is at most [maxAgeMs] old and reading is still allowed. */
    fun recentFix(maxAgeMs: Long = MAX_FIX_AGE_MS): CrewFix? {
        if (!canRead) {
            lastFix = null
            return null
        }
        return lastFix?.takeIf { isFresh(it, maxAgeMs) }
    }

    /** Asks for a fix at most [MAX_FIX_AGE_MS] old and waits up to [FIX_TIMEOUT_MS] for it. */
    suspend fun freshFix(): CrewFixResult {
        val token = access.captureToken() ?: return CrewFixResult.Unavailable
        if (!hasHardwareAccess()) return CrewFixResult.Unavailable
        val location = withTimeoutOrNull(FIX_TIMEOUT_MS) { requestLocation() }
        if (!access.accepts(token) || !hasHardwareAccess()) return CrewFixResult.Unavailable
        val fix = location?.toFix()?.takeIf { isFresh(it, MAX_FIX_AGE_MS) }
            ?: return CrewFixResult.TimedOut
        // Stored only if reading was not revoked in the meantime and it does not downgrade a fresher fix.
        access.runIfAllowed(token) {
            if (shouldAcceptFix(lastFix, fix)) {
                lastFix = fix
            }
        }
        return CrewFixResult.Found(fix)
    }

    private suspend fun requestLocation(): Location? = suspendCancellableCoroutine { continuation ->
        val answered = AtomicBoolean(false)
        continuation.invokeOnCancellation { cancelRequests() }
        provider.requestFreshLocation { location ->
            if (answered.compareAndSet(false, true) && continuation.isActive) {
                continuation.resume(location)
            }
        }
    }

    /** Cancelling the provider ends the updates too: let the next [startUpdates] ask again. */
    @Synchronized
    private fun cancelRequests() {
        updatesToken = null
        provider.cancel()
    }

    /** [Location.getElapsedRealtimeNanos] is on the same clock as [elapsedRealtimeMs]. */
    private fun Location.toFix(): CrewFix? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return CrewFix(
            latitude,
            longitude,
            if (hasAccuracy()) accuracy else Float.NaN,
            elapsedRealtimeNanos / 1_000_000
        )
    }

    private fun isFresh(fix: CrewFix, maxAgeMs: Long) =
        elapsedRealtimeMs() - fix.elapsedRealtimeMs in 0..maxAgeMs

    companion object {
        /** A check-in carries a fix at most this old. */
        const val MAX_FIX_AGE_MS = 120_000L
        /** How long the first fix of a share may take. */
        const val FIX_TIMEOUT_MS = 30_000L
        /** A rough fix vaguer than this cannot tell whether we are still in the same place. */
        const val MAX_ROUGH_ACCURACY_METERS = 100f
        /** Age after which a coarser provider (e.g. indoor network) may replace a finer GPS fix. */
        internal const val COARSE_SUPERSEDE_AGE_MS = 15_000L
        /** Minimum elapsed time before a modestly noisier fix replaces the current one. */
        internal const val MINOR_ACCURACY_DRIFT_AGE_MS = 5_000L
        /** Accuracy ceiling (meters) treated as usable outdoor/GPS precision after moving. */
        internal const val GOOD_GPS_ACCURACY_METERS = 25f

        /**
         * Prevents coarse network fixes from clobbering a recent accurate GPS fix when both
         * providers deliver updates concurrently, while allowing indoor fallback once the finer
         * fix ages past [COARSE_SUPERSEDE_AGE_MS].
         */
        internal fun shouldAcceptFix(previous: CrewFix?, candidate: CrewFix): Boolean {
            if (previous == null) return true
            val deltaMs = candidate.elapsedRealtimeMs - previous.elapsedRealtimeMs
            if (deltaMs < 0L) return false
            if (deltaMs >= COARSE_SUPERSEDE_AGE_MS) return true
            val prevAcc = previous.accuracyMeters
            val candAcc = candidate.accuracyMeters
            if (!prevAcc.isFinite()) return true
            if (!candAcc.isFinite()) return false
            if (candAcc <= prevAcc) return true
            return deltaMs >= MINOR_ACCURACY_DRIFT_AGE_MS &&
                candAcc <= maxOf(prevAcc * 2f, GOOD_GPS_ACCURACY_METERS)
        }

        /** The battery level for a pin, or null when the device does not report one. */
        fun batteryPercent(context: Context): Int? =
            context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 }
    }
}

/**
 * Crew Mode reads the location only with precise access. Android refreshes an approximate one every
 * few minutes at best, and keeps doing so for a request that was made before the user upgraded it.
 */
fun hasPreciseLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

fun isSystemLocationEnabled(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return false
    // Not by provider: a watch may have only the fused one.
    LocationManagerCompat.isLocationEnabled(manager)
}.getOrDefault(false)

/**
 * The pin we send for [fix], shown for [ttlSeconds]. Accuracy is rounded up to whole meters, at
 * least 1.
 */
fun CrewFix.toBeacon(
    batteryPercent: Int?,
    ttlSeconds: Int = CrewLocationBeacon.DEFAULT_TTL_SECONDS
): CrewLocationBeacon? =
    CrewLocationBeacon.of(
        latitude,
        longitude,
        accuracyMeters = if (accuracyMeters.isFinite()) {
            kotlin.math.ceil(accuracyMeters.toDouble()).toInt().coerceAtLeast(1)
        } else {
            0xFFFF
        },
        headingDegrees = null,
        batteryPercent = batteryPercent,
        ttlSeconds = ttlSeconds
    )
