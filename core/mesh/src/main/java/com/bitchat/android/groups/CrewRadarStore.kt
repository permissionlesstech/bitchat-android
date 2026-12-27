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

/** Something a member sent at [sentAtMs], shown until [expiresAtMs]. */
data class CrewTimed<out T>(val value: T, val sentAtMs: Long, val expiresAtMs: Long) {
    fun isLiveAt(nowMs: Long): Boolean = expiresAtMs > nowMs
}

/** The latest Crew Mode pin and check-in of one member, each kept until it expires. */
data class CrewMemberPin(
    val fingerprint: String,
    val nickname: String,
    val location: CrewTimed<CrewLocationBeacon>?,
    val checkIn: CrewTimed<CrewCheckInPayload>?,
    val updatedAtMs: Long
) {
    val batteryPercent: Int?
        get() = location?.value?.batteryPercent ?: checkIn?.value?.batteryPercent

    /** A copy without what expired by [nowMs], or null once nothing is left. */
    fun pruned(nowMs: Long): CrewMemberPin? {
        val liveLocation = location?.takeIf { it.isLiveAt(nowMs) }
        val liveCheckIn = checkIn?.takeIf { it.isLiveAt(nowMs) }
        return when {
            liveLocation == null && liveCheckIn == null -> null
            liveLocation === location && liveCheckIn === checkIn -> this
            else -> copy(location = liveLocation, checkIn = liveCheckIn)
        }
    }

    internal val nextExpiryMs: Long?
        get() = listOfNotNull(location?.expiresAtMs, checkIn?.expiresAtMs).minOrNull()
}

/** Pins of one group by member fingerprint. */
typealias CrewGroupPins = Map<String, CrewMemberPin>

/**
 * Crew Mode pins and check-ins of the members of each group, by conversation ID and fingerprint.
 *
 * Lives in memory only and is never written anywhere. Everything expires on its own: a pin after
 * the lifetime its author gave it, a check-in after [CHECK_IN_TTL_MS]. A timer on [scope] drops
 * expired entries even while nothing is reading them.
 *
 * Also remembers in which groups this device shares its live location, and until when. That
 * choice is not persisted either, so sharing is off again after a restart.
 *
 * Safe to use from any thread.
 */
