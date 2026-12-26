package com.bitchat.android.features.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Packetizer -> lossy, reordering channel -> assembler, with synthetic units and a fake clock. */
class VideoStreamLossTest {
    private val config = configFor(LiveVideoFecPolicy(0.25, 0.5))

    /** A stream announces its own repair window, which is what viewers wait for repairs by. */
    private fun configFor(fec: LiveVideoFecPolicy) = LiveVideoConfig(
        LiveVideoCodec.H264_ANNEX_B,
        144,
        192,
        8,
        24,
        LiveVideoAudioCodec.AAC_LC_16K_MONO,
        fec.repairWindowMs
    )

    /** One unit per packet and no parity, so a test can lose exactly the unit it means to. */
    private val bare = LiveVideoFecPolicy(parityRatio = 0.0, keyframeParityRatio = 0.0)

    private fun unit(index: Int, keyframe: Boolean = false, discardable: Boolean = false) = LiveMediaUnit(
        LiveVideoTrack.VIDEO,
        index * 125L,
        keyframe,
        ByteArray(300) { (index + it).toByte() },
        discardable
    )

    private data class SentUnit(val track: LiveVideoTrack, val keyframe: Boolean, val data: ByteArray)

    private class Result(
        val outputs: List<LiveVideoOutput>,
        val sentVideo: List<SentUnit>,
        val sentAudio: List<SentUnit>,
        val assembler: VideoStreamAssembler,
        val packetizer: VideoStreamPacketizer
    ) {
        val video get() = outputs.filterIsInstance<LiveVideoOutput.Video>()
        val audio get() = outputs.filterIsInstance<LiveVideoOutput.Audio>()
        val ended get() = outputs.any { it is LiveVideoOutput.Ended }
    }

