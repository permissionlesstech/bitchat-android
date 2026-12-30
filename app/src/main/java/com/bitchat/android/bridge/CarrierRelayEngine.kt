package com.bitchat.android.bridge

import com.bitchat.android.nostr.protocol.NostrEvent
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel

/**
 * Insertion-ordered bounded ID set that evicts the oldest entry past [capacity].
 * Callers serialize access on their engine dispatcher/lock.
 */
internal class BoundedIdSet(private val capacity: Int) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val entries = LinkedHashSet<String>()

    /** Inserts [id]. Returns false if already present. */
    fun add(id: String): Boolean {
        if (!entries.add(id)) return false
        while (entries.size > capacity) {
            entries.remove(entries.first())
        }
        return true
    }

    fun contains(id: String): Boolean = id in entries

    fun clear() = entries.clear()

    val size: Int get() = entries.size
}

/**
 * Per-key sliding-window rate limiter with a hard cap on distinct keys so rotating spoofed
 * depositor peer IDs or throwaway pubkeys cannot grow memory without bound.
 */
internal class BoundedRateTracker(
    private val maxEventsPerWindow: Int,
    private val windowMs: Long = 60_000L,
    private val maxTrackedKeys: Int = 512
) {
    private val eventsByKey = LinkedHashMap<String, ArrayDeque<Long>>()

    fun allow(key: String, nowMs: Long): Boolean {
        val cutoff = nowMs - windowMs
        val times = eventsByKey[key]
        if (times != null) {
            while (times.isNotEmpty() && times.first() < cutoff) {
                times.removeFirst()
            }
            if (times.size >= maxEventsPerWindow) {
                if (times.isEmpty()) eventsByKey.remove(key)
                return false
            }
            // Refresh insertion order on active key.
            eventsByKey.remove(key)
            times.addLast(nowMs)
            eventsByKey[key] = times
            return true
        }

        if (eventsByKey.size >= maxTrackedKeys) {
            pruneInactive(cutoff)
            while (eventsByKey.size >= maxTrackedKeys) {
                eventsByKey.remove(eventsByKey.keys.first())
            }
        }
        eventsByKey[key] = ArrayDeque<Long>().apply { addLast(nowMs) }
        return true
    }

    private fun pruneInactive(cutoff: Long) {
        val iter = eventsByKey.entries.iterator()
        while (iter.hasNext()) {
            val times = iter.next().value
            while (times.isNotEmpty() && times.first() < cutoff) {
                times.removeFirst()
            }
            if (times.isEmpty()) iter.remove()
        }
    }

    fun clear() = eventsByKey.clear()

    internal val trackedKeyCount: Int get() = eventsByKey.size
}

/**
 * Token bucket bounding expensive Schnorr signature verifications before signer identity is
 * trusted. Independent of accepted-event counters so forged packets never poison dedup state.
 */
internal class TokenBucketLimiter(
    private val capacityPerMinute: Int
) {
    private var tokens: Double = capacityPerMinute.toDouble()
    private var lastRefillMs: Long? = null

    fun allow(nowMs: Long): Boolean {
        val previous = lastRefillMs
        if (previous != null) {
            val elapsedMs = (nowMs - previous).coerceAtLeast(0L)
            val refill = elapsedMs.toDouble() * capacityPerMinute.toDouble() / 60_000.0
            tokens = minOf(capacityPerMinute.toDouble(), tokens + refill)
        }
        lastRefillMs = nowMs
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }

    fun reset() {
        tokens = capacityPerMinute.toDouble()
        lastRefillMs = null
    }
}

/**
 * Tracks a single logical relay subscription while assigning a fresh monotonic wire ID on every
 * replacement. Out-of-order asynchronous `CLOSE` frames can only affect retired generations.
 */
internal class RelaySubscriptionSlot(private val idPrefix: String) {
    private var generation = 0L
    private var activeId: String? = null

    val isOpen: Boolean get() = activeId != null

