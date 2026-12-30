package com.bitchat.android.net

/**
 * Tracks whether Tor currently carries traffic, from the [TorConnectOutcome] of each connect.
 *
 * Arti only reports progress while it starts up, so nothing it logs afterwards contradicts a
 * "connected" indicator once every circuit is gone. This policy supplies that missing signal. Tor is
 * [failing] once attempts have kept failing for a while with no exit answering in between, provided
 * that the failures cannot be the fault of one destination:
 *
 * - [TorConnectOutcome.NO_CIRCUIT] never involves the destination, so it counts by itself.
 * - [TorConnectOutcome.NO_ANSWER] counts once at least two destinations have failed. This is all
 *   that a dead network shows at first, because Arti reuses open circuits for about ten minutes.
 *
 * Any answer from an exit ends the outage at once. The first failure already puts Tor
 * [in doubt][TorCircuitHealth.IN_DOUBT], which asks callers for the attempts that settle the matter.
 *
 * Failing is a report, not a reason to restart. Arti keeps retrying guards and circuits on its own,
 * and a restart drops every open stream. What a restart does add is a clean slate for Arti's guard
 * backoff, which is kept in memory and grows with the length of an outage until it delays recovery
 * by many minutes. So a restart becomes due only in a long outage, at growing intervals, and only
 * when Arti has just failed to build a circuit. An idle or offline phone does not restart Tor.
 *
 * Not thread-safe. Kept free of Android and coroutine dependencies so it is directly testable.
 */
internal class TorCircuitHealthPolicy {
    internal companion object {
        /** One burst is not enough, because parallel attempts all lose the same circuit. */
        const val FAILURE_THRESHOLD: Int = 3
        const val FAILURE_MIN_SPAN_MS: Long = 20_000L

        /**
         * Failures further apart than this are separate events. Open streams carry traffic without
         * logging anything, so a long silence between two failures is not evidence of an outage.
         * Must exceed the minute that Arti spends on one attempt plus a caller's usual backoff.
         */
        const val FAILURE_MAX_GAP_MS: Long = 5 * 60_000L

        const val FIRST_RESTART_AFTER_MS: Long = 5 * 60_000L
        const val MAX_RESTART_INTERVAL_MS: Long = 30 * 60_000L
    }

    /** True from the moment an outage is established until an exit answers. */
    var failing: Boolean = false
        private set

    val circuits: TorCircuits
        get() = TorCircuits(
            health = when {
                failing -> TorCircuitHealth.FAILING
                failures > 0 -> TorCircuitHealth.IN_DOUBT
                else -> TorCircuitHealth.WORKING
            },
            failureRun = failureRun
        )

    private var failureRun = 0
    private var inFlight = 0

    // The current run: consecutive failures with no answer in between.
    private var failures = 0
    private var circuitFailures = 0
    private var firstFailureAtMs = 0L
    private var lastFailureAtMs = 0L

    // Failure lines do not name their destination. These two bound how many failures of the run a
    // single destination can account for: its own attempts, plus any that were already under way.
    private val startedByDestination = mutableMapOf<String, Int>()
    private var inFlightBeforeRun = 0

    private var restartIntervalMs = FIRST_RESTART_AFTER_MS
    private var restartCountedFromMs = 0L

    /** Records that a connect to [destination] was started. Every start is followed by an outcome. */
    fun onStarted(destination: String) {
        inFlight++
        // Once established, an outage no longer depends on who failed.
        if (!failing) startedByDestination.merge(destination, 1, Int::plus)
    }

    /** Records an attempt that ended at [nowMs] and returns true when a restart is due. */
    fun onOutcome(outcome: TorConnectOutcome, nowMs: Long): Boolean {
        inFlight = (inFlight - 1).coerceAtLeast(0)
        return when (outcome) {
            TorConnectOutcome.EXIT_ANSWERED -> {
                endOutage()
                false
            }

            TorConnectOutcome.NO_ANSWER -> {
                recordFailure(nowMs, noCircuit = false)
                false
            }

            TorConnectOutcome.NO_CIRCUIT -> {
                recordFailure(nowMs, noCircuit = true)
                restartIsDue(nowMs)
            }

            TorConnectOutcome.INCONCLUSIVE -> {
                // This attempt cannot become one of the failures that the next run has to explain.
                if (failures == 0) startNewRun()
                false
            }
        }
    }

    /** Forgets everything, for a session that has nothing to do with the previous one. */
    fun reset() {
        onProxyStopped()
        endOutage()
    }

    /** Stopping the proxy drops unfinished attempts without an outcome. An outage continues. */
    fun onProxyStopped() {
        inFlight = 0
        if (!failing) startNewRun()
    }

    /** Failures on a network that is gone cast no doubt on Tor. An established outage continues. */
    fun onNetworkLost() {
        if (!failing) startNewRun()
    }

    private fun endOutage() {
        failing = false
        restartIntervalMs = FIRST_RESTART_AFTER_MS
        startNewRun()
    }

    private fun startNewRun() {
        failures = 0
        circuitFailures = 0
        startedByDestination.clear()
        inFlightBeforeRun = inFlight
    }

    private fun recordFailure(nowMs: Long, noCircuit: Boolean) {
        if (failing) return
        if (failures > 0 && nowMs - lastFailureAtMs > FAILURE_MAX_GAP_MS) {
            startNewRun()
            inFlightBeforeRun++ // The attempt that just ended was started before this run.
        }
        if (failures == 0) {
            firstFailureAtMs = nowMs
            failureRun++
        }
        lastFailureAtMs = nowMs
        failures++
        if (noCircuit) circuitFailures++

        failing = nowMs - firstFailureAtMs >= FAILURE_MIN_SPAN_MS &&
            (circuitFailures >= FAILURE_THRESHOLD ||
                failures >= FAILURE_THRESHOLD && failuresSpanDestinations())
        if (failing) {
            restartCountedFromMs = firstFailureAtMs
            startedByDestination.clear()
        }
    }

    private fun failuresSpanDestinations(): Boolean {
        val mostFromOneDestination = startedByDestination.values.maxOrNull() ?: 0
        return failures > inFlightBeforeRun + mostFromOneDestination
    }

    private fun restartIsDue(nowMs: Long): Boolean {
        if (!failing || nowMs - restartCountedFromMs < restartIntervalMs) return false
        restartCountedFromMs = nowMs
        restartIntervalMs = (restartIntervalMs * 2).coerceAtMost(MAX_RESTART_INTERVAL_MS)
        return true
    }
}
