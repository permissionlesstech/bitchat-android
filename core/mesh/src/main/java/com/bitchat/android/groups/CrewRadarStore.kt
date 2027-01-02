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

/** The latest Crew Mode pin, check-in and beacon of one member, each kept until it expires. */
data class CrewMemberPin(
    val fingerprint: String,
    val nickname: String,
    val location: CrewTimed<CrewLocationBeacon>?,
    val checkIn: CrewTimed<CrewCheckInPayload>?,
    val updatedAtMs: Long,
    /** Where their beacons were heard last, while they do not share or after they were lost. */
    val lastSeen: CrewLastSeen? = null,
    /** When they last asked to forget where they had been. A pin from before is not kept. */
    val forgottenAtMs: Long = 0
) {
    val batteryPercent: Int?
        get() = location?.value?.batteryPercent
            ?: checkIn?.value?.batteryPercent
            ?: lastSeen?.batteryPercent

    /** Where to show them: live while they share, otherwise where they were last seen. */
    val place: CrewLocationBeacon? get() = location?.value ?: lastSeen?.sighting?.location

    /** When they were at [place]. */
    val placeAtMs: Long? get() = location?.sentAtMs ?: lastSeen?.sighting?.atMs

    /** Whether [place] is from the past rather than live. */
    val isPlaceLastSeen: Boolean get() = location == null && place != null

    /** A copy without what expired by [nowMs], or null once nothing is left. */
    fun pruned(nowMs: Long): CrewMemberPin? {
        val liveLocation = location?.takeIf { it.isLiveAt(nowMs) }
        val liveCheckIn = checkIn?.takeIf { it.isLiveAt(nowMs) }
        val currentLastSeen = lastSeen?.pruned(nowMs)?.let { seen ->
            // Their beacons allow to keep where they are, so the last pin of a share that broke off may stay.
            location?.takeIf { liveLocation == null && it.sentAtMs > forgottenAtMs }?.let(seen::withLastPin) ?: seen
        }
        return when {
            liveLocation == null && liveCheckIn == null && currentLastSeen == null -> null
            liveLocation === location && liveCheckIn === checkIn && currentLastSeen === lastSeen -> this
            else -> copy(location = liveLocation, checkIn = liveCheckIn, lastSeen = currentLastSeen)
        }
    }

    internal val nextExpiryMs: Long?
        get() = listOfNotNull(location?.expiresAtMs, checkIn?.expiresAtMs, lastSeen?.nextExpiryMs).minOrNull()
}

/** Pins of one group by member fingerprint. */
typealias CrewGroupPins = Map<String, CrewMemberPin>