class CrewRadarStore(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val _pins = MutableStateFlow<Map<String, CrewGroupPins>>(emptyMap())
    /** Active pins by conversation ID. */
    val pins: StateFlow<Map<String, CrewGroupPins>> = _pins.asStateFlow()

    private val _sharing = MutableStateFlow<Map<String, CrewShare>>(emptyMap())
    /** Conversations in which this device shares its live location, and until when. */
    val sharing: StateFlow<Map<String, CrewShare>> = _sharing.asStateFlow()

    private val lock = Any()
    private var expiryJob: Job? = null
    private var expiryAtMs = Long.MAX_VALUE

    /**
     * Keeps a member's pin or check-in sent at [timestampMs]. A newer one of either kind replaces
     * the older, and an older one never overwrites what is newer.
     *
     * Returns whether [telemetry] has a check-in that is now the member's latest: false for one
     * that expired, or that a newer one overtook on the way here.
     */
    fun record(
        conversationID: String,
        fingerprint: String,
        nickname: String,
        telemetry: CrewTelemetry,
        timestampMs: Long
    ): Boolean {
        val nowMs = clock()
        val newLocation = telemetry.location
            ?.let { CrewTimed(it, timestampMs, timestampMs + it.ttlSeconds * 1000L) }
            ?.takeIf { it.isLiveAt(nowMs) }
        val newCheckIn = telemetry.checkIn
            ?.let { CrewTimed(it, timestampMs, timestampMs + CHECK_IN_TTL_MS) }
            ?.takeIf { it.isLiveAt(nowMs) }
        if (newLocation == null && newCheckIn == null) return false
        return synchronized(lock) {
            _pins.update { all ->
                val group = all[conversationID].orEmpty()
                val existing = group[fingerprint]?.pruned(nowMs)
                val updatedLocation = newLocation?.takeIf {
                    existing?.location == null || timestampMs >= existing.location.sentAtMs
                }
                val updatedCheckIn = newCheckIn?.takeIf {
                    existing?.checkIn == null || timestampMs >= existing.checkIn.sentAtMs
                }
                if (updatedLocation == null && updatedCheckIn == null) return@update all
                val isNewest = existing == null || timestampMs >= existing.updatedAtMs
                // Location and check-in merge independently so a live pin cannot hide an earlier check-in.
                val pin = CrewMemberPin(
                    fingerprint = fingerprint,
                    nickname = if (isNewest) nickname else existing.nickname,
                    location = updatedLocation ?: existing?.location,
                    checkIn = updatedCheckIn ?: existing?.checkIn,
                    updatedAtMs = if (isNewest) timestampMs else existing.updatedAtMs
                )
                all + (conversationID to group + (fingerprint to pin))
            }
            scheduleExpiry()
            newCheckIn != null && _pins.value[conversationID]?.get(fingerprint)?.checkIn == newCheckIn
        }
    }

    /** Whether we share our location with the group now; a share past its end no longer counts. */
    fun isSharing(conversationID: String): Boolean =
        _sharing.value[conversationID]?.isActiveAt(clock()) == true

    /** Shares our location with the group for [duration], from now. */
    fun startSharing(conversationID: String, duration: CrewShareDuration) {
        val share = CrewShare(duration, duration.durationMs?.let { clock() + it })
        _sharing.update { it + (conversationID to share) }
    }

    fun stopSharing(conversationID: String) {
        _sharing.update { it - conversationID }
    }

    /** Atomically ends live location sharing in all groups. */
    fun stopAllSharing() {
        _sharing.value = emptyMap()
    }

    /** Ends the shares whose time is up. */
    fun endExpiredShares() {
        val nowMs = clock()
        _sharing.update { shares ->
            val active = shares.filterValues { it.isActiveAt(nowMs) }
            if (active.size == shares.size) shares else active
        }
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
            _sharing.value = emptyMap()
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
            // In steps, because a delay stands still while the phone sleeps and the clock does not.
            delay((nextMs - clock()).coerceIn(0, MAX_EXPIRY_WAIT_MS))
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

        private const val MAX_EXPIRY_WAIT_MS = 30_000L

        /** The pins of a group, the most recently updated first. */
        fun byRecency(group: CrewGroupPins?): List<CrewMemberPin> =
            group.orEmpty().values.sortedByDescending { it.updatedAtMs }

        /** Whether anyone but us shares where they are. */
        fun isSomeoneElseLocated(group: CrewGroupPins?, myFingerprint: String?): Boolean =
            group.orEmpty().values.any {
                it.location != null && !it.fingerprint.equals(myFingerprint, ignoreCase = true)
            }

        /** Everyone of [pins] but us who asked for help and still does, the latest first. */
        fun urgent(pins: Collection<CrewMemberPin>, myFingerprint: String): List<CrewMemberPin> =
            pins.filter {
                !it.fingerprint.equals(myFingerprint, ignoreCase = true) &&
                    it.checkIn?.value?.status?.isUrgent == true
            }.sortedByDescending { it.checkIn?.sentAtMs }
    }
}

/** Sharing our live location with one group, until [untilMs] or, when null, until stopped. */
data class CrewShare(val duration: CrewShareDuration, val untilMs: Long?) {
    fun isActiveAt(nowMs: Long): Boolean = untilMs == null || untilMs > nowMs
}

/** For how long the user shares their live location. */
enum class CrewShareDuration(val durationMs: Long?) {
    ONE_HOUR(60 * 60_000L),
    FOUR_HOURS(4 * 60 * 60_000L),
    EIGHT_HOURS(8 * 60 * 60_000L),
    TWENTY_FOUR_HOURS(24 * 60 * 60_000L),
    /** As long as the crew is out: until the user stops, leaves the group or the app stops. */
    UNTIL_STOPPED(null);

    companion object {
        val DEFAULT = FOUR_HOURS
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
