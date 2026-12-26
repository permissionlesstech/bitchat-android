package com.bitchat.android.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the packets that come in and go out, in total and over the last minutes, for each device
 * and peer. It always counts, but works out rates only while [isSheetVisible].
 */
internal class DebugTrafficStats(private val isSheetVisible: StateFlow<Boolean>) {
    // Packet relay statistics
    private val _relayStats = MutableStateFlow(PacketRelayStats())
    val relayStats: StateFlow<PacketRelayStats> = _relayStats.asStateFlow()

    /**
     * Zero-allocation per-second circular ring buffer for rolling packet-rate windows.
     * Recording costs a single synchronized array increment with zero boxing or queue allocations,
     * keeping rolling 1m/15m counters accurate even while the debug sheet is closed.
     */
    private class RollingSecondCounter(private val windowSeconds: Int) {
        private val epochs = LongArray(windowSeconds) { Long.MIN_VALUE }
        private val counts = IntArray(windowSeconds)

        @Synchronized
        fun record(nowSec: Long) {
            val idx = Math.floorMod(nowSec, windowSeconds.toLong()).toInt()
            if (epochs[idx] != nowSec) {
                epochs[idx] = nowSec
                counts[idx] = 1
            } else {
                counts[idx]++
            }
        }

        @Synchronized
        fun sumLast(nowSec: Long, seconds: Int): Int {
            val clamped = minOf(seconds, windowSeconds)
            val cutoff = nowSec - clamped + 1
            var total = 0
            for (i in 0 until windowSeconds) {
                val ep = epochs[i]
                if (ep >= cutoff && ep <= nowSec) {
                    total += counts[i]
                }
            }
            return total
        }

        @Synchronized
        fun hasRecent(nowSec: Long): Boolean = sumLast(nowSec, windowSeconds) > 0
    }

    // Rolling window ring buffers (15m global; 60s per-device/per-peer)
    private val relayWindow = RollingSecondCounter(15 * 60)
    private val incomingWindow = RollingSecondCounter(15 * 60)
    private val outgoingWindow = RollingSecondCounter(15 * 60)
    private val perDeviceIncomingWindows = ConcurrentHashMap<String, RollingSecondCounter>()
    private val perDeviceOutgoingWindows = ConcurrentHashMap<String, RollingSecondCounter>()
    private val perPeerIncomingWindows = ConcurrentHashMap<String, RollingSecondCounter>()
    private val perPeerOutgoingWindows = ConcurrentHashMap<String, RollingSecondCounter>()

