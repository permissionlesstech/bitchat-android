package com.bitchat.android.features.video

import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Sends one live stream on its own thread: packs the encoded units, paces the packets, and fits
 * the bitrate, the frame rate and the parity to what the link and the viewers' reports allow.
 *
 * The pacer never sends faster than the controller's packet rate, so the queue in front
 * of it is ours to observe; the queues behind it, deep in the Bluetooth stack, are not,
 * and for those the controller relies on what viewers report.
 */
internal class LiveVideoSender(
    private val sink: LiveVideoTarget,
    private val packets: VideoStreamPacketizer,
    private val quality: LiveVideoQuality,
    private val audioEnabled: Boolean,
    /** When the stream began, as `System.nanoTime()`. */
    private val startNs: Long,
    /** The encoder to steer, or null once it is released. */
    private val encoder: () -> VideoEncoder?
) {
    private companion object {
        const val TAG = "LiveVideoSender"
        const val UNIT_QUEUE_CAPACITY = 512
        const val MAX_WAITING_REPORTS = 64
        const val PACING_HEADROOM = 1.8
        const val PACING_BURST_PACKETS = 6
        const val BYTE_BURST = PACING_BURST_PACKETS * VideoBurstPacket.MAX_PACKET_BYTES.toDouble()
        const val DRAIN_TIMEOUT_MS = 8_000L
        /** Packets older than this in the pacing queue are dropped: they would arrive stale. */
        const val OUTBOUND_DEADLINE_MS = 1_200L
        const val DEFAULT_PACKET_BUDGET = 24
        /** How far viewer reports may raise the packet rate above what the transport promised. */
        const val MAX_PACKET_RATE_GAIN = 4
        const val MAX_PACKET_RATE = 400
        /** A keyframe is expensive; viewers get at most one per this long by asking. */
        const val KEYFRAME_REQUEST_INTERVAL_MS = 1_500L
        const val CONGESTION_CHECK_INTERVAL_MS = 250L
    }

    private class Report(val viewer: String, val feedback: VideoBurstPacket.Kind.Feedback)

    private class QueuedPacket(val queuedAtMs: Long, val data: ByteArray, val isControl: Boolean, val isParity: Boolean)

    private val running = AtomicBoolean(false)
    private val units = LinkedBlockingQueue<LiveMediaUnit>(UNIT_QUEUE_CAPACITY)
    private val reports = ConcurrentLinkedQueue<Report>()
    private var thread: Thread? = null
    /** Length of the finished stream; null ends it as canceled. */
    @Volatile private var endDurationMs: Long? = null

    val packetsSent = AtomicInteger()
    val bytesSent = AtomicLong()
    val congestionSkipped = AtomicInteger()
    val maxBacklog = AtomicInteger()
    val staleDropped = AtomicInteger()
    val feedbackReports = AtomicInteger()
    val keyframeRequests = AtomicInteger()
    @Volatile var controller = LiveVideoCongestionController(quality.videoBitrate)
        private set
    /** Share of the preset's frame rate that is worth encoding now. */
    @Volatile var fpsScale = 1.0
        private set

    // Sender thread only, from here on.
    private val presetBytesPerSecond = quality.totalBitrate / 8.0 * (1.0 + quality.fec.parityRatio) * PACING_HEADROOM
    private var packetsPerSecond = 0.0
    private var bytesPerSecond = 0.0
    private var byteTokens = BYTE_BURST
    private var packetTokens = PACING_BURST_PACKETS.toDouble()
    private var lastRefillNs = 0L
    private val outbound = ArrayDeque<QueuedPacket>()
    private var lastCongestionCheckMs = 0L
    /** `[time in ms, packets sent until then]` of the last few congestion checks. */
    private val sentHistory = ArrayDeque<LongArray>()
    private var awaitingKeyframe = false
    private var lastKeyframeRequestMs = Long.MIN_VALUE / 2
    private var lastKeyframeMs = Long.MIN_VALUE / 2

    fun start() {
        running.set(true)
        thread = Thread(::run, "bitchat-video-sender").also(Thread::start)
    }

    /** Queues a unit for the stream. Returns false when the queue is full. */
    fun offer(unit: LiveMediaUnit): Boolean = units.offer(unit)

    fun onFeedback(viewer: String, feedback: VideoBurstPacket.Kind.Feedback) {
        if (reports.size < MAX_WAITING_REPORTS) reports.add(Report(viewer, feedback))
    }

    /** Sends what is left, then ends the stream: with its length, or as canceled when that is null. */
    fun finish(durationMs: Long?) {
        endDurationMs = durationMs
        running.set(false)
        runCatching { thread?.join(DRAIN_TIMEOUT_MS) }
        if (thread?.isAlive == true) thread?.interrupt()
        thread = null
    }

    /** Ends the stream as canceled, without waiting for it. */
    fun abandon() = running.set(false)

    private fun nowMs(): Long = (System.nanoTime() - startNs) / 1_000_000L

    private fun run() {
        setUpPacing()
        try {
            enqueue(packets.start(), isControl = true)
            var wait = 0L
            while (running.get() || units.isNotEmpty()) {
                val unit = units.poll(wait.coerceIn(1L, 20L), TimeUnit.MILLISECONDS)
                val now = nowMs()
                takeReports(now)
                if (now - lastCongestionCheckMs >= CONGESTION_CHECK_INTERVAL_MS) {
                    lastCongestionCheckMs = now
                    adapt(now)
                }
                if (unit != null && unit.data.isNotEmpty() && admit(unit, now)) enqueue(packets.add(unit, now))
                enqueue(packets.tick(nowMs()))
                wait = drainPaced()
            }
            endStream()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "Live video sender stopped: ${error.message}")
        }
    }

    private fun setUpPacing() {
        val promised = runCatching { sink.packetBudgetPerSecond() }.getOrDefault(DEFAULT_PACKET_BUDGET).coerceAtLeast(4)
        val created = LiveVideoCongestionController(
            maxBitrate = quality.videoBitrate,
            highWater = highWater(promised.toDouble()),
            skipWater = skipWater(promised.toDouble()),
            initialPacketRate = promised,
            maxPacketRate = (promised * MAX_PACKET_RATE_GAIN).coerceAtMost(maxOf(MAX_PACKET_RATE, promised)),
            otherBitrate = if (audioEnabled) quality.audioBitrate else 0,
            parityRatio = quality.fec.parityRatio
        )
        controller = created
        setPacketRate(created.packetRate)
        lastRefillNs = System.nanoTime()
    }

    private fun highWater(rate: Double) = (rate * 6 / 10).toInt().coerceIn(6, 16)

    private fun skipWater(rate: Double) = (rate * 3 / 2).toInt().coerceIn(18, 30)

    private fun setPacketRate(rate: Double) {
        packetsPerSecond = rate
        bytesPerSecond = minOf(presetBytesPerSecond, rate * VideoBurstPacket.MAX_PACKET_BYTES)
    }

    private fun takeReports(now: Long) {
        while (true) {
            val report = reports.poll() ?: break
            feedbackReports.incrementAndGet()
            val feedback = report.feedback
            controller.onFeedback(report.viewer, feedback.queueDelayMs, feedback.received, feedback.expected, now)
            if (feedback.needsKeyframe && !controller.skipping) askForKeyframe(now)
        }
    }

    /** Asks the controller what the path can take now, and sets the stream to that. */
    private fun adapt(now: Long) {
        val linkBacklog = runCatching { sink.backlog() }.getOrDefault(0)
        val backlog = maxOf(linkBacklog, outbound.size)
        maxBacklog.accumulateAndGet(backlog, ::maxOf)
        val decision = controller.onBacklog(backlog, now, sentPacketRate(now))
        setPacketRate(decision.packetRate)
        controller.updateWatermarks(highWater(packetsPerSecond), skipWater(packetsPerSecond))
        encoder()?.setBitrate(decision.bitrate)
        fpsScale = decision.fpsScale
        packets.parityScale = decision.parityScale
        if (decision.parityScale <= 0.0) shedParityIfCongested(highWater(packetsPerSecond))
        if (decision.skipVideo) awaitingKeyframe = true
        if (decision.requestKeyframe || (awaitingKeyframe && !decision.skipVideo) || packets.needsKeyframe) {
            askForKeyframe(now)
        }
    }

    /** Packets sent over the last second, from the counts of the last few checks; -1 when unknown. */
    private fun sentPacketRate(now: Long): Double {
        sentHistory.addLast(longArrayOf(now, packetsSent.get().toLong()))
        while (sentHistory.size > 5) sentHistory.removeFirst()
        val oldest = sentHistory.first()
        return if (now - oldest[0] >= 750L) {
            (packetsSent.get() - oldest[1]) * 1_000.0 / (now - oldest[0])
        } else {
            -1.0
        }
    }

    private fun askForKeyframe(now: Long) {
        // One was just sent or asked for: a second would only cost airtime.
        if (now - lastKeyframeRequestMs < KEYFRAME_REQUEST_INTERVAL_MS ||
            now - lastKeyframeMs < KEYFRAME_REQUEST_INTERVAL_MS
        ) return
        lastKeyframeRequestMs = now
        keyframeRequests.incrementAndGet()
        encoder()?.requestKeyframe()
    }

    private fun admit(unit: LiveMediaUnit, now: Long): Boolean {
        if (unit.track != LiveVideoTrack.VIDEO) return true
        if (unit.keyframe && !controller.skipping) {
            awaitingKeyframe = false
            lastKeyframeMs = now
            return true
        }
        // While the link is far behind (and until a fresh keyframe once it drains) video is
        // dropped at the source: queued deltas would only arrive stale. Audio keeps flowing.
        if (controller.skipping || awaitingKeyframe) {
            congestionSkipped.incrementAndGet()
            return false
        }
        // A queue that is filling up loses the pictures nothing depends on first.
        if (unit.discardable && outbound.size >= highWater(packetsPerSecond)) {
            congestionSkipped.incrementAndGet()
            return false
        }
        return true
    }

    private fun enqueue(queued: List<ByteArray>, isControl: Boolean = false) {
        val now = nowMs()
        queued.forEach { bytes ->
            val isParity = !isControl && VideoBurstPacket.priorityOf(bytes) == VideoBurstPacket.PRIORITY_PARITY
            outbound.addLast(QueuedPacket(now, bytes, isControl, isParity))
        }
    }

    /** Under queue pressure, shed queued parity first so source shards never expire. */
    private fun shedParityIfCongested(highWater: Int) {
        if (outbound.size < highWater) return
        val iter = outbound.iterator()
        while (iter.hasNext() && outbound.size >= highWater) {
            if (iter.next().isParity) {
                iter.remove()
                staleDropped.incrementAndGet()
            }
        }
    }

    /** Sends what the token buckets allow; returns ms until the next send is possible. */
    private fun drainPaced(): Long {
        while (outbound.isNotEmpty()) {
            val item = outbound.first()
            // Always drop stale media packets past deadline (even during the final drain), while
            // preserving control packets (START/END/CANCELED) so receivers close cleanly.
            if (!item.isControl && nowMs() - item.queuedAtMs > OUTBOUND_DEADLINE_MS) {
                outbound.removeFirst()
                staleDropped.incrementAndGet()
                continue
            }
            refillTokens()
            if (byteTokens < item.data.size || packetTokens < 1.0) {
                val byteWait = (item.data.size - byteTokens).coerceAtLeast(0.0) / bytesPerSecond
                val packetWait = (1.0 - packetTokens).coerceAtLeast(0.0) / packetsPerSecond
                return (maxOf(byteWait, packetWait) * 1_000).toLong().coerceIn(1L, 50L)
            }
            byteTokens -= item.data.size
            packetTokens -= 1.0
            outbound.removeFirst()
            runCatching { sink.send(item.data) }
            packetsSent.incrementAndGet()
            bytesSent.addAndGet(item.data.size.toLong())
        }
        return 20L
    }

    private fun refillTokens() {
        val now = System.nanoTime()
        val elapsed = (now - lastRefillNs) / 1e9
        lastRefillNs = now
        byteTokens = minOf(BYTE_BURST, byteTokens + elapsed * bytesPerSecond)
        packetTokens = minOf(PACING_BURST_PACKETS.toDouble(), packetTokens + elapsed * packetsPerSecond)
    }

    private fun endStream() {
        val duration = endDurationMs
        if (duration != null) {
            val tail = packets.finish(duration, nowMs())
            // Last 3 packets are END copies; keep them marked as control so they are never dropped.
            val endStart = (tail.size - 3).coerceAtLeast(0)
            if (endStart > 0) enqueue(tail.subList(0, endStart), isControl = false)
            enqueue(tail.subList(endStart, tail.size), isControl = true)
        } else {
            packets.cancel()?.let { enqueue(listOf(it), isControl = true) }
        }
        val deadline = System.nanoTime() + DRAIN_TIMEOUT_MS * 1_000_000L
        while (outbound.isNotEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(drainPaced().coerceAtMost(20L))
        }
    }
}
