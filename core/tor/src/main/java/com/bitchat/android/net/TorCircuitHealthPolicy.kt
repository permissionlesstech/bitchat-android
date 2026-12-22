package com.bitchat.android.net

import android.os.SystemClock

/**
 * Decides when a Tor session that already finished bootstrapping should stop being reported as
 * connected.
 *
 * Arti's bootstrap milestones only fire on the way up. Once a guard is usable the session is
 * latched to 100%, and losing every exit circuit afterwards produces a stream of SOCKS errors
 * that no bootstrap milestone contradicts — so the indicator keeps claiming a working Tor.
 *
 * Circuit failures are a normal part of Tor operation, so a single burst must not move the
 * indicator. A downgrade requires [failureThreshold] failures that also span at least
 * [minSpanMs], which separates "three parallel attempts lost a flaky circuit" from "still
 * failing twenty seconds later". Progress on the wire clears the tally.
 *
 * Kept free of coroutine dependencies and accepts an injectable monotonic clock so the policy is
 * directly testable.
 */
internal class TorCircuitHealthPolicy(
    private val failureThreshold: Int = CIRCUIT_FAILURE_THRESHOLD,
    private val minSpanMs: Long = CIRCUIT_FAILURE_MIN_SPAN_MS,
    private val windowMs: Long = CIRCUIT_FAILURE_WINDOW_MS,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
) {
    internal companion object {
        internal const val CIRCUIT_FAILURE_THRESHOLD: Int = 4
        internal const val CIRCUIT_FAILURE_MIN_SPAN_MS: Long = 20_000L
        internal const val CIRCUIT_FAILURE_WINDOW_MS: Long = 120_000L
        // Matched as substrings, in the same style as the bootstrap milestones in ArtiTorManager.
        //
        // Deliberately not "SOCKS connection error": tools/arti-build/src/lib.rs logs that
        // wrapper for every error out of handle_socks_connection, including local protocol
        // faults raised long before a circuit is attempted ("Invalid SOCKS handshake",
        // "Unsupported SOCKS version", "Unsupported SOCKS command"). Anything on the device that
        // speaks SOCKS badly to the local port would otherwise read as a dead Tor.
        //
        // These two only appear once an exit circuit could not be built or used —
        // "Failed to connect through Tor" is logged solely on client.connect() failure, and the
        // second is arti's own detail for that error, which is what the report in #610 shows.
        val FAILURE_MARKERS = listOf(
            "Failed to connect through Tor",
            "Failed to obtain exit circuit"
        )
    }

    private var failureCount = 0
    private var windowStartedAtMs = 0L

    fun isCircuitFailure(line: String): Boolean =
        FAILURE_MARKERS.any { line.contains(it, ignoreCase = true) }

    /**
     * Records one circuit failure at [nowMs] and reports whether the session has now failed for
     * long enough, and often enough, to stop being advertised as connected.
     */
    @Synchronized
    fun onCircuitFailure(nowMs: Long = clock()): Boolean {
        val elapsed = nowMs - windowStartedAtMs
        // A stale window, or a clock that moved backwards, starts counting again.
        if (failureCount == 0 || elapsed > windowMs || elapsed < 0L) {
            windowStartedAtMs = nowMs
            failureCount = 1
            return false
        }

        failureCount++
        return failureCount >= failureThreshold && elapsed >= minSpanMs
    }

    @Synchronized
    fun reset() {
        failureCount = 0
        windowStartedAtMs = 0L
    }
}
