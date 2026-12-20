package com.bitchat.android.groups

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The latest Crew Mode pin and check-in of one member, each kept until it expires. */
data class CrewMemberPin(
    val fingerprint: String,
    val nickname: String,
    val location: CrewLocationBeacon?,
    /** When the author sent [location]. */
    val locationAtMs: Long?,
    val locationExpiresAtMs: Long?,
    val checkIn: CrewCheckInPayload?,
    /** When the author sent [checkIn]. */
    val checkInAtMs: Long?,
    val checkInExpiresAtMs: Long?,
    val updatedAtMs: Long
) {
    val batteryPercent: Int? get() = location?.batteryPercent ?: checkIn?.batteryPercent

    /** A copy without what expired by [nowMs], or null once nothing is left. */
    fun pruned(nowMs: Long): CrewMemberPin? {
        val keepsLocation = location != null && (locationExpiresAtMs ?: 0) > nowMs
        val keepsCheckIn = checkIn != null && (checkInExpiresAtMs ?: 0) > nowMs
        if (!keepsLocation && !keepsCheckIn) return null
        if (keepsLocation && keepsCheckIn) return this
        return copy(
            location = location.takeIf { keepsLocation },
            locationAtMs = locationAtMs.takeIf { keepsLocation },
            locationExpiresAtMs = locationExpiresAtMs.takeIf { keepsLocation },
            checkIn = checkIn.takeIf { keepsCheckIn },
            checkInAtMs = checkInAtMs.takeIf { keepsCheckIn },
            checkInExpiresAtMs = checkInExpiresAtMs.takeIf { keepsCheckIn }
        )
    }

    internal val nextExpiryMs: Long?
        get() = listOfNotNull(locationExpiresAtMs, checkInExpiresAtMs).minOrNull()
}

/**
 * Crew Mode pins and check-ins of the members of each group, by conversation ID and fingerprint.
 *
 * Lives in memory only and is never written anywhere. Everything expires on its own: a pin after
 * the lifetime its author gave it, a check-in after [CHECK_IN_TTL_MS]. A timer on [scope] drops
 * expired entries even while nothing is reading them.
 *
 * Also remembers in which groups this device shares its own pin. That choice is not persisted
 * either, so sharing is off again after a restart.
 *
 * Safe to use from any thread.
 */
