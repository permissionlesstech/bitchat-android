package com.bitchat.android.nostr.relay

import com.bitchat.android.net.TorCircuitHealth

/**
 * When to try a relay for the sake of finding out how Tor is doing.
 *
 * [RelayReconnectPolicy] spaces out attempts because the relay is presumed broken. Once Tor itself
 * is the suspect, that spacing only delays noticing an outage or its end. These attempts come on
 * top of it, one relay at a time and only to relays that are in use anyway.
 */
internal object TorProbePolicy {
    /**
     * Enough to try two relays and one of them again, which is what it takes to rule out that a
     * single relay is to blame, plus a spare. Then a lone silent relay is left to its own backoff.
     */
    const val MAX_PROBES_IN_DOUBT: Int = 4

    /** Leaves the ten seconds that Arti gives an exit to answer. */
    const val IN_DOUBT_INTERVAL_MS: Long = 10_000L
    const val FIRST_IN_DOUBT_DELAY_MS: Long = 2_000L

    /** A doubt this old that no relay could be tried for is no longer about the present. */
    const val MAX_DOUBT_MS: Long = 5 * 60_000L

    /** An outage that lasts this long is unlikely to end in the next few seconds. */
    const val LONG_OUTAGE_MS: Long = 5 * 60_000L

    /**
     * Delay before the next probe, or null when there is nothing to find out.
     *
     * @param probes how many relays have been tried since [health] came about
     * @param elapsedMs how long it has lasted
     */
    fun nextDelayMs(
        health: TorCircuitHealth,
        probes: Int,
        elapsedMs: Long,
        inBackground: Boolean
    ): Long? = when (health) {
        TorCircuitHealth.WORKING -> null
        TorCircuitHealth.IN_DOUBT -> when {
            probes >= MAX_PROBES_IN_DOUBT || elapsedMs >= MAX_DOUBT_MS -> null
            probes == 0 -> FIRST_IN_DOUBT_DELAY_MS
            else -> IN_DOUBT_INTERVAL_MS
        }
        TorCircuitHealth.FAILING -> {
            val longOutage = elapsedMs >= LONG_OUTAGE_MS
            when {
                inBackground -> if (longOutage) 5 * 60_000L else 60_000L
                else -> if (longOutage) 60_000L else 15_000L
            }
        }
    }
}