    fun replace(close: (String) -> Unit, open: (String) -> Unit): String {
        activeId?.let(close)
        val replacement = "$idPrefix-${++generation}"
        activeId = replacement
        try {
            open(replacement)
        } catch (t: Throwable) {
            activeId = null
            throw t
        }
        return replacement
    }

    fun close(close: (String) -> Unit) {
        val id = activeId ?: return
        activeId = null
        close(id)
    }
}

/**
 * Shared loop-prevention, uplink-queueing, and rate-limited downlink-drain engine used by both
 * [GatewayEngine] and [BridgeEngine].
 *
 * Enforces the three cross-platform loop-prevention invariants:
 * 1. Events learned from a `FROM_*` mesh broadcast (`meshBroadcastEventIds`) are never
 *    re-published to relays, re-uplinked, or re-broadcast onto the mesh.
 * 2. Events this device published or uplinked (`publishedEventIds`) are never re-published or
 *    downlink-rebroadcast (no self-echo doubling BLE airtime).
 * 3. Each genuine inbound relay event is rebroadcast at most once (`rebroadcastEventIds`), marked
 *    only AFTER the broadcast is actually emitted so queue-overflow evictions remain retryable.
 */
internal class CarrierRelayEngine(
    private val config: Config,
    private val nowMs: () -> Long,
    private val scheduleTimer: (delayMs: Long, action: () -> Unit) -> Unit,
    private val jitterDelayMs: () -> Long = { 0L },
    private val isUplinkFresh: ((NostrEvent, Long) -> Boolean)? = null,
    private val isDownlinkFresh: ((NostrEvent, Long) -> Boolean)? = null
) {
    data class Config(
        val maxQueuedUplinks: Int = 20,
        val maxQueuedUplinksPerDepositor: Int = 5,
        val uplinkEventsPerMinutePerDepositor: Int = 10,
        val downlinkEventsPerMinute: Int = 30,
        val maxPendingDownlinks: Int = 30,
        val maxEventAgeMs: Long = 15L * 60 * 1000,
        val maxTrackedEventIds: Int = 512,
        val signatureAttemptsPerMinute: Int = 720
    )

    data class QueuedUplink(
        val depositor: String,
        val scope: String,
        val event: NostrEvent
    )

    data class PendingDownlink(
        val scope: String,
        val event: NostrEvent,
        val allowPublishedEvent: Boolean = false,
        val liveLocationToken: Long? = null
    )

    val meshBroadcastEventIds = BoundedIdSet(config.maxTrackedEventIds)
    val publishedEventIds = BoundedIdSet(config.maxTrackedEventIds)
    val rebroadcastEventIds = BoundedIdSet(config.maxTrackedEventIds)
    val relayedDirectedEventIds = BoundedIdSet(config.maxTrackedEventIds)

    private val uplinkRate = BoundedRateTracker(
        maxEventsPerWindow = config.uplinkEventsPerMinutePerDepositor,
        maxTrackedKeys = config.maxTrackedEventIds
    )
    private val signatureRate = TokenBucketLimiter(config.signatureAttemptsPerMinute)

    private val _queuedUplinks = mutableListOf<QueuedUplink>()
    val queuedUplinks: List<QueuedUplink> get() = _queuedUplinks

    private val _pendingDownlinks = mutableListOf<PendingDownlink>()
    val pendingDownlinks: List<PendingDownlink> get() = _pendingDownlinks

    private val downlinkSendTimes = ArrayDeque<Long>()
    private var downlinkDrainScheduled = false
    private var downlinkDrainGeneration = 0L

    fun isFresh(event: NostrEvent): Boolean {
        val eventMs = event.createdAt.toLong() * 1000L
        return abs(nowMs() - eventMs) <= config.maxEventAgeMs
    }

    fun isFreshForUplink(event: NostrEvent): Boolean =
        isUplinkFresh?.invoke(event, nowMs()) ?: isFresh(event)

    fun isFreshForDownlink(event: NostrEvent): Boolean =
        isDownlinkFresh?.invoke(event, nowMs()) ?: isFresh(event)

    fun isAlreadyHandledForUplink(eventId: String): Boolean =
        meshBroadcastEventIds.contains(eventId) ||
            publishedEventIds.contains(eventId) ||
            _queuedUplinks.any { it.event.id == eventId }

    fun isAlreadyHandledForDownlink(
        eventId: String,
        allowPublishedEvent: Boolean = false
    ): Boolean =
        meshBroadcastEventIds.contains(eventId) ||
            (!allowPublishedEvent && publishedEventIds.contains(eventId)) ||
            rebroadcastEventIds.contains(eventId) ||
            _pendingDownlinks.any { it.event.id == eventId }

    fun allowUplinkDeposit(depositor: String): Boolean = uplinkRate.allow(depositor, nowMs())

    fun allowSignatureAttempt(): Boolean = signatureRate.allow(nowMs())

    fun enqueueUplink(item: QueuedUplink): Boolean {
        val fromDepositor = _queuedUplinks.count { it.depositor == item.depositor }
        if (fromDepositor >= config.maxQueuedUplinksPerDepositor) return false
        while (_queuedUplinks.size >= config.maxQueuedUplinks) {
            _queuedUplinks.removeAt(0)
        }
        _queuedUplinks.add(item)
        return true
    }

    fun drainQueuedUplinks(publish: (QueuedUplink) -> Boolean) {
        if (_queuedUplinks.isEmpty()) return
        val snapshot = _queuedUplinks.toList()
        _queuedUplinks.clear()
        for (item in snapshot) {
            if (publishedEventIds.contains(item.event.id) ||
                meshBroadcastEventIds.contains(item.event.id) ||
                !isFreshForUplink(item.event)
            ) {
                continue
            }
            if (!publish(item)) {
                enqueueUplink(item)
            }
        }
    }

    fun enqueueDownlink(
        scope: String,
        event: NostrEvent,
        useJitter: Boolean,
        allowPublishedEvent: Boolean = false,
        liveLocationToken: Long? = null,
        shouldSuppressAtSend: (PendingDownlink) -> Boolean = { false },
        emitBroadcast: (PendingDownlink) -> Boolean
    ) {
        if (isAlreadyHandledForDownlink(event.id, allowPublishedEvent = allowPublishedEvent)) return
        _pendingDownlinks.add(
            PendingDownlink(
                scope = scope,
                event = event,
                allowPublishedEvent = allowPublishedEvent,
                liveLocationToken = liveLocationToken
            )
        )
        while (_pendingDownlinks.size > config.maxPendingDownlinks) {
            // Drop-oldest: fresher chat is worth more. Dropped items are NOT in
            // rebroadcastEventIds, so a later relay redelivery stays retryable.
            _pendingDownlinks.removeAt(0)
        }
        if (useJitter) {
            scheduleDownlinkDrainIfNeeded(useJitter = true, shouldSuppressAtSend, emitBroadcast)
        } else {
            drainPendingDownlinks(shouldSuppressAtSend, emitBroadcast)
        }
    }

    fun removePendingDownlinks(predicate: (PendingDownlink) -> Boolean) {
        _pendingDownlinks.removeAll(predicate)
    }

    fun drainPendingDownlinks(
        shouldSuppressAtSend: (PendingDownlink) -> Boolean = { false },
        emitBroadcast: (PendingDownlink) -> Boolean
    ) {
        val now = nowMs()
        val cutoff = now - 60_000L
        while (downlinkSendTimes.isNotEmpty() && downlinkSendTimes.first() < cutoff) {
            downlinkSendTimes.removeFirst()
        }
        while (_pendingDownlinks.isNotEmpty() &&
            downlinkSendTimes.size < config.downlinkEventsPerMinute
        ) {
            val item = _pendingDownlinks.removeAt(0)
            if (!isFreshForDownlink(item.event)) continue
            if (meshBroadcastEventIds.contains(item.event.id) ||
                (!item.allowPublishedEvent && publishedEventIds.contains(item.event.id)) ||
                rebroadcastEventIds.contains(item.event.id)
            ) {
                continue
            }
            if (shouldSuppressAtSend(item)) continue
            if (emitBroadcast(item)) {
                rebroadcastEventIds.add(item.event.id)
                downlinkSendTimes.addLast(nowMs())
            }
        }
        scheduleDownlinkDrainIfNeeded(useJitter = false, shouldSuppressAtSend, emitBroadcast)
    }

    private fun scheduleDownlinkDrainIfNeeded(
        useJitter: Boolean,
        shouldSuppressAtSend: (PendingDownlink) -> Boolean,
        emitBroadcast: (PendingDownlink) -> Boolean
    ) {
        if (_pendingDownlinks.isEmpty() || downlinkDrainScheduled) return
        val delayMs = if (useJitter) {
            jitterDelayMs().coerceAtLeast(1L)
        } else {
            val oldest = downlinkSendTimes.firstOrNull() ?: nowMs()
            (60_000L - (nowMs() - oldest)).coerceAtLeast(50L)
        }
        downlinkDrainScheduled = true
        val gen = ++downlinkDrainGeneration
        scheduleTimer(delayMs) {
            if (gen != downlinkDrainGeneration) return@scheduleTimer
            downlinkDrainScheduled = false
            drainPendingDownlinks(shouldSuppressAtSend, emitBroadcast)
        }
    }

    fun clearPendingDownlinks() {
        _pendingDownlinks.clear()
        downlinkDrainScheduled = false
        downlinkDrainGeneration++
    }

    fun clearQueuesAndRateState() {
        _queuedUplinks.clear()
        clearPendingDownlinks()
        uplinkRate.clear()
    }

    fun resetAll() {
        clearQueuesAndRateState()
        meshBroadcastEventIds.clear()
        publishedEventIds.clear()
        rebroadcastEventIds.clear()
        relayedDirectedEventIds.clear()
        downlinkSendTimes.clear()
        signatureRate.reset()
    }
}