class CrewRadarStore(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val _pins = MutableStateFlow<Map<String, Map<String, CrewMemberPin>>>(emptyMap())
    /** Active pins by conversation ID and member fingerprint. */
    val pins: StateFlow<Map<String, Map<String, CrewMemberPin>>> = _pins.asStateFlow()

    private val _sharing = MutableStateFlow<Set<String>>(emptySet())
    /** Conversations in which this device shares its pin when asked to. */
    val sharing: StateFlow<Set<String>> = _sharing.asStateFlow()

    private val lock = Any()
    private var expiryJob: Job? = null
    private var expiryAtMs = Long.MAX_VALUE

    /**
     * Keeps a member's pin or check-in sent at [timestampMs]. A newer one of either kind replaces
     * the older, and an older one never overwrites what is newer.
     */
    fun record(
        conversationID: String,
        fingerprint: String,
        nickname: String,
        location: CrewLocationBeacon?,
        checkIn: CrewCheckInPayload?,
        timestampMs: Long
    ) {
        val nowMs = clock()
        val locationExpiresAtMs = location?.let { timestampMs + it.ttlSeconds * 1000L }
            ?.takeIf { it > nowMs }
        val checkInExpiresAtMs = checkIn?.let { timestampMs + CHECK_IN_TTL_MS }
            ?.takeIf { it > nowMs }
        if (locationExpiresAtMs == null && checkInExpiresAtMs == null) return
        synchronized(lock) {
            _pins.update { all ->
                val group = all[conversationID].orEmpty()
                val existing = group[fingerprint]?.pruned(nowMs)
                if (existing != null && existing.updatedAtMs > timestampMs) return@update all
                val keepsLocation = locationExpiresAtMs == null
                val keepsCheckIn = checkInExpiresAtMs == null
                val pin = CrewMemberPin(
                    fingerprint = fingerprint,
                    nickname = nickname,
                    location = if (keepsLocation) existing?.location else location,
                    locationAtMs = if (keepsLocation) existing?.locationAtMs else timestampMs,
                    locationExpiresAtMs = if (keepsLocation) existing?.locationExpiresAtMs
                    else locationExpiresAtMs,
                    checkIn = if (keepsCheckIn) existing?.checkIn else checkIn,
                    checkInAtMs = if (keepsCheckIn) existing?.checkInAtMs else timestampMs,
                    checkInExpiresAtMs = if (keepsCheckIn) existing?.checkInExpiresAtMs
                    else checkInExpiresAtMs,
                    updatedAtMs = timestampMs
                )
                all + (conversationID to group + (fingerprint to pin))
            }
            scheduleExpiry()
        }
    }

    /** Pins of a group that have not expired, the most recently updated first. */
    fun activePins(conversationID: String): List<CrewMemberPin> {
        val nowMs = clock()
        return _pins.value[conversationID].orEmpty().values
            .mapNotNull { it.pruned(nowMs) }
            .sortedByDescending { it.updatedAtMs }
    }

    fun isSharing(conversationID: String): Boolean = conversationID in _sharing.value

    fun setSharing(conversationID: String, enabled: Boolean) {
        _sharing.update { if (enabled) it + conversationID else it - conversationID }
    }

    /** Forgets members who are no longer in the group. */
    fun retainMembers(conversationID: String, fingerprints: Set<String>) {
        synchronized(lock) {
            _pins.update { all ->
                val group = all[conversationID] ?: return@update all
                val kept = group.filterKeys { it in fingerprints }
                when {
                    kept.size == group.size -> all
                    kept.isEmpty() -> all - conversationID
                    else -> all + (conversationID to kept)
                }
            }
            scheduleExpiry()
        }
    }

    /** Forgets a group that was left or that we were removed from. */
    fun removeGroup(conversationID: String) {
        synchronized(lock) {
            _pins.update { it - conversationID }
            _sharing.update { it - conversationID }
            scheduleExpiry()
        }
    }

    fun wipe() {
        synchronized(lock) {
            expiryJob?.cancel()
            expiryJob = null
            expiryAtMs = Long.MAX_VALUE
            _pins.value = emptyMap()
            _sharing.value = emptySet()
        }
    }

    /** Drops what has expired. The timer calls this; tests may too. */
    fun pruneExpired() {
        synchronized(lock) {
            val nowMs = clock()
            _pins.update { all ->
                val pruned = all.mapValues { (_, group) ->
                    group.mapNotNull { (fingerprint, pin) -> pin.pruned(nowMs)?.let { fingerprint to it } }
                        .toMap()
                }.filterValues { it.isNotEmpty() }
                if (pruned == all) all else pruned
            }
            scheduleExpiry()
        }
    }

    /** Wakes up at the earliest expiry. Must hold [lock]. */
    private fun scheduleExpiry() {
        val nextMs = _pins.value.values.asSequence()
            .flatMap { it.values.asSequence() }
            .mapNotNull { it.nextExpiryMs }
            .minOrNull()
        if (nextMs == null) {
            expiryJob?.cancel()
            expiryJob = null
            expiryAtMs = Long.MAX_VALUE
            return
        }
        if (expiryJob?.isActive == true && expiryAtMs <= nextMs) return
        expiryJob?.cancel()
        expiryAtMs = nextMs
        expiryJob = scope.launch {
            delay((nextMs - clock()).coerceAtLeast(0))
            synchronized(lock) {
                if (expiryAtMs == nextMs) {
                    expiryJob = null
                    expiryAtMs = Long.MAX_VALUE
                }
            }
            pruneExpired()
        }
    }

    companion object {
        /** How long a check-in is shown, as on iOS. */
        const val CHECK_IN_TTL_MS = 30 * 60 * 1000L
    }
}

/** Eight compass directions, for describing where a member is. */
enum class CrewCardinal { N, NE, E, SE, S, SW, W, NW }

/** Where a member is, seen from us. */
data class CrewRelativeVector(
    val distanceMeters: Double,
    /** True bearing from us to them, `0 until 360` degrees. */
    val bearingDegrees: Double,
    val cardinal: CrewCardinal
)

/** Offline great-circle math for the radar: no map or network is involved. */
object CrewGeo {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun relativeVector(
        fromLatitude: Double,
        fromLongitude: Double,
        toLatitude: Double,
        toLongitude: Double
    ): CrewRelativeVector {
        val lat1 = Math.toRadians(fromLatitude)
        val lat2 = Math.toRadians(toLatitude)
        val dLat = Math.toRadians(toLatitude - fromLatitude)
        val dLon = Math.toRadians(toLongitude - fromLongitude)

        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        val distance = EARTH_RADIUS_METERS * 2 * atan2(sqrt(a), sqrt((1 - a).coerceAtLeast(0.0)))

        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val bearing = (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        val cardinal = CrewCardinal.entries[(((bearing + 22.5) % 360.0) / 45.0).toInt() % 8]
        return CrewRelativeVector(distance, bearing, cardinal)
    }

    fun relativeVector(from: CrewLocationBeacon, to: CrewLocationBeacon): CrewRelativeVector =
        relativeVector(from.latitude, from.longitude, to.latitude, to.longitude)
}