    /**
     * 10 s stream: 8 fps video with a 2 s GOP (keyframes ~2.4 KB, deltas 120-260 B) and
     * 64 ms audio frames (~96 B). [lose] decides per packet whether the channel drops it.
     */
    private fun run(
        seed: Int,
        fec: LiveVideoFecPolicy = LiveVideoFecPolicy(parityRatio = 0.25, keyframeParityRatio = 0.5),
        reorderMs: Long = 0L,
        lose: (Int, ByteArray) -> Boolean
    ): Result {
        val random = Random(seed)
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 9 }, configFor(fec), fec)
        val assembler = VideoStreamAssembler()
        val sentVideo = mutableListOf<SentUnit>()
        val sentAudio = mutableListOf<SentUnit>()
        val inFlight = mutableListOf<Pair<Long, ByteArray>>()
        val outputs = mutableListOf<LiveVideoOutput>()
        var packetIndex = 0

        fun send(now: Long, packets: List<ByteArray>) {
            packets.forEach { packet ->
                if (!lose(packetIndex++, packet)) {
                    inFlight += (now + if (reorderMs > 0) random.nextLong(0, reorderMs) else 0L) to packet
                }
            }
        }

        fun deliver(now: Long) {
            val due = inFlight.filter { it.first <= now }.sortedBy { it.first }
            inFlight.removeAll(due)
            due.forEach { (_, bytes) ->
                outputs += assembler.onPacket(VideoBurstPacket.decode(bytes)!!, bytes.size, now)
            }
            outputs += assembler.onTick(now)
        }

        send(0, packetizer.start())
        var nextVideo = 0L
        var nextAudio = 0L
        var frame = 0
        for (now in 0L..10_000L step 4L) {
            if (now >= nextVideo) {
                val key = frame % 16 == 0
                val size = if (key) 2_400 else random.nextInt(120, 260)
                val data = ByteArray(size).also(random::nextBytes)
                sentVideo += SentUnit(LiveVideoTrack.VIDEO, key, data)
                send(now, packetizer.add(LiveMediaUnit(LiveVideoTrack.VIDEO, now, key, data), now))
                frame++
                nextVideo += 125
            }
            if (now >= nextAudio) {
                val data = ByteArray(random.nextInt(80, 110)).also(random::nextBytes)
                sentAudio += SentUnit(LiveVideoTrack.AUDIO, false, data)
                send(now, packetizer.add(LiveMediaUnit(LiveVideoTrack.AUDIO, now, false, data), now))
                nextAudio += 64
            }
            send(now, packetizer.tick(now))
            deliver(now)
        }
        send(10_000L, packetizer.finish(10_000L, 10_000L))
        for (now in 10_000L..13_000L step 10L) deliver(now)
        if (!assembler.isFinished) outputs += assembler.flush()
        return Result(outputs, sentVideo, sentAudio, assembler, packetizer)
    }

    @Test
    fun losslessChannelDeliversEveryUnitInOrder() {
        val result = run(seed = 1) { _, _ -> false }
        assertEquals(result.sentVideo.size, result.video.size)
        assertEquals(result.sentAudio.size, result.audio.size)
        result.video.forEachIndexed { index, unit ->
            assertArrayEquals(result.sentVideo[index].data, unit.data)
            assertEquals(result.sentVideo[index].keyframe, unit.keyframe)
        }
        result.audio.forEachIndexed { index, unit -> assertArrayEquals(result.sentAudio[index].data, unit.data) }
        assertTrue(result.ended)
        assertEquals(0, result.assembler.stats().skippedVideoUnits)
    }

    @Test
    fun aggregationKeepsPacketsFull() {
        val result = run(seed = 2) { _, _ -> false }
        val bytes = result.sentVideo.sumOf { it.data.size } + result.sentAudio.sumOf { it.data.size }
        val sourcePackets = result.packetizer.packetCount - result.packetizer.parityPackets
        // Far fewer packets than units: small audio/delta units share shards.
        assertTrue("packets $sourcePackets for ${result.sentVideo.size + result.sentAudio.size} units", sourcePackets < (result.sentVideo.size + result.sentAudio.size) * 2 / 3)
        assertTrue("bytes per packet ${bytes / sourcePackets}", bytes / sourcePackets > 180)
    }

    @Test
    fun fecRepairsIndependentLossWithoutVisibleGaps() {
        val random = Random(77)
        val result = run(seed = 3, reorderMs = 120L) { _, _ -> random.nextDouble() < 0.05 }
        val stats = result.assembler.stats()
        assertTrue("recovered ${stats.recoveredShards}", stats.recoveredShards > 0)
        // 5 % random loss is mostly absorbed by parity; a rare unrecoverable block costs at
        // most the rest of its GOP.
        assertTrue("video ${result.video.size}/${result.sentVideo.size}", result.video.size >= result.sentVideo.size * 0.8)
        assertTrue(result.audio.size >= result.sentAudio.size * 0.95)
        assertTrue(result.ended)
    }

    @Test
    fun twoPacketsLostInARowAreRepairedWithoutFreezing() {
        val fec = LiveVideoFecPolicy(parityRatio = 0.25, keyframeParityRatio = 0.4, maxSourceShards = 16, blockWindowMs = 650L)
        val result = run(seed = 11, fec = fec) { index, _ -> index in 50..51 }
        val stats = result.assembler.stats()
        assertTrue("expected FEC recovery, got ${stats.recoveredShards}", stats.recoveredShards >= 1)
        assertEquals("expected zero skipped video units across the burst", 0, stats.skippedVideoUnits)
        assertEquals(result.sentVideo.size, result.video.size)
        assertEquals(result.sentAudio.size, result.audio.size)
        assertTrue(result.ended)
    }

    @Test
    fun parityStaysCloseToItsRatio() {
        val fec = LiveVideoQuality.LOW.fec
        val result = run(seed = 12, fec = fec) { _, _ -> false }
        val source = result.packetizer.packetCount - result.packetizer.parityPackets
        val share = result.packetizer.parityPackets.toDouble() / source
        // One block at a time: no per-stripe minimum on top of the policy. This stream has a
        // keyframe every two seconds, four times as often as a real one, and keyframe blocks
        // carry 30 %, so the share sits between the two ratios.
        assertTrue("parity share $share", share in 0.18..0.33)
    }

    @Test
    fun reportedLossBuysMoreParityUpToALimit() {
        val fec = LiveVideoQuality.LOW.fec
        assertEquals(2, fec.parityCount(8, containsKeyframe = false, scale = 1.0))
        assertEquals(3, fec.parityCount(8, containsKeyframe = false, scale = 1.75))
        assertEquals(4, fec.parityCount(8, containsKeyframe = false, scale = 2.5))
        assertEquals(4, fec.parityCount(8, containsKeyframe = false, scale = 9.0))
        assertEquals(0, fec.parityCount(8, containsKeyframe = false, scale = 0.0))
    }

    @Test
    fun picturesNameWhatTheyArePredictedFrom() {
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 1 }, configFor(bare), bare)
        val packets = packetizer.add(unit(0, keyframe = true), 0) +
            packetizer.add(unit(1, discardable = true), 125) +
            packetizer.add(unit(2), 250) +
            packetizer.add(unit(3, discardable = true), 375) +
            packetizer.add(unit(4), 500) +
            packetizer.finish(1_000, 1_000)
        val entries = packets.mapNotNull { VideoBurstPacket.decode(it)!!.kind as? VideoBurstPacket.Kind.Data }
            .flatMap { LiveVideoEntry.decodeAll(it.entriesRegion)!! }
            .filter { it.fragmentIndex == 0 }
        assertEquals(listOf(0, 1, 2, 1, 2), entries.map { it.referenceBack })
        assertEquals(listOf(false, true, false, true, false), entries.map { it.discardable })
        assertEquals(2, packetizer.discardableUnits)
    }

    @Test
    fun pictureThatCannotBeSentWithholdsEverythingPredictedFromIt() {
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 1 }, configFor(bare), bare)
        packetizer.add(unit(0, keyframe = true), 0)
        assertEquals(false, packetizer.needsKeyframe)
        // Too large for 255 fragments: it never leaves, and what follows was predicted from it.
        val huge = LiveMediaUnit(LiveVideoTrack.VIDEO, 125, false, ByteArray(120_000))
        assertTrue(packetizer.add(huge, 125).isEmpty())
        assertTrue(packetizer.needsKeyframe)
        assertTrue(packetizer.add(unit(2), 250).isEmpty())
        assertTrue(packetizer.add(unit(3, keyframe = true), 375).isNotEmpty())
        assertEquals(false, packetizer.needsKeyframe)
    }

    /** Sends [units] one per packet, loses those in [lost], and returns what the viewer released. */
    private fun deliverBare(units: List<LiveMediaUnit>, lost: Set<Int>): Pair<VideoStreamAssembler, List<LiveVideoOutput>> {
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 2 }, configFor(bare), bare)
        val assembler = VideoStreamAssembler()
        val outputs = mutableListOf<LiveVideoOutput>()
        packetizer.start().forEach { outputs += assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, 0) }
        units.forEachIndexed { index, unit ->
            val now = unit.ptsMs
            val packets = packetizer.add(unit, now) + packetizer.tick(now + 100)
            if (index !in lost) {
                packets.forEach { outputs += assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, now) }
            }
            outputs += assembler.onTick(now)
        }
        outputs += assembler.onTick(units.last().ptsMs + 5_000)
        return assembler to outputs
    }

    @Test
    fun lostPictureThatNothingDependsOnCostsOnlyItself() {
        val units = listOf(unit(0, keyframe = true)) + (1..10).map { unit(it, discardable = it % 2 == 1) }
        val (assembler, outputs) = deliverBare(units, lost = setOf(5))
        val video = outputs.filterIsInstance<LiveVideoOutput.Video>()
        assertEquals((0L..10L).filter { it != 5L }, video.map { it.sequence })
        assertEquals(1, assembler.stats().skippedVideoUnits)
        assertEquals(false, assembler.needsKeyframe)
    }

    @Test
    fun lostPictureThatOthersDependOnWithholdsThemAndAsksForAKeyframe() {
        val units = listOf(unit(0, keyframe = true)) + (1..10).map { unit(it, discardable = it % 2 == 1) }
        val (assembler, outputs) = deliverBare(units, lost = setOf(4))
        val video = outputs.filterIsInstance<LiveVideoOutput.Video>()
        // 5 was predicted from 4, and 6 onward from 4 or its successors: none can be decoded.
        assertEquals(listOf(0L, 1L, 2L, 3L), video.map { it.sequence })
        assertTrue(assembler.needsKeyframe)

        // The keyframe the viewer asked for gets pictures flowing again.
        val resumed = units + listOf(unit(11, keyframe = true), unit(12, discardable = true), unit(13))
        val (recovered, again) = deliverBare(resumed, lost = setOf(4))
        assertEquals(
            listOf(0L, 1L, 2L, 3L, 11L, 12L, 13L),
            again.filterIsInstance<LiveVideoOutput.Video>().map { it.sequence }
        )
        assertEquals(false, recovered.needsKeyframe)
    }

    @Test
    fun newStreamDoesNotAskForAKeyframeWhileItsFirstOneIsOnTheWay() {
        val assembler = VideoStreamAssembler()
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 3 }, configFor(bare), bare)
        packetizer.start().forEach { assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, 0) }
        assertEquals(false, assembler.needsKeyframe)
    }

    @Test
    fun viewerJoiningMidStreamAsksForAKeyframe() {
        val units = listOf(unit(0, keyframe = true)) + (1..6).map { unit(it) }
        val (assembler, outputs) = deliverBare(units, lost = setOf(0, 1, 2))
        assertTrue(outputs.filterIsInstance<LiveVideoOutput.Video>().isEmpty())
        assertTrue(assembler.needsKeyframe)
    }

    @Test
    fun missingUnitIsWaitedForUntilTheNextOneIsDueAndNoLonger() {
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 5 }, configFor(bare), bare)
        val assembler = VideoStreamAssembler()
        val outputs = mutableListOf<LiveVideoOutput>()
        fun deliver(packets: List<ByteArray>, now: Long) {
            packets.forEach { outputs += assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, now) }
        }
        deliver(packetizer.start(), 0)
        deliver(packetizer.add(unit(0, keyframe = true), 0), 0)
        packetizer.add(unit(1, discardable = true), 125) // lost
        deliver(packetizer.add(unit(2), 250), 250)
        // Unit 2 is due one repair window plus margin after it was stamped.
        val due = assembler.clock.dueMs(250)!!
        assertEquals(250 + bare.repairWindowMs + LivePlayoutClock.MARGIN_MS, due)
        outputs += assembler.onTick(due - 100)
        assertEquals(1, outputs.filterIsInstance<LiveVideoOutput.Video>().size)
        outputs += assembler.onTick(due - 20)
        assertEquals(listOf(0L, 2L), outputs.filterIsInstance<LiveVideoOutput.Video>().map { it.sequence })
    }

    @Test
    fun heavyBurstLossFreezesUntilNextKeyframeAndNeverEmitsBrokenDeltas() {
        // Drop 40 consecutive packets (an entire GOP's worth of shards plus its parity).
        val result = run(seed = 4) { index, _ -> index in 60..99 }
        val sentByContent = result.sentVideo.associateBy { it.data.contentHashCode() }
        var chainValid = false
        var previousSequence = -1L
        result.video.forEach { unit ->
            val sent = sentByContent.getValue(unit.data.contentHashCode())
            assertArrayEquals(sent.data, unit.data)
            if (unit.keyframe) chainValid = true
            assertTrue("delta emitted without an intact chain", chainValid)
            if (!unit.keyframe) assertEquals(previousSequence + 1, unit.sequence)
            previousSequence = unit.sequence
        }
        assertTrue(result.assembler.stats().skippedVideoUnits > 0)
        // Recovers at the next keyframe and keeps playing.
        assertTrue(result.video.size > result.sentVideo.size / 2)
    }

    @Test
    fun lateJoinerStartsAtTheFirstKeyframe() {
        val result = run(seed = 5) { index, _ -> index < 150 }
        val first = result.video.first()
        assertTrue(first.keyframe)
        assertTrue(result.outputs.any { it is LiveVideoOutput.Config })
    }

    @Test
    fun delayedInitialKeyframeFragmentIsPreservedWhenLaterDeltaCompletesFirst() {
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 7 }, config, LiveVideoFecPolicy(0.25, 0.5))
        val assembler = VideoStreamAssembler()
        val keyframeData = ByteArray(1_200) { (it and 0xFF).toByte() }
        val deltaData = ByteArray(120) { ((it + 17) and 0xFF).toByte() }

        val startPackets = packetizer.start()
        val keyPackets = packetizer.add(LiveMediaUnit(LiveVideoTrack.VIDEO, 0, true, keyframeData), 0)
        val deltaPackets = packetizer.add(LiveMediaUnit(LiveVideoTrack.VIDEO, 125, false, deltaData), 125) +
            packetizer.tick(500)

        // Separate the source shards carrying keyframe fragments from the packet carrying the delta.
        val decodedKey = keyPackets.map { it to VideoBurstPacket.decode(it)!! }
        val keyDataPackets = decodedKey.filter { it.second.kind is VideoBurstPacket.Kind.Data }
        assertTrue("expected fragmented initial keyframe", keyDataPackets.size >= 2)

        val outputs = mutableListOf<LiveVideoOutput>()
        startPackets.forEach { outputs += assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, 0) }
        // Deliver all but the last shard of the initial keyframe, leaving unit 0 pending.
        keyDataPackets.dropLast(1).forEach { (bytes, pkt) -> outputs += assembler.onPacket(pkt, bytes.size, 10) }
        // Deliver the later delta frame completely before the last keyframe shard arrives.
        deltaPackets.forEach { bytes -> outputs += assembler.onPacket(VideoBurstPacket.decode(bytes)!!, bytes.size, 20) }
        // Now deliver the final shard of the initial keyframe within the reorder window.
        val (lastBytes, lastPkt) = keyDataPackets.last()
        outputs += assembler.onPacket(lastPkt, lastBytes.size, 40)

        val video = outputs.filterIsInstance<LiveVideoOutput.Video>()
        assertEquals(2, video.size)
        assertTrue(video[0].keyframe)
        assertArrayEquals(keyframeData, video[0].data)
        assertEquals(false, video[1].keyframe)
        assertArrayEquals(deltaData, video[1].data)
        assertEquals(0, assembler.stats().skippedVideoUnits)
    }

    @Test
    fun duplicatedPacketsAreIgnored() {
        val packetizer = VideoStreamPacketizer(ByteArray(8), config, LiveVideoFecPolicy(0.25, 0.5))
        val assembler = VideoStreamAssembler()
        val packets = packetizer.start() +
            packetizer.add(LiveMediaUnit(LiveVideoTrack.VIDEO, 0, true, ByteArray(900) { 3 }), 0) +
            packetizer.finish(1_000, 1_000)
        val outputs = (packets + packets).flatMap { assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, 0) }
        assertEquals(1, outputs.filterIsInstance<LiveVideoOutput.Video>().size)
        assertEquals(1, outputs.count { it is LiveVideoOutput.Ended })
    }

    @Test
    fun streamResumesAfterALongSilenceAtTheNextKeyframe() {
        // 10 s of total silence mid-stream (a link dropout); the viewer drains what it has,
        // keeps the stream open, and carries on at the first keyframe after the gap.
        var silenceDrained = false
        val packetizer = VideoStreamPacketizer(ByteArray(8) { 4 }, config, LiveVideoFecPolicy(0.2, 0.4))
        val assembler = VideoStreamAssembler()
        val outputs = mutableListOf<LiveVideoOutput>()
        val random = Random(9)
        fun deliver(packets: List<ByteArray>, now: Long, silent: Boolean) {
            if (silent) return
            packets.forEach { outputs += assembler.onPacket(VideoBurstPacket.decode(it)!!, it.size, now) }
        }
        deliver(packetizer.start(), 0, false)
        var frame = 0
        for (now in 0L..30_000L step 125L) {
            val silent = now in 10_000L until 20_000L
            if (silent && !silenceDrained && now >= 14_000L) {
                outputs += assembler.drain()
                silenceDrained = true
            }
            val key = frame % 16 == 0
            val data = ByteArray(if (key) 2_000 else random.nextInt(100, 200)).also(random::nextBytes)
            deliver(packetizer.add(LiveMediaUnit(LiveVideoTrack.VIDEO, now, key, data), now), now, silent)
            deliver(packetizer.tick(now), now, silent)
            outputs += assembler.onTick(now)
            frame++
        }
        deliver(packetizer.finish(30_000L, 30_000L), 30_000L, false)
        outputs += assembler.onTick(31_000L)

        val video = outputs.filterIsInstance<LiveVideoOutput.Video>()
        val before = video.count { it.ptsMs < 10_000L }
        val after = video.filter { it.ptsMs >= 20_000L }
        assertTrue("before $before", before >= 75)
        assertTrue("resumed ${after.size}", after.size >= 60)
        assertTrue(after.first().keyframe)
        assertTrue(silenceDrained)
        assertEquals(1, outputs.count { it is LiveVideoOutput.Ended })
    }
}
