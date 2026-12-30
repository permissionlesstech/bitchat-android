package com.bitchat.android.groups.crew

import android.os.SystemClock
import com.bitchat.android.groups.CrewPinDispatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How sharing our live location is going. */
enum class CrewShareHealth {
    /** No group shares. */
    IDLE,
    /** Waiting for the first fix of a share. */
    LOCATING,
    /** Pins are going out. */
    LIVE,
    /** The device has not found a recent fix, for example indoors. */
    NO_FIX,
    /** Location is not allowed for the app. */
    UNAVAILABLE,
    /** A fix was found, but no group took the pin. */
    NOT_SENT
}

/**
 * Shares our live location with every group that has sharing on: a pin every
 * [UPDATE_INTERVAL_MS], or [STILL_INTERVAL_MS] while we stay in one place, until each share ends.
 *
 * Pins always go out over the mesh, and over the relays at most every [RELAY_INTERVAL_MS] per
 * group, which keeps relay traffic within limits. Each pin is shown for [PIN_TTL_SECONDS] at most,
 * so that it disappears soon after sharing stops.
 *
 * Whoever stays in one place is not located by GPS meanwhile, but by Wi-Fi and cell towers. That
 * only tells whether they are still there: their pin keeps the last precise position. Once they set
 * off, or if nothing tells for [MAX_PIN_FIX_AGE_MS], the GPS is back.
 *
 * Wakes directly on location callbacks from [CrewPinLocator.fixUpdates] and measures intervals
 * on [monotonicClock] (`elapsedRealtime`), so screen-off CPU sleep or wall-clock NTP adjustments
 * never stall pin transmission.
 */