/**
 * Crew Mode pins and check-ins of the members of each group, by conversation ID and fingerprint.
 *
 * Pins and check-ins live in memory only and are never written anywhere. Where members were last
 * seen is needed most after a while, so [CrewFinder] keeps [lastSeenSnapshot] in a sealed file.
 * Everything expires on its own: a pin and what a beacon told us after the lifetime its author gave
 * it, a check-in after [CHECK_IN_TTL_MS]. A timer on [scope] drops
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

    /** When members asked to forget them, by conversation ID and fingerprint. */
    private val _forgotten = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    val forgotten: StateFlow<Map<String, Map<String, Long>>> = _forgotten.asStateFlow()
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
                    updatedAtMs = if (isNewest) timestampMs else existing.updatedAtMs,
                    lastSeen = existing?.lastSeen,
                    forgottenAtMs = forgotten.value[conversationID]?.get(fingerprint) ?: 0
                )
                all + (conversationID to group + (fingerprint to pin))
            }
            scheduleExpiry()
            newCheckIn != null && _pins.value[conversationID]?.get(fingerprint)?.checkIn == newCheckIn
        }
    }

    /** Adds what a beacon of a member told us. Ignored if they have since asked to be forgotten. */
    fun recordSeen(conversationID: String, fingerprint: String, nickname: String, seen: CrewLastSeen) {
        val nowMs = clock()
        val current = seen.pruned(nowMs) ?: return
        synchronized(lock) {
            if (current.heardAtMs <= (forgotten.value[conversationID]?.get(fingerprint) ?: 0)) return
            _pins.update { all ->
                val group = all[conversationID].orEmpty()
                val existing = group[fingerprint]?.pruned(nowMs)
                val merged = existing?.lastSeen?.merge(current) ?: current
                if (existing != null && merged == existing.lastSeen) return@update all
                val pin = existing?.copy(
                    lastSeen = merged,
                    updatedAtMs = maxOf(existing.updatedAtMs, merged.heardAtMs)
                ) ?: CrewMemberPin(
                    fingerprint,
                    nickname,
                    location = null,
                    checkIn = null,
                    merged.heardAtMs,
                    merged,
                    forgottenAtMs = forgotten.value[conversationID]?.get(fingerprint) ?: 0
                )
                all + (conversationID to group + (fingerprint to pin))
            }
            scheduleExpiry()
        }
    }

    /** Forgets where a member was seen up to [atMs], because they no longer want to be found. */
    fun forgetSeen(conversationID: String, fingerprint: String, atMs: Long) = synchronized(lock) {
        val group = forgotten.value[conversationID].orEmpty()
        if (atMs <= (group[fingerprint] ?: 0)) return@synchronized
        _forgotten.value = forgotten.value + (conversationID to group + (fingerprint to atMs))
        _pins.update { all ->
            val members = all[conversationID] ?: return@update all
            val pin = members[fingerprint] ?: return@update all
            val left = pin.copy(lastSeen = pin.lastSeen?.takeIf { it.heardAtMs > atMs }, forgottenAtMs = atMs)
                .pruned(clock())
            val kept = if (left == null) members - fingerprint else members + (fingerprint to left)
            if (kept.isEmpty()) all - conversationID else all + (conversationID to kept)
        }
        scheduleExpiry()
    }

    fun lastSeenSnapshot(): CrewLastSeenSnapshot = synchronized(lock) {
        val oldestMs = clock() - CrewFindBeacon.MAX_KEEP_MINUTES * 60_000L
        _forgotten.value = forgotten.value.mapValues { (_, members) -> members.filterValues { it >= oldestMs } }
            .filterValues { it.isNotEmpty() }
        CrewLastSeenSnapshot(
            _pins.value.mapValues { (_, group) ->
                group.mapNotNull { (fingerprint, pin) -> pin.lastSeen?.let { fingerprint to it } }.toMap()
            }.filterValues { it.isNotEmpty() },
            forgotten.value
        )
    }

    /** Brings back what was saved, for members as [nicknameOf] knows them; null for anyone else. */
    fun restoreLastSeen(
        snapshot: CrewLastSeenSnapshot,
        nicknameOf: (conversationID: String, fingerprint: String) -> String?
    ) {
        synchronized(lock) {
            snapshot.forgotten.forEach { (conversationID, members) ->
                val known = members.filterKeys { nicknameOf(conversationID, it) != null }
                if (known.isNotEmpty()) {
                    _forgotten.value = forgotten.value + (conversationID to known + forgotten.value[conversationID].orEmpty())
                }
            }
        }
        snapshot.seen.forEach { (conversationID, members) ->
            members.forEach { (fingerprint, seen) ->
                nicknameOf(conversationID, fingerprint)?.let { recordSeen(conversationID, fingerprint, it, seen) }
            }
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
            forgotten.value[conversationID]?.let { members ->
                _forgotten.value = forgotten.value + (conversationID to members.filterKeys { it in fingerprints })
            }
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
            _forgotten.value = forgotten.value - conversationID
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
            _forgotten.value = emptyMap()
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

        /** Whether the radar shows anyone but us, live or where they were last seen. */
        fun isSomeoneElseLocated(group: CrewGroupPins?, myFingerprint: String?): Boolean =
            group.orEmpty().values.any {
                it.place != null && !it.fingerprint.equals(myFingerprint, ignoreCase = true)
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
