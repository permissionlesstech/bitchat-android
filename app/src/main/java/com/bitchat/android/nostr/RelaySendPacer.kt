package com.bitchat.android.nostr

import java.util.PriorityQueue
import kotlin.math.ceil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What goes first when a relay cannot take everything at once. */
enum class RelayPriority {
    /** What someone wrote. */
    MESSAGE,
    /** Delivery and read receipts. */
    RECEIPT,
    /** What nobody waits for. It only gets a share, so that there is always room for the others. */
    BACKGROUND
}

/**
 * Keeps us from publishing faster than relays allow. Each relay has a pace of its own: a number of
 * events at once and then a steady trickle, which gets slower when the relay says it is too fast.
 *
 * Relays do not announce their limits, count by IP address and may ban whoever goes on, which would
 * hit every message alike. Tell the pacer about refusals with [onRateLimited].
 */
internal class RelaySendPacer(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long
) {
    private class Waiter(val priority: RelayPriority, val order: Long) {
        val turn = CompletableDeferred<Boolean>()
    }

    /** Holds up to [size] and gets one more every [intervalMs]. */
    private class Bucket(private val size: Int, private val intervalMs: Long, private var atMs: Long) {
        private var left = size.toDouble()

        fun refill(nowMs: Long, slowdown: Int) {
            val refilled = left + (nowMs - atMs).coerceAtLeast(0) / intervalAt(slowdown)
            left = minOf(sizeAt(slowdown).toDouble(), refilled)
            atMs = nowMs
        }

        fun take() { left -= 1 }
        fun giveBack() { left += 1 }
        fun isFull(slowdown: Int) = left >= sizeAt(slowdown)

        fun empty(nowMs: Long) {
            left = 0.0
            atMs = nowMs
        }

        /** How long until there are [count] to take, or as many as it ever holds, and [reserve] of the size stays. */
        fun waitMs(slowdown: Int, reserve: Double, count: Int): Long {
            val kept = (sizeAt(slowdown) * reserve).toInt()
            val missing = minOf(count, sizeAt(slowdown) - kept) + kept - left
            return if (missing <= 1e-6) 0 else ceil(missing * intervalAt(slowdown)).toLong()
        }

        private fun sizeAt(slowdown: Int) = maxOf(1, size shr (2 * slowdown))
        private fun intervalAt(slowdown: Int) = (intervalMs shl slowdown).toDouble()
    }

    private inner class Lane {
        val all = Bucket(BURST, INTERVAL_MS, nowMs())
        val background = Bucket(BACKGROUND_BURST, BACKGROUND_INTERVAL_MS, nowMs())
        val waiters = PriorityQueue(compareBy<Waiter>({ it.priority }, { it.order }))
        var timer: Job? = null
        /** Doubles the interval with every step. */
        var slowdown = 0
        var refusedAtMs = 0L
        var pausedUntilMs: Long? = null

        fun take(priority: RelayPriority) {
            all.take()
            if (priority == RelayPriority.BACKGROUND) background.take()
        }

        fun giveBack(priority: RelayPriority) {
            all.giveBack()
            if (priority == RelayPriority.BACKGROUND) background.giveBack()
        }
    }

    private val lanes = mutableMapOf<String, Lane>()
    private var nextOrder = 0L

    /**
     * Returns true when it is our turn to publish one event to [relayUrl], and false if that took
     * longer than [maxWaitMs] or the relay is gone. Whoever does not use their turn gives it back
     * with [giveBack].
     */
    suspend fun awaitTurn(relayUrl: String, priority: RelayPriority, maxWaitMs: Long? = null): Boolean {
        val waiter: Waiter
        synchronized(lanes) {
            val lane = lane(relayUrl)
            waiter = Waiter(priority, nextOrder++)
            lane.waiters += waiter
            serve(lane)
        }
        try {
            if (maxWaitMs == null) return waiter.turn.await()
            withTimeoutOrNull(maxWaitMs) { waiter.turn.await() }
            // The turn may have come at the very last moment.
            return !waiter.turn.complete(false) && waiter.turn.await()
        } finally {
            synchronized(lanes) { lanes[relayUrl]?.waiters?.remove(waiter) }
        }
    }

    /** Leaves a turn to the next one, when the event had become pointless meanwhile. */
    fun giveBack(relayUrl: String, priority: RelayPriority) = synchronized(lanes) {
        val lane = lanes[relayUrl] ?: return
        lane.giveBack(priority)
        serve(lane)
    }

    /** The relay has refused an event for being too fast. */
    fun onRateLimited(relayUrl: String) = synchronized(lanes) {
        val lane = lane(relayUrl)
        val now = nowMs()
        // Everything that was on its way gets the same answer, which counts once.
        if (lane.pausedUntilMs?.let { now < it } == true) return
        recover(lane, now)
        lane.pausedUntilMs = now + (FIRST_PAUSE_MS shl lane.slowdown)
        lane.slowdown = minOf(lane.slowdown + 1, MAX_SLOWDOWN)
        lane.refusedAtMs = now
        serve(lane)
    }

    /** Nothing waits for a connection that is gone. The pace stays, as the relay remembers us too. */
    fun onDisconnected(relayUrl: String) = synchronized(lanes) { lanes[relayUrl]?.let(::dismiss) ?: Unit }

    fun onAllDisconnected() = synchronized(lanes) { lanes.values.forEach(::dismiss) }

    /** Nothing may remind of these relays, such as those near a place. */
    fun forget(relayUrls: Collection<String>) = synchronized(lanes) {
        relayUrls.forEach { lanes.remove(it)?.let(::dismiss) }
    }

    fun forgetAllBut(relayUrls: Collection<String>) = synchronized(lanes) { forget(lanes.keys - relayUrls.toSet()) }

    internal val rememberedRelays: Int get() = synchronized(lanes) { lanes.size }

    private fun lane(relayUrl: String): Lane {
        lanes[relayUrl]?.let { return it }
        // Relays come and go. One that is back at its full pace is as good as new.
        lanes.values.removeAll { lane ->
            lane.waiters.isEmpty() && refresh(lane) == 0L && lane.slowdown == 0 &&
                lane.all.isFull(0) && lane.background.isFull(0)
        }
        return Lane().also { lanes[relayUrl] = it }
    }

    private fun dismiss(lane: Lane) {
        lane.timer?.cancel()
        lane.timer = null
        lane.waiters.forEach { it.turn.complete(false) }
        lane.waiters.clear()
    }

    private fun recover(lane: Lane, now: Long) {
        while (lane.slowdown > 0 && now - lane.refusedAtMs >= RECOVERY_MS) {
            lane.slowdown--
            lane.refusedAtMs += RECOVERY_MS
        }
    }

    /**
     * How long until [relayUrl] takes [count] more events like this, or 0 if it does now. For a
     * sender who can put more into one event while they wait.
     */
    fun waitMs(relayUrl: String, priority: RelayPriority, count: Int = 1): Long = synchronized(lanes) {
        val lane = lanes[relayUrl] ?: return 0
        val pausedMs = refresh(lane)
        if (pausedMs > 0) pausedMs else waitMs(lane, priority, count + lane.waiters.count { it.priority <= priority })
    }

    private fun waitMs(lane: Lane, priority: RelayPriority, count: Int): Long = when (priority) {
        RelayPriority.MESSAGE -> lane.all.waitMs(lane.slowdown, reserve = 0.0, count)
        RelayPriority.RECEIPT -> lane.all.waitMs(lane.slowdown, reserve = 0.2, count)
        RelayPriority.BACKGROUND -> maxOf(
            lane.all.waitMs(lane.slowdown, reserve = 0.5, count),
            lane.background.waitMs(lane.slowdown, reserve = 0.0, count)
        )
    }

    /** Brings [lane] up to date and returns for how long it is still paused. */
    private fun refresh(lane: Lane): Long {
        val now = nowMs()
        lane.pausedUntilMs?.let { until ->
            if (now < until) return until - now
            // Whatever was saved up before the pause is not worth another refusal.
            lane.pausedUntilMs = null
            lane.all.empty(until)
            lane.background.empty(until)
        }
        recover(lane, now)
        lane.all.refill(now, lane.slowdown)
        lane.background.refill(now, lane.slowdown)
        return 0
    }

    private fun serve(lane: Lane) {
        lane.timer?.cancel()
        lane.timer = null
        val pausedMs = refresh(lane)
        if (pausedMs > 0) return serveIn(lane, pausedMs)
        while (true) {
            // Whoever is next needs the least room, so when they have to wait, so do all behind them.
            val next = lane.waiters.peek() ?: return
            val waitMs = waitMs(lane, next.priority, count = 1)
            if (waitMs > 0) return serveIn(lane, waitMs)
            lane.waiters.poll()
            lane.take(next.priority)
            // Counted first, as whoever waits may go on at once and come back for more.
            if (!next.turn.complete(true)) lane.giveBack(next.priority)
        }
    }

    private fun serveIn(lane: Lane, waitMs: Long) {
        if (lane.waiters.isEmpty()) return
        lane.timer = scope.launch {
            delay(waitMs)
            synchronized(lanes) { serve(lane) }
        }
    }

    internal companion object {
        const val BURST = 30
        const val INTERVAL_MS = 1_000L
        const val BACKGROUND_BURST = 10
        const val BACKGROUND_INTERVAL_MS = 3_000L
        const val FIRST_PAUSE_MS = 15_000L
        /** Sixteen times slower, and a pause of four minutes. */
        const val MAX_SLOWDOWN = 4
        /** Without a refusal for this long, the pace goes up a step. */
        const val RECOVERY_MS = 5 * 60_000L

        /** NIP-01 has a prefix for it in `OK`. Notices are free text. */
        fun isRateLimit(message: String?): Boolean = message != null && RATE_LIMIT.containsMatchIn(message)

        private val RATE_LIMIT = Regex("""\brate[-_ ]?limit""", RegexOption.IGNORE_CASE)
    }
}