/**
 * Bounded, byte-accounted FIFO admission queue for inbound `NOSTR_CARRIER` packets.
 *
 * Ensures sustained carrier floods cannot grow pending payloads beyond [maxPackets] or
 * [maxBytes] even when carriers arrive faster than the serial bridge runtime drains them.
 */
internal class BoundedCarrierQueue<T>(
    private val maxPackets: Int = 64,
    private val maxBytes: Int = 256 * 1024,
    private val onDrop: ((T) -> Unit)? = null
) {
    init {
        require(maxPackets > 0) { "maxPackets must be positive" }
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    private data class Entry<T>(val item: T, val bytes: Int)

    private val channel = Channel<Entry<T>>(capacity = maxPackets)
    private val pendingBytes = AtomicInteger(0)

    val currentPendingBytes: Int
        get() = pendingBytes.get()

    fun tryEnqueue(item: T, payloadBytes: Int): Boolean {
        val bytes = payloadBytes.coerceAtLeast(1)
        if (!tryReserveBytes(bytes)) return false
        val sent = channel.trySend(Entry(item, bytes)).isSuccess
        if (!sent) {
            pendingBytes.addAndGet(-bytes)
            return false
        }
        return true
    }

    suspend fun receive(): T {
        val entry = channel.receive()
        pendingBytes.addAndGet(-entry.bytes)
        return entry.item
    }

    fun clear() {
        while (true) {
            val dropped = channel.tryReceive().getOrNull() ?: break
            pendingBytes.addAndGet(-dropped.bytes)
            onDrop?.invoke(dropped.item)
        }
    }

    private fun tryReserveBytes(bytes: Int): Boolean {
        while (true) {
            val current = pendingBytes.get()
            if (current + bytes > maxBytes) return false
            if (pendingBytes.compareAndSet(current, current + bytes)) return true
        }
    }
}
