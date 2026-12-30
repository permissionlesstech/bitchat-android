package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.features.voice.LiveVoiceEvent
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.model.mediaFileName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Waits for a live burst from someone else and measures what was heard. */
internal object PttReceiveTestHook {
    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? = when (cmd) {
        "ptt_recv" -> pttRecv(context, intent)
        else -> null
    }

    private suspend fun pttRecv(context: Context, intent: Intent): JSONObject {
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_FILE_TIMEOUT_MS)
        val fromPeer = intent.getStringExtra("peer")
        val scopeName = intent.getStringExtra("scope") ?: "dm"
        val expectTransport = (intent.getStringExtra("expect_transport") ?: "mesh").lowercase()
        val defaultSettleMs = if (expectTransport == "mesh") 0L else 2_500L
        val settleMs = intent.longOrIntExtra("settle_ms", defaultSettleMs).coerceAtLeast(0L)
        val expectedScope = when (scopeName) {
            "public" -> LiveVoiceScope.PUBLIC_MESH
            "group" -> LiveVoiceScope.GROUP
            else -> LiveVoiceScope.DIRECT_MESSAGE
        }
        LiveVoicePreferences.setEnabled(context, true)

        val stateLock = Any()
        var finished: LiveVoiceEvent.Finished? = null
        var absorbed: LiveVoiceEvent.Absorbed? = null
        var internetPlayed: LiveVoiceEvent.InternetPlayed? = null
        var liveSnapshot: File? = null
        var internetSnapshot: File? = null
        val startedCounts = mutableMapOf<String, Int>()
        val finishedCounts = mutableMapOf<String, Int>()
        val internetPlayedCounts = mutableMapOf<String, Int>()

