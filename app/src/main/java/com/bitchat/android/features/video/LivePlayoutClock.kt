package com.bitchat.android.features.video

/**
 * Decides when each moment of a stream is shown and heard.
 *
 * A unit stamped `ptsMs` by the sender is due at `base + ptsMs + delayMs` on the viewer's own
 * monotonic clock. `base` follows the fastest recent trip from sender to viewer, so the delay
 * is measured from the best the path can do and slow packets still have [delayMs] to arrive
 * (or be rebuilt from parity) before their turn. Pictures and sound use the same clock, which
 * is what keeps them together.
 *
 * `base` is the smallest `arrival - ptsMs` seen in the current and the previous window, so it
 * follows a path that got slower for good, and a sender clock that drifts, within two windows.
 *
 * Written from the packet thread, read from the decoder and audio threads.
 */
class LivePlayoutClock(
    delayMs: Long = DEFAULT_DELAY_MS,
    private val windowMs: Long = 4_000L
) {
    companion object {
        /** Used until the stream announces its repair window. */
        const val DEFAULT_DELAY_MS = 900L

        /** Added to the repair window: time for the last parity packet to travel and be used. */
        const val MARGIN_MS = 250L
    }

    @Volatile var delayMs: Long = delayMs

    private var windowStartMs = Long.MIN_VALUE
    private var currentMin = Long.MAX_VALUE
    private var previousMin = Long.MAX_VALUE
    @Volatile private var base = Long.MAX_VALUE

    /** A unit stamped [ptsMs] began arriving at [arrivalMs]. */
    @Synchronized
    fun observe(ptsMs: Long, arrivalMs: Long) {
        if (windowStartMs == Long.MIN_VALUE) windowStartMs = arrivalMs
        if (arrivalMs - windowStartMs >= windowMs) {
            // A long silence leaves nothing worth keeping from before it.
            previousMin = if (arrivalMs - windowStartMs >= 2 * windowMs) Long.MAX_VALUE else currentMin
            currentMin = Long.MAX_VALUE
            windowStartMs = arrivalMs
        }
        val offset = arrivalMs - ptsMs
        if (offset < currentMin) currentMin = offset
        base = minOf(currentMin, previousMin)
    }

    /** When [ptsMs] is due, on the clock [observe] was fed with; null before the first unit. */
    fun dueMs(ptsMs: Long): Long? {
        val origin = base
        return if (origin == Long.MAX_VALUE) null else origin + ptsMs + delayMs
    }

    /** The stream time that is due at [nowMs]; null before the first unit. */
    fun ptsDueAt(nowMs: Long): Long? {
        val origin = base
        return if (origin == Long.MAX_VALUE) null else nowMs - origin - delayMs
    }
}

/**
 * Viewer's estimate of how long packets wait in queues on their way, for the report it sends
 * to the streamer. Clocks of two phones differ by an unknown amount, so only the change counts:
 * the delay is how much later packets arrive now than the fastest ones did.
 */
class LiveQueueDelayEstimator(
    private val windowMs: Long = 30_000L,
    /** How far back a report looks: long enough to span a Bluetooth burst, short enough to be current. */
    private val recentMs: Long = 300L
) {
    private var windowStartMs = Long.MIN_VALUE
    private var currentMin = Long.MAX_VALUE
    private var previousMin = Long.MAX_VALUE
    /** `[arrivalMs, trip]` of the packets of the last [recentMs], oldest first. */
    private val recent = ArrayDeque<LongArray>()
    private var fresh = false

    /** A packet stamped [sentMs] on the sender's clock arrived at [arrivalMs] on this one. */
    fun onPacket(sentMs: Long, arrivalMs: Long) {
        if (windowStartMs == Long.MIN_VALUE) windowStartMs = arrivalMs
        if (arrivalMs - windowStartMs >= windowMs) {
            previousMin = if (arrivalMs - windowStartMs >= 2 * windowMs) Long.MAX_VALUE else currentMin
            currentMin = Long.MAX_VALUE
            windowStartMs = arrivalMs
        }
        val trip = arrivalMs - sentMs
        if (trip < currentMin) currentMin = trip
        while (recent.isNotEmpty() && (arrivalMs - recent.first()[0] > recentMs || recent.size >= MAX_RECENT)) {
            recent.removeFirst()
        }
        recent.addLast(longArrayOf(arrivalMs, trip))
        fresh = true
    }

    /** What [takeDelayMs] would return, without starting a new interval. */
    fun peekDelayMs(): Int? {
        if (!fresh) return null
        val fastest = recent.minOf { it[1] }
        return (fastest - minOf(currentMin, previousMin)).coerceIn(0L, 0xFFFFL).toInt()
    }

    /**
     * Queue delay now, in ms: the fastest of the latest packets against the fastest seen
     * lately. The fastest one is used because a standing queue delays every packet, while a
     * single slow packet says little; the latest ones, because a queue that is growing is
     * already longer than it was a second ago. Null when no packet arrived since the last call.
     */
    fun takeDelayMs(): Int? = peekDelayMs().also { fresh = false }

    private companion object {
        const val MAX_RECENT = 256
    }
}
