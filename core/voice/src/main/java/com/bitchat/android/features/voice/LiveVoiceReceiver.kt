package com.bitchat.android.features.voice

import android.util.Log
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.remoteMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/** What became of one frame, and what is left to do once the lock is released. */
internal class LiveVoiceIngestResult(
    val accepted: Boolean,
    val recovery: (() -> Unit)? = null
)

/**
 * Receives live bursts over the mesh: starts, fills, times out and finishes their assemblies.
 * Functions are called with [lock] held; its timers take it themselves.
 */
internal class LiveVoiceReceiver(
    private val lock: Any,
    private val directory: () -> File,
    private val audibility: VoiceAudibility,
    private val history: VoiceBurstHistory,
    private val rows: LiveVoiceRows,
    private val livePlayer: LiveBurstPlayer,
    private val internet: InternetBurstPlayer,
    private val events: MutableSharedFlow<LiveVoiceEvent>,
    private val onAssembliesChanged: () -> Unit
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val assemblies = linkedMapOf<VoiceBurstKey, VoiceBurstAssembly>()

    /** Every burst still being received, oldest first. */
    val arriving: Collection<VoiceBurstAssembly> get() = assemblies.values

    val arrivingKeys: Set<VoiceBurstKey> get() = assemblies.keys

    fun assembly(key: VoiceBurstKey): VoiceBurstAssembly? = assemblies[key]

    fun ingest(
        key: VoiceBurstKey,
        nickname: String,
        recipientNickname: String,
        packet: VoiceBurstPacket,
        payloadSize: Int,
        timestampMs: Long
    ): LiveVoiceIngestResult {
        history.prunePlayed()
        if (history.wasPlayed(key) || internet.isPlaying(key)) return LiveVoiceIngestResult(true)
        var assembly = assemblies[key]
        if (assembly == null) {
            if (packet.kind is VoiceBurstPacket.Kind.End || packet.kind == VoiceBurstPacket.Kind.Canceled) {
                return LiveVoiceIngestResult(true)
            }
            if (rows.refuses(key)) return LiveVoiceIngestResult(true)
            if (assemblies.size >= MAX_CONCURRENT_ASSEMBLIES) return LiveVoiceIngestResult(false)
            val note = rows.groupNote(key)
            // The whole note was fetched before the first frame arrived.
            if (note != null && note.remoteMedia == null) return LiveVoiceIngestResult(true)
            assembly = createAssembly(key, nickname, recipientNickname, timestampMs, note)
                ?: return LiveVoiceIngestResult(false)
            assemblies[key] = assembly
            onAssembliesChanged()
            events.tryEmit(LiveVoiceEvent.Started(key.peerID, key.burstID, key.scope))
        }

        if (!assembly.receive(payloadSize)) {
            Log.w(TAG, "Dropping over-quota live voice burst")
            return LiveVoiceIngestResult(false, finish(assembly))
        }
        rescheduleIdle(assembly)

        var recovery: (() -> Unit)? = null
        when (val kind = packet.kind) {
            is VoiceBurstPacket.Kind.Start -> if (kind.codec != VoiceBurstCodec.AAC_LC_16K_MONO) {
                cancel(assembly)
                return LiveVoiceIngestResult(false)
            }
            is VoiceBurstPacket.Kind.Frames -> {
                if (assembly.isDuplicate(packet.sequence)) return LiveVoiceIngestResult(true)
                if (assembly.isFull) return LiveVoiceIngestResult(false)
                assembly.buffer(packet.sequence, kind.frames)
                deliver(assembly)
            }
            is VoiceBurstPacket.Kind.End -> {
                assembly.endTotalPackets = kind.totalDataPackets
                deliver(assembly)
                recovery = finishIfComplete(assembly)
            }
            VoiceBurstPacket.Kind.Canceled -> cancel(assembly)
        }
        return LiveVoiceIngestResult(true, recovery)
    }

    private fun createAssembly(
        key: VoiceBurstKey,
        nickname: String,
        recipientNickname: String,
        timestampMs: Long,
        note: BitchatMessage?
    ): VoiceBurstAssembly? {
        val file = File(directory(), VoiceBurstFileName.partial(key))
        file.parentFile?.mkdirs()
        file.delete()
        val output = runCatching { FileOutputStream(file) }.getOrNull() ?: return null
        val message = rows.add(key, nickname, recipientNickname, timestampMs, file, note)
        val player = if (audibility.canAutoplay(key)) {
            internet.stop()
            livePlayer.takeOver()
        } else null
        return VoiceBurstAssembly(key, nickname, message, file, output, System.currentTimeMillis(), player)
            .also { it.note = note }
    }

    /** Delivers what is in order, and gives a missing packet a little time to still show up. */
    private fun deliver(assembly: VoiceBurstAssembly) {
        assembly.deliverInOrder()
        if (!assembly.hasGap || assembly.gapJob != null) return
        val key = assembly.key
        assembly.gapJob = scope.launch {
            delay(GAP_SKIP_MS)
            val recovery = synchronized(lock) {
                val current = assemblies[key] ?: return@synchronized null
                current.skipGap()
                current.gapJob = null
                deliver(current)
                finishIfComplete(current)
            }
            recovery?.invoke()
        }
    }

    private fun rescheduleIdle(assembly: VoiceBurstAssembly) {
        assembly.idleJob?.cancel()
        val key = assembly.key
        assembly.idleJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            val recovery = synchronized(lock) {
                assemblies[key]?.let(::finish)
            }
            recovery?.invoke()
        }
    }

    private fun finishIfComplete(assembly: VoiceBurstAssembly): (() -> Unit)? =
        if (assembly.hasReachedEnd) finish(assembly) else null

    /**
     * Ends the burst with whatever has arrived. Returns the recovery of an incomplete one, to be
     * run once the lock is released.
     */
    fun finish(assembly: VoiceBurstAssembly): (() -> Unit)? {
        if (assemblies.remove(assembly.key) == null) return null
        assembly.cancelTimers()
        while (assembly.hasGap) {
            assembly.skipGap()
            assembly.deliverInOrder()
        }
        assembly.closeRecording()
        assembly.player?.finishAfterDrain()
        val isComplete = assembly.deliveredFrames > 0 &&
            assembly.endTotalPackets != null && assembly.missingPackets == 0
        val restoredNote =
            if (assembly.deliveredFrames == 0) dropEmptyRecording(assembly) else keepRecording(assembly, isComplete)
        onAssembliesChanged()
        if (!isComplete) {
            // The stream lost parts of the burst, but its whole recording may already be here.
            assembly.downloadedNote?.let { internet.enqueue(assembly.key, assembly.nickname, it) }
        }
        internet.playNext()
        val callback = assembly.onIncompleteRecovery
        return if (restoredNote != null && callback != null) {
            { callback(restoredNote) }
        } else {
            null
        }
    }

    /** Returns the note its row became again, if any. */
    private fun dropEmptyRecording(assembly: VoiceBurstAssembly): BitchatMessage? {
        val note = assembly.note
        val restoredNote = if (note != null) rows.showNote(assembly, note) else null
        if (note == null) rows.remove(assembly)
        assembly.file.delete()
        return restoredNote
    }

    /** Leaves the recording in the row, unless its note is there to replace an incomplete one. */
    private fun keepRecording(assembly: VoiceBurstAssembly, isComplete: Boolean): BitchatMessage? {
        val key = assembly.key
        val note = assembly.note
        val finishedFile = File(assembly.file.parentFile, VoiceBurstFileName.finished(key))
        finishedFile.delete()
        if (isComplete) history.recordPlayed(key)
        val keepsRecording = note == null || (isComplete && rows.showsRecording(assembly))
        val restoredNote = if (note != null && !keepsRecording) rows.showNote(assembly, note) else null
        if (assembly.file.renameTo(finishedFile)) assembly.file = finishedFile
        if (keepsRecording) rows.showRecording(assembly)
        history.pruneFinished()
        if (note == null) {
            history.addFinished(
                FinishedVoiceBurst(
                    key = key,
                    messageID = assembly.message.id,
                    nickname = assembly.nickname,
                    file = assembly.file,
                    timestamp = assembly.message.timestamp,
                    isComplete = isComplete
                )
            )
        }
        val path = assembly.file.absolutePath
        events.tryEmit(
            LiveVoiceEvent.Finished(
                key.peerID,
                key.burstID,
                key.scope,
                assembly.deliveredPackets,
                assembly.deliveredFrames,
                assembly.receivedBytes,
                assembly.endTotalPackets,
                assembly.missingPackets,
                path
            )
        )
        if (note != null) {
            events.tryEmit(LiveVoiceEvent.Absorbed(key.peerID, key.burstID, key.scope, path))
            if (!keepsRecording) assembly.file.delete()
        }
        return restoredNote
    }

    private fun cancel(assembly: VoiceBurstAssembly) {
        if (assemblies.remove(assembly.key) == null) return
        assembly.cancelTimers()
        assembly.player?.stop()
        assembly.closeRecording()
        rows.remove(assembly)
        assembly.file.delete()
        events.tryEmit(
            LiveVoiceEvent.Canceled(assembly.key.peerID, assembly.key.burstID, assembly.key.scope)
        )
        onAssembliesChanged()
        internet.playNext()
    }

    fun cancelAll(predicate: (VoiceBurstKey) -> Boolean = { true }) {
        assemblies.values.filter { predicate(it.key) }.forEach(::cancel)
    }

    /** Stops playing what is still arriving. It goes on being recorded. */
    fun mute() {
        assemblies.values.forEach { assembly ->
            assembly.player?.stop()
            assembly.player = null
        }
    }

    private companion object {
        const val TAG = "LiveVoiceManager"
        const val MAX_CONCURRENT_ASSEMBLIES = 8
        const val GAP_SKIP_MS = 550L
        const val IDLE_TIMEOUT_MS = 3_000L
    }
}