    // Per-minute counts per key
    private val _perDeviceIncomingLastMinute: MutableStateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())
    val perDeviceIncomingLastMinute: StateFlow<Map<String, Int>> = _perDeviceIncomingLastMinute.asStateFlow()
    private val _perDeviceOutgoingLastMinute: MutableStateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())
    val perDeviceOutgoingLastMinute: StateFlow<Map<String, Int>> = _perDeviceOutgoingLastMinute.asStateFlow()
    private val _perPeerIncomingLastMinute: MutableStateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())
    val perPeerIncomingLastMinute: StateFlow<Map<String, Int>> = _perPeerIncomingLastMinute.asStateFlow()
    private val _perPeerOutgoingLastMinute: MutableStateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())
    val perPeerOutgoingLastMinute: StateFlow<Map<String, Int>> = _perPeerOutgoingLastMinute.asStateFlow()

    // Totals per key (since app start) — thread-safe atomics, snapshotted only while debug sheet is visible
    private val totalIncomingCountAtomic = AtomicLong(0L)
    private val totalOutgoingCountAtomic = AtomicLong(0L)
    private val deviceIncomingTotalsMap = ConcurrentHashMap<String, AtomicLong>()
    private val deviceOutgoingTotalsMap = ConcurrentHashMap<String, AtomicLong>()
    private val peerIncomingTotalsMap = ConcurrentHashMap<String, AtomicLong>()
    private val peerOutgoingTotalsMap = ConcurrentHashMap<String, AtomicLong>()
    private val _perDeviceIncomingTotalsFlow: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap())
    val perDeviceIncomingTotal: StateFlow<Map<String, Long>> = _perDeviceIncomingTotalsFlow.asStateFlow()
    private val _perDeviceOutgoingTotalsFlow: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap())
    val perDeviceOutgoingTotal: StateFlow<Map<String, Long>> = _perDeviceOutgoingTotalsFlow.asStateFlow()
    private val _perPeerIncomingTotalsFlow: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap())
    val perPeerIncomingTotal: StateFlow<Map<String, Long>> = _perPeerIncomingTotalsFlow.asStateFlow()
    private val _perPeerOutgoingTotalsFlow: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap())
    val perPeerOutgoingTotal: StateFlow<Map<String, Long>> = _perPeerOutgoingTotalsFlow.asStateFlow()

    private fun publishTotalsSnapshots() {
        _perDeviceIncomingTotalsFlow.value = deviceIncomingTotalsMap.entries.associate { it.key to it.value.get() }
        _perDeviceOutgoingTotalsFlow.value = deviceOutgoingTotalsMap.entries.associate { it.key to it.value.get() }
        _perPeerIncomingTotalsFlow.value = peerIncomingTotalsMap.entries.associate { it.key to it.value.get() }
        _perPeerOutgoingTotalsFlow.value = peerOutgoingTotalsMap.entries.associate { it.key to it.value.get() }
    }

    /**
     * Recompute rates and totals now. Packets publish them as they arrive, so without this the
     * last rate would stay on screen after traffic stops.
     */
    fun refresh() {
        publishTotalsSnapshots()
        updateRelayStatsFromTimestamps()
    }

    private fun updateRelayStatsFromTimestamps() {
        if (!isSheetVisible.value) return
        val nowSec = System.currentTimeMillis() / 1_000L

        fun snapshotAndPrune(
            map: ConcurrentHashMap<String, RollingSecondCounter>,
            windowSec: Int
        ): Map<String, Int> {
            val result = mutableMapOf<String, Int>()
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                val (key, counter) = iterator.next()
                val count = counter.sumLast(nowSec, windowSec)
                if (count > 0) {
                    result[key] = count
                } else if (!counter.hasRecent(nowSec)) {
                    iterator.remove()
                }
            }
            return result
        }

        _perDeviceIncomingLastMinute.value = snapshotAndPrune(perDeviceIncomingWindows, 60)
        _perDeviceOutgoingLastMinute.value = snapshotAndPrune(perDeviceOutgoingWindows, 60)
        _perPeerIncomingLastMinute.value = snapshotAndPrune(perPeerIncomingWindows, 60)
        _perPeerOutgoingLastMinute.value = snapshotAndPrune(perPeerOutgoingWindows, 60)
        val last1s = relayWindow.sumLast(nowSec, 1)
        val last10s = relayWindow.sumLast(nowSec, 10)
        val last1m = relayWindow.sumLast(nowSec, 60)
        val last15m = relayWindow.sumLast(nowSec, 15 * 60)
        // And incoming/outgoing counters
        val last1sIncoming = incomingWindow.sumLast(nowSec, 1)
        val last1sOutgoing = outgoingWindow.sumLast(nowSec, 1)
        val last10sIncoming = incomingWindow.sumLast(nowSec, 10)
        val last10sOutgoing = outgoingWindow.sumLast(nowSec, 10)
        val last1mIncoming = incomingWindow.sumLast(nowSec, 60)
        val last1mOutgoing = outgoingWindow.sumLast(nowSec, 60)
        val last15mIncoming = incomingWindow.sumLast(nowSec, 15 * 60)
        val last15mOutgoing = outgoingWindow.sumLast(nowSec, 15 * 60)
        val totalIncoming = totalIncomingCountAtomic.get()
        val totalOutgoing = totalOutgoingCountAtomic.get()
        _relayStats.value = PacketRelayStats(
            totalRelaysCount = totalIncoming + totalOutgoing,
            lastSecondRelays = last1s,
            last10SecondRelays = last10s,
            lastMinuteRelays = last1m,
            last15MinuteRelays = last15m,
            lastResetTime = _relayStats.value.lastResetTime,
            lastSecondIncoming = last1sIncoming,
            lastSecondOutgoing = last1sOutgoing,
            last10SecondIncoming = last10sIncoming,
            last10SecondOutgoing = last10sOutgoing,
            lastMinuteIncoming = last1mIncoming,
            lastMinuteOutgoing = last1mOutgoing,
            last15MinuteIncoming = last15mIncoming,
            last15MinuteOutgoing = last15mOutgoing,
            totalIncomingCount = totalIncoming,
            totalOutgoingCount = totalOutgoing
        )
    }

    fun countIncoming(fromPeerID: String, fromDeviceAddress: String?) {
        val nowSec = System.currentTimeMillis() / 1_000L
        totalIncomingCountAtomic.incrementAndGet()
        incomingWindow.record(nowSec)
        fromDeviceAddress?.let {
            deviceIncomingTotalsMap.computeIfAbsent(it) { AtomicLong(0L) }.incrementAndGet()
            perDeviceIncomingWindows.computeIfAbsent(it) { RollingSecondCounter(60) }.record(nowSec)
        }
        peerIncomingTotalsMap.computeIfAbsent(fromPeerID) { AtomicLong(0L) }.incrementAndGet()
        perPeerIncomingWindows.computeIfAbsent(fromPeerID) { RollingSecondCounter(60) }.record(nowSec)
    }

    /** Shows what [countIncoming] added. [isDeviceKnown] tells whether it had a device to add to. */
    fun publishIncoming(isDeviceKnown: Boolean) {
        if (isDeviceKnown) {
            _perDeviceIncomingTotalsFlow.value = deviceIncomingTotalsMap.entries.associate { e -> e.key to e.value.get() }
        }
        _perPeerIncomingTotalsFlow.value = peerIncomingTotalsMap.entries.associate { e -> e.key to e.value.get() }
        updateRelayStatsFromTimestamps()
    }

    fun countOutgoing(toPeerKey: String?, toDeviceAddress: String?) {
        val nowSec = System.currentTimeMillis() / 1_000L
        totalOutgoingCountAtomic.incrementAndGet()
        outgoingWindow.record(nowSec)
        toDeviceAddress?.let {
            deviceOutgoingTotalsMap.computeIfAbsent(it) { AtomicLong(0L) }.incrementAndGet()
            perDeviceOutgoingWindows.computeIfAbsent(it) { RollingSecondCounter(60) }.record(nowSec)
        }
        toPeerKey?.let {
            peerOutgoingTotalsMap.computeIfAbsent(it) { AtomicLong(0L) }.incrementAndGet()
            perPeerOutgoingWindows.computeIfAbsent(it) { RollingSecondCounter(60) }.record(nowSec)
        }
    }

    /** Shows what [countOutgoing] added, for what it had to add to. */
    fun publishOutgoing(isDeviceKnown: Boolean, isPeerKnown: Boolean) {
        if (isDeviceKnown) {
            _perDeviceOutgoingTotalsFlow.value = deviceOutgoingTotalsMap.entries.associate { e -> e.key to e.value.get() }
        }
        if (isPeerKnown) {
            _perPeerOutgoingTotalsFlow.value = peerOutgoingTotalsMap.entries.associate { e -> e.key to e.value.get() }
        }
        updateRelayStatsFromTimestamps()
    }
}
