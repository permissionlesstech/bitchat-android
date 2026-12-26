package com.bitchat.android.features.video

/**
 * Sender-side rate control for a live stream.
 *
 * Two signals say whether the path keeps up. The viewer's report carries how much later
 * packets arrive than the fastest ones did: the Bluetooth stack accepts packets far faster
 * than it delivers them and hides tens of seconds of queue, so only the far end can see it.
 * The depth of this phone's own send queues covers the time before any report arrives, and
 * streams nobody reports on.
 *
 * The controller holds two rates. [packetRate] is how many packets per second the pacer may
 * send; it starts at what the transport promises without feedback and climbs only while fresh
 * reports say the path is calm and the stream is using the rate it has. [bitrate] is the
 * encoder's target; it never asks for more than the packet rate can carry. When a viewer sees a
 * queue, the packet rate drops below the rate that viewer received packets at, because that is
 * what the path carried while it was full. When the path is far behind, video is skipped until
 * it drains and then restarts from a keyframe, so the stream stays live instead of drifting
 * seconds behind.
 */
class LiveVideoCongestionController(
    private val maxBitrate: Int,
    private val minBitrate: Int = minOf(maxBitrate * 3 / 10, 12_000).coerceAtLeast(1_000),
    private var highWater: Int = 16,
    private var skipWater: Int = 48,
    private val lowWater: Int = 4,
    /** Packets per second the route carries without any viewer report; 0 leaves it unlimited. */
    initialPacketRate: Int = 0,
    /** Ceiling for [packetRate] however good the reports are. */
    private val maxPacketRate: Int = initialPacketRate,
    /** Bits per second sent besides video (sound). */
    private val otherBitrate: Int = 0,
    /** Share of parity packets on top of source packets. */
    private val parityRatio: Double = 0.2
) {
    data class Decision(
        val bitrate: Int,
        val skipVideo: Boolean,
        val requestKeyframe: Boolean,
        /** Target capture frame-rate multiplier (0.35..1.0); drops frames pre-encode without breaking GOPs. */
        val fpsScale: Double = 1.0,
        /**
         * Parity multiplier: below 1 sheds delta-block parity under congestion, above 1 adds
         * parity while viewers report loss that no queue explains.
         */
        val parityScale: Double = 1.0,
        /** Packets per second the pacer may send. */
        val packetRate: Double = 0.0
    )

    companion object {
        private const val DECREASE_INTERVAL_MS = 1_000L
        private const val INCREASE_INTERVAL_MS = 1_000L
        private const val CALM_BEFORE_INCREASE_MS = 2_000L
        private const val MIN_FPS_SCALE = 0.35

        /** A report older than this says nothing about the path as it is now. */
        const val FEEDBACK_FRESH_MS = 3_500L
        /** Queue delay at the viewer below which the path counts as keeping up. */
        const val CALM_DELAY_MS = 120
        /** Queue delay above which the packet rate stops climbing. */
        const val CLIMB_DELAY_MS = 60
        /** Queue delay from which the sender backs off. */
        const val HIGH_DELAY_MS = 300
        /** Queue delay from which video is skipped until the queue drains. */
        const val SKIP_DELAY_MS = 1_200
        /** A delay that fell by less than this since the last cut is not draining. */
        private const val DRAINING_STEP_MS = 60
        /** Typical size of a live video packet on the wire, for turning packets into bits. */
        private const val TYPICAL_PACKET_BYTES = 280
        private const val MIN_PACKET_RATE = 6.0
        /** Reported loss from which parity is raised above the preset's. */
        private const val LOSS_WORTH_REPAIRING = 0.02
        /** Extra parity per unit of loss: 5 % loss gives 1.75 times the preset's parity. */
        private const val PARITY_PER_LOSS = 15.0
        private const val PARITY_EASE_INTERVAL_MS = 3_000L
        /** Share of the delivered rate to send at while a queue drains. */
        private const val DRAIN_SHARE = 0.85
        /** A stream using less than this share of its packet rate has not tested the rest. */
        private const val USED_SHARE = 0.7
        /** Reports this far apart or closer give a delivered rate worth trusting. */
        private const val MIN_RATE_INTERVAL_MS = 500L
        private const val MAX_VIEWERS = 16
    }

    private val paced = initialPacketRate > 0
    private val startPacketRate = if (paced) initialPacketRate.toDouble().coerceAtLeast(MIN_PACKET_RATE) else 0.0
    private val ceilingPacketRate = maxOf(maxPacketRate.toDouble(), startPacketRate)

    /** The encoder target the controller would like; [bitrate] also respects [packetRate]. */
    private var wantedBitrate = maxBitrate

    var packetRate: Double = startPacketRate
        private set
    val bitrate: Int get() = minOf(wantedBitrate, carriedBitrate()).coerceAtLeast(minBitrate)
    var skipping: Boolean = false
        private set
    var skipEpisodes: Int = 0
        private set
    var fpsScale: Double = 1.0
        private set
    var parityScale: Double = 1.0
        private set
    /** Latest queue delay a viewer reported, or -1 when none is fresh. */
    var reportedDelayMs: Int = -1
        private set

    private var lastDecreaseMs = Long.MIN_VALUE / 2
    private var lastIncreaseMs = Long.MIN_VALUE / 2
    private var lastParityEaseMs = Long.MIN_VALUE / 2
    private var calmSinceMs: Long? = null
    private class Report(val delayMs: Int, val loss: Double, val atMs: Long, val deliveredRate: Double)

    private val reports = LinkedHashMap<String, Report>()
    private var feedbackLoss = 0.0
    /** Packets per second the slowest viewer received lately, or -1 when unknown. */
    private var deliveredRate = -1.0
    /** The reported delay about one and about two seconds ago, to tell a draining queue. */
    private var delaySample = -1
    private var earlierDelaySample = -1
    private var delaySampleAtMs = Long.MIN_VALUE / 2

    /** Updates queue thresholds when transport budget changes without wiping adapted state. */
    fun updateWatermarks(highWater: Int, skipWater: Int) {
        this.highWater = highWater.coerceAtLeast(lowWater + 1)
        this.skipWater = skipWater.coerceAtLeast(this.highWater + 1)
    }

    /**
     * A report from [viewer]. With several viewers the slowest one decides, because every
     * viewer gets the same stream.
     */
    fun onFeedback(viewer: String, queueDelayMs: Int, received: Int, expected: Int, nowMs: Long) {
        val loss = if (expected <= 0) 0.0 else (1.0 - received.toDouble() / expected).coerceIn(0.0, 1.0)
        val interval = reports.remove(viewer)?.let { nowMs - it.atMs } ?: 0L
        val delivered = if (interval in MIN_RATE_INTERVAL_MS..FEEDBACK_FRESH_MS) received * 1_000.0 / interval else -1.0
        reports[viewer] = Report(queueDelayMs, loss, nowMs, delivered)
        while (reports.size > MAX_VIEWERS) reports.remove(reports.keys.first())
    }

    /**
     * [backlog] is the depth of this phone's own send queues, [sentPacketRate] how many packets
     * a second it sent lately (negative when unknown).
     */
    fun onBacklog(backlog: Int, nowMs: Long, sentPacketRate: Double = -1.0): Decision {
        reports.values.removeAll { nowMs - it.atMs > FEEDBACK_FRESH_MS }
        val hasFeedback = reports.isNotEmpty()
        reportedDelayMs = reports.values.maxOfOrNull { it.delayMs } ?: -1
        feedbackLoss = reports.values.maxOfOrNull { it.loss } ?: 0.0
        deliveredRate = reports.values.filter { it.deliveredRate > 0.0 }.minOfOrNull { it.deliveredRate } ?: -1.0
        if (!hasFeedback && paced) {
            // Nobody confirms the faster rate any more: fall back to what needs no confirming.
            packetRate = minOf(packetRate, startPacketRate)
        }
        if (nowMs - delaySampleAtMs >= DECREASE_INTERVAL_MS) {
            earlierDelaySample = delaySample
            delaySample = reportedDelayMs
            delaySampleAtMs = nowMs
        }
        val delay = reportedDelayMs
        var keyframe = false
        when {
            backlog >= skipWater || delay >= SKIP_DELAY_MS -> {
                if (!skipping) {
                    skipEpisodes++
                    decrease(nowMs, factor = 0.6, force = true)
                } else if (!draining(delay)) {
                    decrease(nowMs, factor = 0.8, force = false)
                }
                skipping = true
                calmSinceMs = null
                parityScale = 0.0
            }
            backlog >= highWater || delay >= HIGH_DELAY_MS -> {
                calmSinceMs = null
                // A hidden queue takes a while to drain after a cut; cutting again while the
                // delay is already falling would only drive the stream to its floor.
                if (!draining(delay) && decrease(nowMs, factor = 0.8, force = false)) {
                    // Parity repairs loss, and the viewer says how much there is.
                    parityScale = if (feedbackLoss >= LOSS_WORTH_REPAIRING) 1.0 else (parityScale - 0.5).coerceAtLeast(0.0)
                }
            }
            backlog <= lowWater && delay <= CALM_DELAY_MS -> {
                if (skipping) {
                    skipping = false
                    keyframe = true
                }
                val since = calmSinceMs ?: nowMs.also { calmSinceMs = it }
                if (nowMs - since >= CALM_BEFORE_INCREASE_MS && nowMs - lastIncreaseMs >= INCREASE_INTERVAL_MS) {
                    // Only a viewer's word that packets arrive on time justifies sending more of
                    // them, and only a rate that is being used has been tried out.
                    val used = sentPacketRate < 0.0 || sentPacketRate >= packetRate * USED_SHARE
                    if (hasFeedback && paced && used && delay <= CLIMB_DELAY_MS) {
                        packetRate = minOf(ceilingPacketRate, packetRate * 1.08 + 1.0)
                    }
                    wantedBitrate = minOf(maxBitrate, maxOf(wantedBitrate, bitrate) + maxBitrate / 12)
                    if (parityScale < 1.0) parityScale = (parityScale + 0.5).coerceAtMost(1.0)
                    lastIncreaseMs = nowMs
                }
            }
            else -> {
                calmSinceMs = null
                if (skipping && backlog <= lowWater && delay < HIGH_DELAY_MS) {
                    skipping = false
                    keyframe = true
                }
            }
        }
        // Packets that go missing while no queue stands were lost on the air, and parity is
        // what repairs those: more of it at once, and less again only slowly.
        if (!skipping && backlog < highWater && delay in 0 until HIGH_DELAY_MS && parityScale >= 1.0) {
            val target = if (feedbackLoss >= LOSS_WORTH_REPAIRING) {
                (1.0 + feedbackLoss * PARITY_PER_LOSS).coerceAtMost(LiveVideoFecPolicy.MAX_PARITY_SCALE)
            } else {
                1.0
            }
            if (target > parityScale) {
                parityScale = target
                lastParityEaseMs = nowMs
            } else if (target < parityScale && nowMs - lastParityEaseMs >= PARITY_EASE_INTERVAL_MS) {
                parityScale = maxOf(target, parityScale - 0.25)
                lastParityEaseMs = nowMs
            }
        }
        // Fewer, better pictures look steadier than many starved ones.
        val share = bitrate.toDouble() / maxBitrate
        fpsScale = when {
            skipping -> MIN_FPS_SCALE
            share >= 0.7 -> 1.0
            share >= 0.4 -> 0.5
            else -> MIN_FPS_SCALE
        }
        return Decision(bitrate, skipping, keyframe, fpsScale, parityScale, packetRate)
    }

    /** Video bits per second that [packetRate] has room for, after sound and parity. */
    private fun carriedBitrate(): Int {
        if (!paced) return Int.MAX_VALUE
        val wireBits = packetRate * TYPICAL_PACKET_BYTES * 8
        return (wireBits / (1.0 + parityRatio * parityScale) - otherBitrate).toInt()
    }

    /** The reported delay fell over the last second: an earlier cut is working. */
    private fun draining(delay: Int): Boolean =
        delay >= 0 && earlierDelaySample >= 0 && delay <= earlierDelaySample - DRAINING_STEP_MS

    private fun decrease(nowMs: Long, factor: Double, force: Boolean): Boolean {
        if (!force && nowMs - lastDecreaseMs < DECREASE_INTERVAL_MS) return false
        val cut = (bitrate * factor).toInt()
        // The packet rate follows only when a viewer saw the queue: a long local queue alone
        // is already bounded by the pacer.
        if (paced && reportedDelayMs >= HIGH_DELAY_MS) {
            var next = packetRate * factor
            // With a queue standing, what arrived is what the path carries. Sending a little
            // under that drains the queue; never less than half at once, since a viewer behind
            // a relay receives fewer packets than the path could carry.
            if (deliveredRate > 0.0) next = minOf(next, maxOf(deliveredRate * DRAIN_SHARE, packetRate * 0.5))
            packetRate = maxOf(MIN_PACKET_RATE, next)
        }
        wantedBitrate = maxOf(minBitrate, minOf(cut, carriedBitrate()))
        lastDecreaseMs = nowMs
        return true
    }
}
