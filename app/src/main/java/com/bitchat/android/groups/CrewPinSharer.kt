package com.bitchat.android.groups

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
 * [UPDATE_INTERVAL_MS], until each share ends.
 *
 * Pins always go out over the mesh, and over the relays at most every [RELAY_INTERVAL_MS] per
 * group, which keeps relay traffic within limits. Each pin is shown for [PIN_TTL_SECONDS] at most,
 * so that it disappears soon after sharing stops.
 */
internal class CrewPinSharer(
    scope: CoroutineScope,
    private val radar: CrewRadarStore,
    private val locator: () -> CrewPinLocator,
    /** Allows reading the location before it is needed; the caller decides whether it may. */
    private val prepareAccess: () -> Unit,
    private val batteryPercent: () -> Int?,
    private val send: suspend (conversationID: String, pin: CrewLocationBeacon, viaRelays: Boolean) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis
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
        val startedMs = clock()
        val lastRelayMs = HashMap<String, Long>()
        _health.value = CrewShareHealth.LOCATING
        try {
            // The first pin goes out as soon as there is a fix, reusing one already fresh.
            if (locator.recentFix(MAX_PIN_FIX_AGE_MS) == null) locator.freshFix()
            while (true) {
                radar.endExpiredShares()
                val shares = radar.sharing.value
                if (shares.isEmpty()) return
                prepareAccess()
                locator.startUpdates(UPDATE_INTERVAL_MS)
                val fix = locator.recentFix(MAX_PIN_FIX_AGE_MS)
                _health.value = when {
                    fix != null -> sendAll(fix, shares, lastRelayMs)
                    !locator.canRead -> CrewShareHealth.UNAVAILABLE
                    clock() - startedMs < CrewPinLocator.FIX_TIMEOUT_MS -> CrewShareHealth.LOCATING
                    else -> CrewShareHealth.NO_FIX
                }
                delay(nextTickDelay(shares))
            }
        } finally {
            prepareAccess()
            if (!locator.isAllowed) locator.stopUpdates()
        }
    }

    private suspend fun sendAll(
        fix: CrewFix,
        shares: Map<String, CrewShare>,
        lastRelayMs: MutableMap<String, Long>
    ): CrewShareHealth {
        val nowMs = clock()
        val battery = batteryPercent()
        var isSent = false
        shares.forEach { (conversationID, share) ->
            val pin = fix.toBeacon(battery, pinTtlSeconds(share, nowMs)) ?: return@forEach
            val viaRelays = lastRelayMs[conversationID]?.let { nowMs - it >= RELAY_INTERVAL_MS } ?: true
            if (send(conversationID, pin, viaRelays)) {
                isSent = true
                if (viaRelays) lastRelayMs[conversationID] = nowMs
            }
        }
        lastRelayMs.keys.retainAll(shares.keys)
        return if (isSent) CrewShareHealth.LIVE else CrewShareHealth.NOT_SENT
    }

    /** The next update, or earlier when a share ends before it. */
    private fun nextTickDelay(shares: Map<String, CrewShare>): Long {
        val untilEnd = shares.values.mapNotNull { it.untilMs }.minOrNull()?.minus(clock())
        return minOf(UPDATE_INTERVAL_MS, untilEnd ?: Long.MAX_VALUE).coerceAtLeast(0)
    }

    companion object {
        /** How often a new pin goes out while sharing. */
        const val UPDATE_INTERVAL_MS = 10_000L
        /** How often a pin also goes out over the relays, per group. */
        const val RELAY_INTERVAL_MS = 30_000L
        /** A pin carries a fix at most this old. */
        const val MAX_PIN_FIX_AGE_MS = 30_000L
        /** How long receivers show a live pin, at most. */
        const val PIN_TTL_SECONDS = 120

        /** A pin never outlives its share, though receivers keep it for at least a minute. */
        internal fun pinTtlSeconds(share: CrewShare, nowMs: Long): Int {
            val remainingSeconds = share.untilMs?.let { ((it - nowMs + 999) / 1000).toInt() }
                ?: PIN_TTL_SECONDS
            return remainingSeconds.coerceIn(CrewLocationBeacon.MIN_TTL_SECONDS, PIN_TTL_SECONDS)
        }
    }
}