class CrewPinSharer(
    scope: CoroutineScope,
    private val radar: CrewRadarStore,
    private val locator: () -> CrewPinLocator,
    /** Allows reading the location before it is needed; the caller decides whether it may. */
    private val prepareAccess: () -> Unit,
    private val batteryPercent: () -> Int?,
    private val send: suspend (conversationID: String, pin: CrewLocationBeacon, viaRelays: Boolean) -> CrewPinDispatch,
    private val clock: () -> Long = System::currentTimeMillis,
    private val monotonicClock: () -> Long = SystemClock::elapsedRealtime,
    /** Whether something else needs our precise position too, even while we stay in one place. */
    private val needsPrecision: () -> Boolean = { false }
) {
    private val _health = MutableStateFlow(CrewShareHealth.IDLE)
    val health: StateFlow<CrewShareHealth> = _health.asStateFlow()

    init {
        scope.launch {
            radar.sharing
                .map { it.isNotEmpty() }
                .distinctUntilChanged()
                .collectLatest { isSharing ->
                    if (isSharing) share() else _health.value = CrewShareHealth.IDLE
                }
        }
    }

    private suspend fun share() {
        prepareAccess()
        val locator = locator()
        val startedMonoMs = monotonicClock()
        val lastRelayMonoMs = HashMap<String, Long>()
        val stillness = CrewStillness()
        // Null sends the next fix at once.
        var nextSendMonoMs: Long? = null
        var canSavePower = true
        var leftAtMonoMs = Long.MIN_VALUE
        _health.value = CrewShareHealth.LOCATING
        try {
            // The first pin goes out as soon as there is a fix, reusing one already fresh.
            if (locator.recentFix(MAX_FIRST_FIX_AGE_MS) == null) locator.freshFix()
            while (true) {
                if (locator.isSavingPower && locator.canRead) {
                    val rough = locator.roughFix
                    val hasLeft = rough != null && !stillness.update(rough)
                    if (rough != null && !hasLeft) locator.confirmPlace(rough)
                    if (hasLeft || locator.recentFix(MAX_PIN_FIX_AGE_MS - 1) == null) {
                        if (hasLeft) leftAtMonoMs = rough.elapsedRealtimeMs else canSavePower = false
                        nextSendMonoMs = null
                        val intervalMs = if (hasLeft) UPDATE_INTERVAL_MS else STILL_INTERVAL_MS
                        withTimeoutOrNull(nextTickDelay(radar.sharing.value, CrewPinLocator.FIX_TIMEOUT_MS)) {
                            locator.fixUpdates.onSubscription { locator.startUpdates(intervalMs) }.first()
                        }
                    }
                }
                radar.endExpiredShares()
                val shares = radar.sharing.value
                if (shares.isEmpty()) return
                prepareAccess()
                val fix = locator.recentFix(MAX_PIN_FIX_AGE_MS)?.takeIf { it.elapsedRealtimeMs > leftAtMonoMs }
                fix?.let(stillness::update)
                val intervalMs = if (stillness.isStill) STILL_INTERVAL_MS else UPDATE_INTERVAL_MS
                if (!stillness.isStill) canSavePower = true
                locator.startUpdates(
                    intervalMs,
                    savePower = stillness.isStill && fix != null && canSavePower && !needsPrecision()
                )
                val nowMonoMs = monotonicClock()
                val isDue = nextSendMonoMs?.let { nowMonoMs >= it - FIX_WAKE_JITTER_MS } ?: true
                _health.value = when {
                    fix != null && !isDue -> _health.value
                    fix != null -> {
                        nextSendMonoMs = nowMonoMs + intervalMs
                        sendAll(fix, shares, lastRelayMonoMs, nowMonoMs)
                    }
                    !locator.canRead -> CrewShareHealth.UNAVAILABLE
                    nowMonoMs - startedMonoMs < CrewPinLocator.FIX_TIMEOUT_MS -> CrewShareHealth.LOCATING
                    else -> CrewShareHealth.NO_FIX
                }
                val untilSendMs = if (fix != null) nextSendMonoMs?.minus(nowMonoMs) else null
                // By then the GPS must take over, unless a rough fix has confirmed our place.
                val untilStaleMs = fix?.takeIf { locator.isSavingPower }
                    ?.let { it.elapsedRealtimeMs + MAX_PIN_FIX_AGE_MS - nowMonoMs }
                val waitMs = nextTickDelay(shares, minOf(untilSendMs ?: intervalMs, untilStaleMs ?: Long.MAX_VALUE))
                if (waitMs > 0) {
                    withTimeoutOrNull(waitMs) {
                        locator.fixUpdates.first { update ->
                            // Whoever sets off is followed at the usual pace again at once.
                            if (stillness.isStill && !stillness.update(update)) {
                                nextSendMonoMs = null
                                return@first true
                            }
                            nextSendMonoMs?.let { monotonicClock() >= it - FIX_WAKE_JITTER_MS } ?: true
                        }
                    }
                }
            }
        } finally {
            prepareAccess()
            if (!locator.isAllowed) locator.stopUpdates()
        }
    }

    private suspend fun sendAll(
        fix: CrewFix,
        shares: Map<String, CrewShare>,
        lastRelayMonoMs: MutableMap<String, Long>,
        nowMonoMs: Long
    ): CrewShareHealth {
        val nowMs = clock()
        val battery = batteryPercent()
        var isSent = false
        shares.forEach { (conversationID, share) ->
            val pin = fix.toBeacon(battery, pinTtlSeconds(share, nowMs)) ?: return@forEach
            val viaRelays = lastRelayMonoMs[conversationID]
                ?.let { nowMonoMs - it >= RELAY_INTERVAL_MS - RELAY_SLACK_MS } ?: true
            val dispatch = send(conversationID, pin, viaRelays)
            if (dispatch.accepted) {
                isSent = true
                // Only advance the relay cooldown when relays were actually offered the pin;
                // if Nostr was temporarily disconnected, the next tick retries right away.
                if (viaRelays && dispatch.sentOverRelays) {
                    lastRelayMonoMs[conversationID] = nowMonoMs
                }
            }
        }
        lastRelayMonoMs.keys.retainAll(shares.keys)
        return if (isSent) CrewShareHealth.LIVE else CrewShareHealth.NOT_SENT
    }

    /** The next update, or earlier when a share ends before it. */
    private fun nextTickDelay(shares: Map<String, CrewShare>, intervalMs: Long): Long {
        val untilEnd = shares.values.mapNotNull { it.untilMs }.minOrNull()?.minus(clock())
        return minOf(intervalMs, untilEnd ?: Long.MAX_VALUE).coerceAtLeast(0)
    }

    companion object {
        /** How often a new pin goes out while sharing. Every fix costs the battery. */
        const val UPDATE_INTERVAL_MS = 30_000L
        /** The same while we stay in one place; see [CrewStillness]. */
        const val STILL_INTERVAL_MS = 60_000L
        /** Slack for OS location callback timing jitter so a slightly early fix wakes immediately. */
        internal const val FIX_WAKE_JITTER_MS = 1_000L
        /** How often a pin also goes out over the relays, per group. */
        const val RELAY_INTERVAL_MS = 60_000L
        /** Slack for updates that come a little early, or the relays would miss a turn. */
        private const val RELAY_SLACK_MS = 5_000L
        /** A share begins with a fix at most this old, or reads a new one. */
        const val MAX_FIRST_FIX_AGE_MS = 30_000L
        /** A pin carries a fix at most this old. */
        const val MAX_PIN_FIX_AGE_MS = 90_000L
        /** How long receivers show a live pin, at most: long enough for one that gets lost. */
        const val PIN_TTL_SECONDS = 180

        /** A pin never outlives its share, though receivers keep it for at least a minute. */
        fun pinTtlSeconds(share: CrewShare, nowMs: Long): Int {
            val remainingSeconds = share.untilMs?.let { ((it - nowMs + 999) / 1000).toInt() }
                ?: PIN_TTL_SECONDS
            return remainingSeconds.coerceIn(CrewLocationBeacon.MIN_TTL_SECONDS, PIN_TTL_SECONDS)
        }
    }
}
