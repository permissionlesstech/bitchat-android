package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.bitchat.android.chat.media.PrivateMediaRecipientResolver
import com.bitchat.android.features.video.LiveVideoCapture
import com.bitchat.android.features.video.LiveVideoEvent
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.video.LiveVideoPlayoutTrace
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.features.video.VideoEncoderChoice
import com.bitchat.android.features.video.VideoTranscoder
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.TransferProgressManager
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.wifiaware.WifiAwareController
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Streams, records and receives synthetic video. */
internal object VideoTestHook {
    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? = when (cmd) {
        "video_send" -> videoSend(context, intent)
        "video_recv" -> videoRecv(context, intent)
        "video_file_send" -> videoFileSend(context, intent)
        else -> null
    }

    /**
     * Streams a synthetic test card (and tone) live to [peer] or the public mesh, then sends the
     * finalized MP4 when it fits one file transfer. Never touches the real camera or microphone.
     */
    private suspend fun videoSend(context: Context, intent: Intent): JSONObject {
        val requestedPeer = intent.getStringExtra("peer")
        val durationMs = intent.getIntExtra("duration_ms", 8_000).toLong().coerceIn(1_500L, 120_000L)
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_FILE_TIMEOUT_MS)
        val quality = LiveVideoQuality.fromName(intent.getStringExtra("quality"))
        val withAudio = intent.getBooleanExtra("audio", true)
        val sendFinal = intent.getBooleanExtra("send_final", true)
        val mesh = mesh(context)
        val recipient = requestedPeer?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)
                ?: return err("video_send", "no active mesh route for private conversation")
        }
        if (recipient != null && !mesh.hasEstablishedSession(recipient.meshPeerID)) {
            val handshake = NoiseTestHook.handshake(context, recipient.meshPeerID, intent)
            if (handshake.optString("status") != "ok") return handshake.put("cmd", "video_send")
        }
        // Simulated mesh loss: independent drops (`drop_rate`) plus one burst
        // (`burst_start`, `burst_length`), applied before packets reach the radio.
        val dropRate = intent.getFloatExtra("drop_rate", 0f).coerceIn(0f, 0.9f)
        val burstStart = intent.getIntExtra("burst_start", -1)
        val burstLength = intent.getIntExtra("burst_length", 0)
        // Simulated link outage: nothing reaches the radio for `outage_ms` from `outage_start_ms`.
        val outageStartMs = intent.getLongExtra("outage_start_ms", -1L)
        val outageMs = intent.getLongExtra("outage_ms", 0L)
        // Diagnostics: `budget` replaces the packet rate the route promises before viewers report;
        // `codec` (hevc, h264_high, h264_baseline) and `opus` pick encoders; `tone_pauses` makes
        // the tone stop every other second, so silence suppression has something to suppress.
        val budgetOverride = intent.getIntExtra("budget", 0)
        val encoderChoice = when (intent.getStringExtra("codec")?.lowercase()) {
            "hevc" -> VideoEncoderChoice.HEVC
            "h264_high" -> VideoEncoderChoice.H264_HIGH
            "h264_baseline" -> VideoEncoderChoice.H264_BASELINE
            else -> VideoEncoderChoice.BEST
        }
        val streamStart = System.currentTimeMillis()
        val random = java.util.Random(intent.getLongExtra("seed", 1L))
        val packetIndex = java.util.concurrent.atomic.AtomicInteger()
        val dropped = java.util.concurrent.atomic.AtomicInteger()
        val target = LiveVideoTarget.of({ payload ->
            val index = packetIndex.getAndIncrement()
            val inBurst = burstStart >= 0 && index in burstStart until burstStart + burstLength
            val sinceStart = System.currentTimeMillis() - streamStart
            val inOutage = outageStartMs >= 0 && sinceStart in outageStartMs until outageStartMs + outageMs
            if (inBurst || inOutage || random.nextFloat() < dropRate) {
                dropped.incrementAndGet()
            } else {
                mesh.sendVideoFrame(recipient?.meshPeerID, payload)
            }
        }, { mesh.liveSendBacklog(recipient?.meshPeerID) }, {
            budgetOverride.takeIf { it > 0 } ?: mesh.liveSendPacketBudget(recipient?.meshPeerID)
        }, recipient?.meshPeerID)
        val capture = LiveVideoCapture(
            File(context.filesDir, "videos/outgoing"),
            target,
            quality,
            audioEnabled = withAudio,
            synthetic = true,
            encoderChoice = encoderChoice,
            preferOpus = intent.getBooleanExtra("opus", true),
            syntheticTonePauses = intent.getBooleanExtra("tone_pauses", false)
        )
        capture.start() ?: return err("video_send", "video codec failed to start")
        val linkSamples = JSONArray()
        val sampler = sampleLinks(capture, linkSamples)
        delay(durationMs)
        val finalFile = withContext(Dispatchers.IO) { capture.stop(canceled = false) }
        sampler.cancelAndJoin()
        finalFile ?: return err("video_send", "capture did not produce a finalized video")
        val stats = capture.stats()
        val result = ok("video_send")
            .put("scope", if (recipient == null) "public" else "dm")
            .put("quality", quality.name)
            .put("duration_ms", durationMs)
            .put("stream_id", LiveVideoManager.streamIDFromVideoFileName(finalFile.name))
            .put("file_bytes", finalFile.length())
            .put("frames_offered", stats.framesOffered)
            .put("frames_encoded", stats.framesEncoded)
            .put("frames_dropped", stats.framesDropped)
            .put("video_units", stats.videoUnits)
            .put("audio_units", stats.audioUnits)
            .put("packets_sent", stats.packetsSent)
            .put("parity_packets", stats.parityPackets)
            .put("bytes_sent", stats.bytesSent)
            .put("send_kbps", stats.sendKbps)
            .put("simulated_drops", dropped.get())
            .put("mean_encode_ms", stats.meanEncodeMs)
            .put("final_video_bitrate", stats.videoBitrate)
            .put("congestion_skipped_units", stats.congestionSkippedUnits)
            .put("congestion_episodes", stats.congestionEpisodes)
            .put("max_backlog", stats.maxBacklog)
            .put("stale_dropped", stats.staleDropped)
            .put("video_codec", stats.videoCodec.name)
            .put("audio_codec", stats.audioCodec.name)
            .put("encoder", stats.encoderName)
            .put("video_bytes", stats.videoBytes)
            .put("audio_bytes", stats.audioBytes)
            .put("keyframes", stats.keyframes)
            .put("discardable_units", stats.discardableUnits)
            .put("silent_audio_units", stats.silentAudioUnits)
            .put("packet_rate", stats.packetRate)
            .put("feedback_reports", stats.feedbackReports)
            .put("reported_delay_ms", stats.reportedDelayMs)
            .put("keyframe_requests", stats.keyframeRequests)
            .put("packet_budget", mesh.liveSendPacketBudget(recipient?.meshPeerID))
            .put("wifi_peers", runCatching { WifiAwareController.getService()?.getActivePeerCount() ?: 0 }.getOrDefault(-1))
            .put("link_samples", linkSamples)
        if (!sendFinal || finalFile.length() > LiveVideoLimits.MAX_VIDEO_FILE_BYTES) {
            return result.put("final_sent", false)
        }
        val transfer = sendVideoFile(context, intent, mesh, recipient?.meshPeerID, finalFile, timeoutMs)
        return if (transfer != null) transfer.put("cmd", "video_send") else result.put("final_sent", true)
    }

    /** Diagnostics: what the BLE links completed every 250 ms, beside the queue they left. */
    private fun sampleLinks(capture: LiveVideoCapture, samples: JSONArray): Job {
        val ble = MeshServiceHolder.meshService
        val sampleStart = System.nanoTime()
        return CoroutineScope(Dispatchers.Default).launch {
            while (true) {
                val counters = ble?.bleSendCounters() ?: longArrayOf(0, 0, 0, 0)
                samples.put(
                    JSONArray()
                        .put((System.nanoTime() - sampleStart) / 1_000_000L)
                        .put(counters[0]).put(counters[1]).put(counters[2])
                        .put(ble?.liveSendBacklog() ?: 0)
                        .put(capture.stats().videoBitrate)
                        .put(counters[3])
                        .put(capture.stats().packetRate)
                        .put(capture.stats().reportedDelayMs)
                )
                delay(250L)
            }
        }
    }

    /** Waits for a live stream to finish (and, by default, for its final file to replace it). */
    private suspend fun videoRecv(context: Context, intent: Intent): JSONObject {
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_FILE_TIMEOUT_MS)
        val fromPeer = intent.getStringExtra("peer")
        val expectPrivate = intent.getStringExtra("scope") == "dm"
        val expectFinal = intent.getBooleanExtra("expect_final", true)
        val manager = LiveVideoManager.getInstance(context)
        // Headless test runs may leave MainActivity on onboarding (which disposes ChatScreen and
        // marks appForeground=false); ensure live decoding is enabled while video_recv observes.
        manager.setAppForeground(true)
        // Diagnostics: `trace` records when every unit was released, shown and heard (the speaker
        // runs at zero volume); `surface` shows the stream on a Surface, as the chat bubble does.
        val trace = intent.getBooleanExtra("trace", false)
        val useSurface = intent.getBooleanExtra("surface", false)
        manager.traceEnabled = trace
        if (trace) {
            if (expectPrivate && fromPeer != null) manager.showDirectMessage(fromPeer) else manager.showPublicMesh()
        }
        val surfaceArrivals = Collections.synchronizedList(ArrayList<LongArray>())
        val probes = ArrayList<SurfaceProbe>()
        val surfaceJob = if (useSurface) attachProbes(manager, probes, surfaceArrivals) else null
        val reconnectWindowMs = intent.getLongExtra("reconnect_window_ms", -1L)
        val previousWindow = manager.reconnectWindowMs
        if (reconnectWindowMs > 0) manager.reconnectWindowMs = reconnectWindowMs
        var finished: LiveVideoEvent.Finished? = null
        var playable: JSONObject? = null
        var sessions = 0
        var silenceCloses = 0
        val terminal = try {
            withTimeoutOrNull(timeoutMs) {
                manager.events.first { event ->
                    val matches = event.isPrivate == expectPrivate && (fromPeer == null || event.peerID == fromPeer)
                    if (matches && event is LiveVideoEvent.Started) sessions++
                    if (matches && event is LiveVideoEvent.Finished) {
                        finished = event
                        if (!event.endedBySender) silenceCloses++
                        if (event.endedBySender) playable = event.path?.let { probeVideo(it) }
                    }
                    matches && (event is LiveVideoEvent.Canceled ||
                        (event is LiveVideoEvent.Absorbed) ||
                        (!expectFinal && event is LiveVideoEvent.Finished && event.endedBySender))
                }
            }
        } finally {
            manager.reconnectWindowMs = previousWindow
            manager.traceEnabled = false
            surfaceJob?.cancelAndJoin()
            probes.forEach { it.close(manager) }
        } ?: return err("video_recv", "timeout waiting for live video")
            .put("live_observed", finished != null)
            .put("sessions", sessions)
            .put("silence_closes", silenceCloses)
        if (terminal is LiveVideoEvent.Canceled) return err("video_recv", "stream canceled")
        val done = finished ?: return err("video_recv", "final file arrived without a live stream")
        val result = ok("video_recv")
            .put("scope", if (expectPrivate) "dm" else "public")
            .put("from", done.peerID)
            .put("stream_id", done.streamID)
            .put("packets", done.packets)
            .put("bytes", done.bytes)
            .put("recovered_shards", done.recoveredShards)
            .put("video_units", done.videoUnits)
            .put("audio_units", done.audioUnits)
            .put("skipped_video_units", done.skippedVideoUnits)
            .put("decoded_frames", done.decodedFrames)
            .put("mean_luma", done.meanLuma)
            .put("mean_latency_ms", done.meanLatencyMs)
            .put("max_latency_ms", done.maxLatencyMs)
            .put("sessions", sessions)
            .put("silence_closes", silenceCloses)
            .put("reconstruction", playable ?: JSONObject().put("playable", false))
        if (trace) {
            manager.playoutTrace(done.streamID)?.let { result.put("trace", traceJson(it, surfaceArrivals.toList())) }
        }
        if (terminal is LiveVideoEvent.Absorbed) {
            result.put("final_absorbed", true).put("final", probeVideo(terminal.finalizedPath))
        }
        return result
    }

    /** Puts a [SurfaceProbe] on every stream that starts from now on, as a chat bubble would. */
    private fun attachProbes(
        manager: LiveVideoManager,
        probes: MutableList<SurfaceProbe>,
        arrivals: MutableList<LongArray>
    ): Job {
        val knownStreams = manager.live.value.keys
        return CoroutineScope(Dispatchers.Default).launch {
            manager.live.collect { live ->
                live.values.filter { it.messageID !in knownStreams && probes.none { p -> p.messageID == it.messageID } }
                    .forEach { info ->
                        val probe = SurfaceProbe(info.messageID, info.width, info.height, arrivals)
                        probes += probe
                        manager.attachSurface(info.messageID, probe.surface)
                    }
            }
        }
    }

    private fun traceJson(trace: LiveVideoPlayoutTrace, surfaceArrivals: List<LongArray>): JSONObject {
        fun rows(list: List<LongArray>) = JSONArray().also { array ->
            list.forEach { row -> array.put(JSONArray().also { cells -> row.forEach(cells::put) }) }
        }
        return JSONObject()
            .put("video_units", rows(trace.copy(trace.videoUnits)))
            .put("audio_units", rows(trace.copy(trace.audioUnits)))
            .put("video_frames", rows(trace.copy(trace.videoFrames)))
            .put("audio_played", rows(trace.copy(trace.audioPlayed)))
            .put("surface", rows(surfaceArrivals))
            .put("packets", rows(trace.copy(trace.packets)))
    }

    /**
     * Records a synthetic clip (or, with `transcode_from_quality`, a larger stream that is then
     * re-encoded to fit) and sends it as an ordinary video message.
     */
    private suspend fun videoFileSend(context: Context, intent: Intent): JSONObject {
        val requestedPeer = intent.getStringExtra("peer")
        val durationMs = intent.getIntExtra("duration_ms", 6_000).toLong().coerceIn(1_500L, 60_000L)
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_FILE_TIMEOUT_MS)
        val sourceQuality = LiveVideoQuality.fromName(intent.getStringExtra("transcode_from_quality") ?: "clip")
        val mesh = mesh(context)
        val recipient = requestedPeer?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)
                ?: return err("video_file_send", "no active mesh route for private conversation")
        }
        val outgoing = File(context.filesDir, "videos/outgoing")
        val capture = LiveVideoCapture(outgoing, null, sourceQuality, audioEnabled = true, synthetic = true)
        capture.start() ?: return err("video_file_send", "video codec failed to start")
        delay(durationMs)
        val recorded = withContext(Dispatchers.IO) { capture.stop(canceled = false) }
            ?: return err("video_file_send", "capture did not produce a video")
        val recordedBytes = recorded.length()
        val transcodeStarted = System.currentTimeMillis()
        val ready = if (recordedBytes <= LiveVideoLimits.MAX_VIDEO_FILE_BYTES) recorded else {
            withContext(Dispatchers.IO) {
                VideoTranscoder.transcode(
                    context,
                    android.net.Uri.fromFile(recorded),
                    File(outgoing, "clip_transcoded_${System.currentTimeMillis()}.mp4")
                )?.file
            } ?: return err("video_file_send", "transcode failed").put("recorded_bytes", recordedBytes)
        }
        val transcodeMs = System.currentTimeMillis() - transcodeStarted
        val sent = sendVideoFile(context, intent, mesh, recipient?.meshPeerID, ready, timeoutMs)
        if (sent != null) return sent.put("cmd", "video_file_send")
        return ok("video_file_send")
            .put("recorded_bytes", recordedBytes)
            .put("sent_bytes", ready.length())
            .put("transcoded", ready != recorded)
            .put("transcode_ms", transcodeMs)
            .put("file_name", ready.name)
            .put("video", probeVideo(ready.absolutePath))
    }

    /** Sends a video file and waits for transfer completion; returns an error object or null. */
    private suspend fun sendVideoFile(
        context: Context,
        intent: Intent,
        mesh: MeshService,
        peerID: String?,
        file: File,
        timeoutMs: Long
    ): JSONObject? {
        val content = withContext(Dispatchers.IO) { file.readBytes() }
        val packet = BitchatFilePacket(
            fileName = file.name,
            fileSize = content.size.toLong(),
            mimeType = "video/mp4",
            content = content
        )
        val encoded = packet.encode() ?: return err("video_send", "failed to encode video file")
        val transferId = sha256Hex(encoded)
        return coroutineScope {
            val completion = async(Dispatchers.Default) {
                TransferProgressManager.events.first { it.transferId == transferId && it.completed }
            }
            delay(50)
            val sendError = FileTestHook.dispatchFileSend(context, intent, mesh, peerID, packet, transferId)
            if (sendError != null) {
                completion.cancel()
                return@coroutineScope sendError
            }
            val event = withTimeoutOrNull(timeoutMs) { completion.await() }
                ?: return@coroutineScope err("video_send", "timeout waiting for video file transfer")
            if (event.failed) err("video_send", "video file transfer failed") else null
        }
    }

    /**
     * A Surface that notes when each picture reaches it and which display time came with it,
     * so a run can tell what a chat bubble would have shown and when.
     */
    private class SurfaceProbe(val messageID: String, width: Int, height: Int, arrivals: MutableList<LongArray>) {
        private val thread = HandlerThread("video-surface-probe").also { it.start() }
        private val reader = ImageReader.newInstance(
            width.coerceAtLeast(16), height.coerceAtLeast(16), ImageFormat.PRIVATE, 4
        )
        val surface: Surface = reader.surface

        init {
            reader.setOnImageAvailableListener({ source ->
                val image = runCatching { source.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                arrivals += longArrayOf(System.nanoTime(), image.timestamp)
                image.close()
            }, Handler(thread.looper))
        }

        fun close(manager: LiveVideoManager) {
            runCatching { manager.detachSurface(messageID, surface) }
            runCatching { reader.close() }
            thread.quitSafely()
        }
    }

    private fun probeVideo(path: String): JSONObject {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val frame = retriever.getFrameAtTime(0)
            JSONObject()
                .put("playable", frame != null)
                .put("bytes", File(path).length())
                .put("duration_ms", retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
                .put("width", retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                .put("height", retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                .put("has_audio", retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
        } catch (error: Exception) {
            JSONObject().put("playable", false).put("error", error.message)
        } finally {
            runCatching { retriever.release() }
        }
    }
}