        val primarySignal = CompletableDeferred<LiveVoiceEvent>()
        coroutineScope {
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                LiveVoiceManager.getInstance(context).events.collect { event ->
                    val matches = event.scope == expectedScope &&
                        (fromPeer == null || event.peerID.equals(fromPeer, ignoreCase = true))
                    if (!matches) return@collect
                    var triggerPrimary = false
                    synchronized(stateLock) {
                        when (event) {
                            is LiveVoiceEvent.Started -> {
                                startedCounts[event.burstID] = (startedCounts[event.burstID] ?: 0) + 1
                            }
                            is LiveVoiceEvent.Finished -> {
                                finishedCounts[event.burstID] = (finishedCounts[event.burstID] ?: 0) + 1
                                if (finished == null) {
                                    finished = event
                                    liveSnapshot = copyPttSnapshot(
                                        context,
                                        event.path,
                                        "ptt-${event.burstID}.aac"
                                    )
                                }
                            }
                            is LiveVoiceEvent.Absorbed -> {
                                if (absorbed == null) absorbed = event
                                if (expectTransport != "internet") triggerPrimary = true
                            }
                            is LiveVoiceEvent.InternetPlayed -> {
                                internetPlayedCounts[event.burstID] =
                                    (internetPlayedCounts[event.burstID] ?: 0) + 1
                                if (internetPlayed == null) {
                                    internetPlayed = event
                                    internetSnapshot = copyPttSnapshot(
                                        context,
                                        event.path,
                                        "ptt-inet-${event.burstID}.m4a"
                                    )
                                }
                                if (expectTransport != "mesh") triggerPrimary = true
                            }
                            is LiveVoiceEvent.Canceled -> Unit
                        }
                    }
                    if (triggerPrimary) primarySignal.complete(event)
                }
            }
            val primary = withTimeoutOrNull(timeoutMs) { primarySignal.await() }
            if (primary != null && settleMs > 0L) {
                delay(settleMs)
            }
            collector.cancelAndJoin()
        }

        val finalFinished: LiveVoiceEvent.Finished?
        val finalAbsorbed: LiveVoiceEvent.Absorbed?
        val finalInternetPlayed: LiveVoiceEvent.InternetPlayed?
        val finalLiveSnapshot: File?
        val finalInternetSnapshot: File?
        val finalStartedCounts: Map<String, Int>
        val finalFinishedCounts: Map<String, Int>
        val finalInternetPlayedCounts: Map<String, Int>
        synchronized(stateLock) {
            finalFinished = finished
            finalAbsorbed = absorbed
            finalInternetPlayed = internetPlayed
            finalLiveSnapshot = liveSnapshot
            finalInternetSnapshot = internetSnapshot
            finalStartedCounts = startedCounts.toMap()
            finalFinishedCounts = finishedCounts.toMap()
            finalInternetPlayedCounts = internetPlayedCounts.toMap()
        }

        try {
            // A group's note needs the internet, so what was heard live counts without it.
            val heard: LiveVoiceEvent = when (expectTransport) {
                "internet" -> finalInternetPlayed
                "any" -> finalAbsorbed ?: finalInternetPlayed
                    ?: finalFinished?.takeIf { expectedScope == LiveVoiceScope.GROUP }
                else -> finalAbsorbed ?: finalFinished?.takeIf { expectedScope == LiveVoiceScope.GROUP }
            } ?: return err(
                "ptt_recv",
                if (expectTransport == "internet") "timeout waiting for internet walkie playback"
                else "timeout waiting for live burst and finalized note"
            )

            val analyzeInternet = finalInternetPlayed != null &&
                (expectTransport == "internet" || finalLiveSnapshot == null)
            val analysisTarget = if (analyzeInternet) {
                finalInternetSnapshot ?: File(finalInternetPlayed.path).takeIf(File::isFile)
            } else {
                finalLiveSnapshot
            }
            val analysis = analysisTarget?.let { targetFile ->
                withContext(Dispatchers.IO) { PttTestAudioAnalyzer.analyze(targetFile) }
            } ?: return err(
                "ptt_recv",
                if (analyzeInternet) "internet walkie audio file was unavailable"
                else "live AAC snapshot was unavailable, ${finalFinished?.missingPackets} packets missing"
            )

            val burstId = heard.burstID
            return ok("ptt_recv")
                .put("live_observed", finalFinished != null)
                .put("scope", scopeName)
                .put("from", heard.peerID)
                .put("burst_id", burstId)
                .put("note_absorbed", finalAbsorbed != null)
                .put("internet_played", finalInternetPlayed != null)
                .put("transport", if (finalInternetPlayed != null) "internet" else "mesh")
                .put("internet_duration_ms", finalInternetPlayed?.durationMs ?: 0L)
                .put("started_count", finalStartedCounts[burstId] ?: 0)
                .put("finished_count", finalFinishedCounts[burstId] ?: 0)
                .put("internet_played_count", finalInternetPlayedCounts[burstId] ?: 0)
                .put("conversations", conversationsShowing(burstId))
                .put("frames", finalFinished?.frames ?: 0)
                .put("data_packets", finalFinished?.dataPackets ?: 0)
                .put("bytes", finalFinished?.bytes ?: 0)
                .put("expected_packets", finalFinished?.expectedPackets ?: 0)
                .put("missing_packets", finalFinished?.missingPackets ?: 0)
                .put("decoded_samples", analysis.decodedSamples)
                .put("rms", analysis.rms)
                .put("silent_block_fraction", analysis.silentBlockFraction)
                .put("longest_silent_block_run", analysis.longestSilentBlockRun)
                .put("zero_crossings_per_second", analysis.zeroCrossingsPerSecond)
        } finally {
            finalLiveSnapshot?.delete()
            finalInternetSnapshot?.delete()
        }
    }

    private fun copyPttSnapshot(context: Context, sourcePath: String, snapshotName: String): File? =
        runCatching {
            File(context.cacheDir, "testhook/$snapshotName").also { snapshot ->
                snapshot.parentFile?.mkdirs()
                File(sourcePath).copyTo(snapshot, overwrite = true)
            }
        }.getOrNull()

    /** The conversations that show this burst, one entry for each row. */
    private fun conversationsShowing(burstID: String): JSONArray = JSONArray(
        AppStateStore.privateMessages.value.flatMap { (conversationID, messages) ->
            messages
                .filter {
                    it.content.contains(burstID, ignoreCase = true) ||
                        it.mediaFileName.contains(burstID, ignoreCase = true)
                }
                .map { conversationID }
        }
    )
}
