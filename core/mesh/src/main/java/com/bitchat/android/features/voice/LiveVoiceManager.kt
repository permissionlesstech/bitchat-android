package com.bitchat.android.features.voice

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.bitchat.android.mesh.GroupVoiceRoute
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.Date
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

enum class LiveVoiceScope { DIRECT_MESSAGE, PUBLIC_MESH, GROUP }

enum class LiveVoiceTransport { MESH, INTERNET }

/** Someone whose live burst is arriving right now. */
data class LiveTalker(
    val peerID: String,
    val nickname: String,
    val scope: LiveVoiceScope,
    /** The group's conversation ID in [LiveVoiceScope.GROUP]. */
    val groupConversationID: String? = null,
    val transport: LiveVoiceTransport = LiveVoiceTransport.MESH
)

sealed interface LiveVoiceEvent {
    val peerID: String
    val burstID: String
    val scope: LiveVoiceScope

    data class Started(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope
    ) : LiveVoiceEvent

    data class Finished(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val dataPackets: Int,
        val frames: Int,
        val bytes: Int,
        val expectedPackets: Int?,
        val missingPackets: Int,
        val path: String
    ) : LiveVoiceEvent

    data class Canceled(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope
    ) : LiveVoiceEvent

    data class Absorbed(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val finalizedPath: String
    ) : LiveVoiceEvent

    data class InternetPlayed(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val conversationID: String,
        val path: String,
        val durationMs: Long
    ) : LiveVoiceEvent
}

/** Shared phone/Wear receiver: bounded assembly, live playback, bubble state and note absorption. */
class LiveVoiceManager private constructor(private val context: Context) {
    companion object {
        private const val TAG = "LiveVoiceManager"
        private const val MAX_CONCURRENT_ASSEMBLIES = 8
        private const val MAX_BURST_BYTES = 384 * 1_024
        private const val INBOUND_BYTES_PER_SECOND = 6_000
        private const val MAX_BUFFERED_PACKETS = 128
        private const val GAP_SKIP_MS = 550L
        private const val IDLE_TIMEOUT_MS = 3_000L
        private const val FINISHED_TTL_MS = 10 * 60 * 1_000L
        private const val FINISHED_CAP = 32
        private const val PLAYED_CAP = 64
        private const val SILENCED_CAP = 64
        private const val MAX_QUEUED_INTERNET_PLAYBACKS = 4
        private const val QUEUED_INTERNET_TTL_MS = 45_000L
        /** How long a fresh clip may take to download and still play aloud by itself. */
        private const val INTERNET_CLAIM_TTL_MS = 60_000L

        // The manager constructor immediately narrows this to context.applicationContext.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: LiveVoiceManager? = null

        fun getInstance(context: Context): LiveVoiceManager = instance ?: synchronized(this) {
            instance ?: LiveVoiceManager(context.applicationContext).also { instance = it }
        }

        fun tryGetInstance(): LiveVoiceManager? = instance

        fun burstIDFromVoiceFileName(fileName: String): String? {
            if (!fileName.startsWith("voice_")) return null
            val id = fileName.removePrefix("voice_").take(16)
            return id.takeIf { value ->
                value.length == 16 && value.all { it.digitToIntOrNull(16) != null }
            }?.lowercase()
        }

        /**
         * The name a recorded voice note is sent under. A live burst keeps its own, so the
         * receiver swaps it for the stream it already played and both ends derive the same
         * message ID; any other note gets a fresh unique name.
         */
        fun outgoingVoiceNoteName(localFileName: String): String =
            localFileName.takeIf { burstIDFromVoiceFileName(it) != null }
                ?: com.bitchat.android.model.OutgoingMediaFileName.voiceNote()
    }

    private data class AssemblyKey(
        val peerID: String,
        val scope: LiveVoiceScope,
        val burstID: String,
        val groupConversationID: String? = null
    ) {
        /** Where the row lives, or null for the public timeline. */
        val privateConversationID: String?
            get() = when (scope) {
                LiveVoiceScope.PUBLIC_MESH -> null
                LiveVoiceScope.DIRECT_MESSAGE -> peerID
                LiveVoiceScope.GROUP -> groupConversationID
            }

        val fileSuffix: String
            get() = when (scope) {
                LiveVoiceScope.PUBLIC_MESH -> "mesh"
                LiveVoiceScope.DIRECT_MESSAGE -> "dm"
                LiveVoiceScope.GROUP -> requireNotNull(groupConversationID)
            }
    }

    private class Assembly(
        val key: AssemblyKey,
        val nickname: String,
        var message: BitchatMessage,
        var file: File,
        val output: FileOutputStream,
        val startedAtMs: Long,
        /** Null while the burst is not heard, and once it was silenced. */
        var player: LivePlaybackHandle?
    ) {
        val buffered = TreeMap<Int, List<ByteArray>>()
        var nextSequence = 1
        var deliveredFrames = 0
        var deliveredPackets = 0
        var missingPackets = 0
        var receivedBytes = 0
        var endTotalPackets: Int? = null
        /** The finalized group note, once it arrived while the stream was still coming in. */
        var note: BitchatMessage? = null
        /** Optional callback invoked if this assembly ends incomplete and restores [note]. */
        var onIncompleteRecovery: ((BitchatMessage) -> Unit)? = null
        /** The finished internet copy of this burst, played if the stream ends incomplete. */
        var downloadedNote: File? = null
        var idleJob: Job? = null
        var gapJob: Job? = null
    }

    private data class FinishedBurst(
        val key: AssemblyKey,
        val messageID: String,
        val nickname: String,
        val file: File,
        val timestamp: Date,
        val expiresAtMs: Long,
        val dataPackets: Int,
        val frames: Int,
        val bytes: Int,
        val isComplete: Boolean
    )

    private data class InternetPlayback(
        val key: AssemblyKey,
        val nickname: String,
        val file: File,
        val player: WalkiePlaybackHandle
    )

    private class QueuedInternetPlayback(
        val key: AssemblyKey,
        val nickname: String,
        val file: File,
        val expiresAtMs: Long
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val assemblies = linkedMapOf<AssemblyKey, Assembly>()
    private val finishedBursts = linkedMapOf<AssemblyKey, FinishedBurst>()
    private val playedBursts = linkedMapOf<AssemblyKey, Long>()
    /** Bursts whose internet copy is being downloaded to play aloud, and when that stops being timely. */
    private val claimedInternetBursts = linkedMapOf<AssemblyKey, Long>()
    /** Bursts that were cut off when the headphones went. They only play again if asked to. */
    private val silencedBursts = linkedSetOf<AssemblyKey>()
    private val activeInternetPlaybacks = linkedMapOf<AssemblyKey, InternetPlayback>()
    private val queuedInternetPlaybacks = ArrayDeque<QueuedInternetPlayback>()
    private val _liveMessageIDs = MutableStateFlow<Set<String>>(emptySet())
    val liveMessageIDs: StateFlow<Set<String>> = _liveMessageIDs.asStateFlow()
    private val _activePublicTalker = MutableStateFlow<String?>(null)
    val activePublicTalker: StateFlow<String?> = _activePublicTalker.asStateFlow()
    private val _activeTalkers = MutableStateFlow<List<LiveTalker>>(emptyList())
    /** Every burst still being received, oldest first, in any scope. */
    val activeTalkers: StateFlow<List<LiveTalker>> = _activeTalkers.asStateFlow()
    private val _playbackLevel = MutableStateFlow(0f)
    /** Loudness (0..1) of the live burst playing aloud right now; 0 when nothing is playing. */
    val playbackLevel: StateFlow<Float> = _playbackLevel.asStateFlow()
    private val _events = MutableSharedFlow<LiveVoiceEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<LiveVoiceEvent> = _events.asSharedFlow()

    @Volatile private var appForeground = false
    @Volatile private var visibleScope: LiveVoiceScope? = null
    @Volatile private var visiblePeerID: String? = null
    /** The live player that holds the speaker, until it has played out its buffered audio. */
    @Volatile private var activePlayer: LivePlaybackHandle? = null
    private var activePlayerPeerID: String? = null
    @Volatile private var activeFilePlayer: WalkiePlaybackHandle? = null
    @Volatile private var tunedScope: LiveVoiceScope? = null
    @Volatile private var tunedPeerID: String? = null

    @VisibleForTesting
    var filePlayerFactoryForTest:
        ((File, (Float) -> Unit, (Boolean, Long) -> Unit) -> WalkiePlaybackHandle)? = null

    @VisibleForTesting
    var livePlayerFactoryForTest: (((Float) -> Unit, () -> Unit) -> LivePlaybackHandle)? = null

    @VisibleForTesting
    var clockForTest: (() -> Long)? = null

    private fun nowMs(): Long = clockForTest?.invoke() ?: System.currentTimeMillis()

    init {
        liveDirectory().listFiles()
            ?.filter { it.name.startsWith("voice_live_") }
            ?.forEach { it.delete() }
        onHeadphonesRemoved(context, ::silenceCurrentVoices)
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
        if (!foreground) synchronized(this) { stopPlayingLocked() }
    }

    /**
     * The headphones are gone, so what was heard in private would now come out of the loudspeaker.
     * A live voice cannot be paused: what is playing or about to play falls silent for good, its
     * downloaded copy included. It is still received, and can be played from its row. Whoever
     * speaks next is heard as usual, since out loud is how a walkie-talkie plays without headphones.
     */
    @Synchronized
    private fun silenceCurrentVoices() {
        silencedBursts += assemblies.keys + activeInternetPlaybacks.keys +
            claimedInternetBursts.keys + queuedInternetPlaybacks.map { it.key }
        while (silencedBursts.size > SILENCED_CAP) silencedBursts.remove(silencedBursts.first())
        stopPlayingLocked()
    }

    private fun stopPlayingLocked() {
        val current = activePlayer
        activePlayer = null
        activePlayerPeerID = null
        current?.stop()
        assemblies.values.forEach { assembly ->
            assembly.player?.stop()
            assembly.player = null
        }
        stopInternetPlaybacksLocked()
        claimedInternetBursts.clear()
        queuedInternetPlaybacks.clear()
        _playbackLevel.value = 0f
        publishLiveState()
    }

    @Synchronized
    fun showPublicMesh() {
        visibleScope = LiveVoiceScope.PUBLIC_MESH
        visiblePeerID = null
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun showDirectMessage(peerID: String) {
        visibleScope = LiveVoiceScope.DIRECT_MESSAGE
        visiblePeerID = peerID
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun showGroup(conversationID: String) {
        visibleScope = LiveVoiceScope.GROUP
        visiblePeerID = conversationID
        stopInaudibleInternetPlaybacksLocked()
    }

    /**
     * While the phone's walkie-talkie is open it is tuned to one channel, and that channel, not
     * the conversation behind it, decides which new live bursts play aloud. [peerID] is the mesh
     * peer for a DM, the conversation ID for a group, and ignored for `#mesh`.
     */
    @Synchronized
    fun tuneWalkie(scope: LiveVoiceScope, peerID: String?) {
        tunedPeerID = peerID
        tunedScope = scope
        stopInaudibleInternetPlaybacksLocked()
    }

    /** The walkie-talkie closed: autoplay follows the visible conversation again. */
    @Synchronized
    fun clearWalkieTuning() {
        tunedScope = null
        tunedPeerID = null
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun clearVisibleConversation() {
        visibleScope = null
        visiblePeerID = null
        stopInaudibleInternetPlaybacksLocked()
    }

    private fun stopInaudibleInternetPlaybacksLocked() {
        stopInternetPlaybacksLocked { key -> !isAudible(key.scope, key.privateConversationID) }
        claimedInternetBursts.keys.removeAll { key -> !isAudible(key.scope, key.privateConversationID) }
        queuedInternetPlaybacks.removeAll { !isAudible(it.key.scope, it.key.privateConversationID) }
        publishLiveState()
    }

    @Synchronized
    fun isWalkieTunedToGroup(conversationID: String): Boolean =
        LiveVoicePreferences.isEnabled(context) &&
            appForeground &&
            tunedScope == LiveVoiceScope.GROUP &&
            tunedPeerID.equals(conversationID, ignoreCase = true)

    @Synchronized
    fun canAutoplayInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ): Boolean {
        if (!LiveVoicePreferences.isEnabled(context) || !appForeground) return false
        if (!isAudible(LiveVoiceScope.GROUP, conversationID)) return false
        if (AppStateStore.senderBlockStatus(peerID) != false) return false
        pruneFinished()
        prunePlayed()
        val key = internetGroupKey(peerID, conversationID, burstID)
        if (key in assemblies) return false
        if (finishedBursts[key]?.isComplete == true) return false
        if (key in playedBursts) return false
        if (key in silencedBursts) return false
        if ((claimedInternetBursts[key] ?: 0L) > nowMs()) return false
        if (key in activeInternetPlaybacks) return false
        if (queuedInternetPlaybacks.any { it.key == key }) return false
        return true
    }

    @Synchronized
    fun claimInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ): Boolean {
        if (!canAutoplayInternetGroupBurst(peerID, conversationID, burstID)) return false
        claimedInternetBursts[internetGroupKey(peerID, conversationID, burstID)] =
            nowMs() + INTERNET_CLAIM_TTL_MS
        return true
    }

    @Synchronized
    fun releaseInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ) {
        claimedInternetBursts.remove(internetGroupKey(peerID, conversationID, burstID))
    }

    /**
     * Plays the downloaded clip of a group burst, after whatever is on the speaker now. With
     * [requireClaim] it only plays while the claim taken before the download still holds: that is
     * dropped on leaving the conversation, and runs out if the download took too long to be live.
     *
     * Returns false if the clip won't play now. If the burst is still coming in over the mesh, the
     * clip is kept and plays only if that stream turns out to be incomplete.
     */
    @Synchronized
    fun playInternetGroupBurst(
        peerID: String,
        nickname: String,
        conversationID: String,
        burstID: String,
        file: File,
        requireClaim: Boolean = false
    ): Boolean {
        val normalizedBurstID = burstID.lowercase()
        val key = AssemblyKey(peerID, LiveVoiceScope.GROUP, normalizedBurstID, conversationID)
        val claimedUntilMs = claimedInternetBursts.remove(key)
        if (requireClaim && (claimedUntilMs == null || claimedUntilMs <= nowMs())) return false
        pruneFinished()
        prunePlayed()
        assemblies[key]?.let { assembly ->
            if (file.isFile) assembly.downloadedNote = file
            return false
        }
        if (
            !file.isFile ||
            finishedBursts[key]?.isComplete == true ||
            key in playedBursts ||
            key in activeInternetPlaybacks ||
            !canAutoplay(key)
        ) {
            return false
        }
        // Never cut off a voice that is already playing; delayed clips wait for their turn.
        if (hasActiveAudibleBleLocked() || activeInternetPlaybacks.isNotEmpty()) {
            enqueueInternetPlaybackLocked(key, nickname, file)
            return true
        }
        return startInternetGroupPlaybackLocked(key, nickname, file)
    }

    /** A live burst is playing aloud, or its last buffered words are. */
    private fun hasActiveAudibleBleLocked(): Boolean =
        activePlayer != null || assemblies.values.any { it.player != null && isAudible(it.key.scope, it.key.privateConversationID) }

    private fun enqueueInternetPlaybackLocked(key: AssemblyKey, nickname: String, file: File) {
        val now = nowMs()
        queuedInternetPlaybacks.removeAll { it.expiresAtMs <= now }
        if (queuedInternetPlaybacks.any { it.key == key }) return
        while (queuedInternetPlaybacks.size >= MAX_QUEUED_INTERNET_PLAYBACKS) {
            queuedInternetPlaybacks.removeFirst()
        }
        queuedInternetPlaybacks.addLast(
            QueuedInternetPlayback(
                key = key,
                nickname = nickname,
                file = file,
                expiresAtMs = now + QUEUED_INTERNET_TTL_MS
            )
        )
    }

    private fun drainQueuedInternetPlaybackLocked() {
        if (hasActiveAudibleBleLocked() || activeInternetPlaybacks.isNotEmpty()) return
        val now = nowMs()
        pruneFinished()
        prunePlayed()
        while (queuedInternetPlaybacks.isNotEmpty()) {
            val next = queuedInternetPlaybacks.removeFirst()
            if (next.expiresAtMs <= now) continue
            if (
                !next.file.isFile ||
                next.key in assemblies ||
                finishedBursts[next.key]?.isComplete == true ||
                next.key in playedBursts ||
                next.key in activeInternetPlaybacks ||
                !canAutoplay(next.key)
            ) {
                continue
            }
            if (startInternetGroupPlaybackLocked(next.key, next.nickname, next.file)) {
                return
            }
        }
    }

    private fun startInternetGroupPlaybackLocked(
        key: AssemblyKey,
        nickname: String,
        file: File
    ): Boolean {
        val conversationID = key.groupConversationID ?: return false
        val peerID = key.peerID
        val normalizedBurstID = key.burstID
        recordPlayed(key)
        stopInternetPlaybacksLocked()
        _playbackLevel.value = 0f

        val createdRef = AtomicReference<WalkiePlaybackHandle?>(null)
        var finishedBeforeInit = false
        var earlyFinish: Pair<Boolean, Long>? = null
        val onLevel: (Float) -> Unit = { level ->
            val current = createdRef.get()
            if (current != null && activeFilePlayer === current) {
                _playbackLevel.value = level
            }
        }
        val onFinished: (Boolean, Long) -> Unit = { completedNormally, durationMs ->
            synchronized(this@LiveVoiceManager) {
                val current = createdRef.get()
                if (current == null) {
                    finishedBeforeInit = true
                    earlyFinish = completedNormally to durationMs
                    return@synchronized
                }
                // Whoever stops a player takes it off the list first, so this one ended by itself.
                val endedByItself = activeInternetPlaybacks[key]?.player === current
                if (endedByItself) activeInternetPlaybacks.remove(key)
                if (activeFilePlayer === current) {
                    activeFilePlayer = null
                    _playbackLevel.value = 0f
                }
                publishLiveState()
                if (completedNormally) {
                    _events.tryEmit(
                        LiveVoiceEvent.InternetPlayed(
                            peerID = peerID,
                            burstID = normalizedBurstID,
                            scope = LiveVoiceScope.GROUP,
                            conversationID = conversationID,
                            path = file.absolutePath,
                            durationMs = durationMs
                        )
                    )
                }
                // An unplayable clip must not hold up the ones behind it.
                if (endedByItself) drainQueuedInternetPlaybackLocked()
            }
        }
        val player = filePlayerFactoryForTest?.invoke(file, onLevel, onFinished)
            ?: WalkieFilePlayer(file, onLevel, onFinished)
        createdRef.set(player)
        _events.tryEmit(LiveVoiceEvent.Started(peerID, normalizedBurstID, LiveVoiceScope.GROUP))
        if (finishedBeforeInit) {
            val (completedNormally, durationMs) = earlyFinish!!
            publishLiveState()
            if (completedNormally) {
                _events.tryEmit(
                    LiveVoiceEvent.InternetPlayed(
                        peerID = peerID,
                        burstID = normalizedBurstID,
                        scope = LiveVoiceScope.GROUP,
                        conversationID = conversationID,
                        path = file.absolutePath,
                        durationMs = durationMs
                    )
                )
            }
            drainQueuedInternetPlaybackLocked()
        } else {
            activeFilePlayer = player
            activeInternetPlaybacks[key] = InternetPlayback(key, nickname, file, player)
            publishLiveState()
        }
        return true
    }

    private class IngestResult(
        val accepted: Boolean,
        val recovery: (() -> Unit)? = null
    )

    /**
     * Ingests a direct or `#mesh` frame. Returns false only when the frame itself violates the
     * live-voice wire/resource contract, which includes naming a group: those frames must be
     * authorized and go through [handleGroupFrame].
     */
    fun handleFrame(
        peerID: String,
        nickname: String,
        scope: LiveVoiceScope,
        payload: ByteArray,
        timestampMs: Long
    ): Boolean {
        val result = synchronized(this) {
            val packet = VoiceBurstPacket.decode(payload) ?: return false
            if (packet.groupID != null || scope == LiveVoiceScope.GROUP) return false
            val key = AssemblyKey(peerID, scope, VoiceBurstPacket.burstIDHex(packet.burstID))
            ingest(key, nickname, AppStateStore.nickname.value, packet, payload.size, timestampMs)
        }
        result.recovery?.invoke()
        return result.accepted
    }

    /** Ingests a frame spoken into a group by a member that [route] vouches for. */
    fun handleGroupFrame(
        peerID: String,
        route: GroupVoiceRoute,
        payload: ByteArray,
        timestampMs: Long
    ): Boolean {
        val result = synchronized(this) {
            val packet = VoiceBurstPacket.decode(payload) ?: return false
            if (packet.groupID == null) return false
            val key = AssemblyKey(
                peerID,
                LiveVoiceScope.GROUP,
                VoiceBurstPacket.burstIDHex(packet.burstID),
                route.conversationID
            )
            ingest(
                key, route.senderNickname, route.groupName, packet, payload.size, timestampMs
            )
        }
        result.recovery?.invoke()
        return result.accepted
    }

    private fun ingest(
        key: AssemblyKey,
        nickname: String,
        recipientNickname: String,
        packet: VoiceBurstPacket,
        payloadSize: Int,
        timestampMs: Long
    ): IngestResult {
        if (!LiveVoicePreferences.isEnabled(context)) return IngestResult(true)
        val blockStatus = AppStateStore.senderBlockStatus(key.peerID)
        if (blockStatus != false) {
            assemblies[key]?.let {
                cancelAssembly(
                    it,
                    restoreNote = true,
                    tombstonePublic = blockStatus == true
                )
            }
            return IngestResult(true)
        }
        prunePlayed()
        if (key in playedBursts || key in activeInternetPlaybacks) return IngestResult(true)
        var assembly = assemblies[key]
        if (assembly == null) {
            if (packet.kind is VoiceBurstPacket.Kind.End || packet.kind == VoiceBurstPacket.Kind.Canceled) {
                return IngestResult(true)
            }
            if (key.scope == LiveVoiceScope.PUBLIC_MESH &&
                AppStateStore.refusesPublicStream(key.peerID, BitchatMessageType.Audio, key.burstID)
            ) return IngestResult(true)
            if (assemblies.size >= MAX_CONCURRENT_ASSEMBLIES) return IngestResult(false)
            val note = groupNote(key)
            // The whole note was fetched before the first frame arrived.
            if (note != null && note.remoteMedia == null) return IngestResult(true)
            assembly = createAssembly(key, nickname, recipientNickname, timestampMs, note)
                ?: return IngestResult(false)
            assemblies[key] = assembly
            publishLiveState()
            _events.tryEmit(LiveVoiceEvent.Started(key.peerID, key.burstID, key.scope))
        }

        assembly.receivedBytes += payloadSize
        val elapsedSeconds = ((System.currentTimeMillis() - assembly.startedAtMs).coerceAtLeast(0L) / 1_000.0) + 2.0
        if (
            assembly.receivedBytes > MAX_BURST_BYTES ||
            assembly.receivedBytes > (INBOUND_BYTES_PER_SECOND * elapsedSeconds).toInt()
        ) {
            Log.w(TAG, "Dropping over-quota live voice burst")
            return IngestResult(false, finalizeAssembly(assembly, blockStatus))
        }
        rescheduleIdle(assembly)

        var recovery: (() -> Unit)? = null
        when (val kind = packet.kind) {
            is VoiceBurstPacket.Kind.Start -> if (kind.codec != VoiceBurstCodec.AAC_LC_16K_MONO) {
                cancelAssembly(assembly)
                return IngestResult(false)
            }
            is VoiceBurstPacket.Kind.Frames -> {
                if (packet.sequence < assembly.nextSequence || packet.sequence in assembly.buffered) {
                    return IngestResult(true)
                }
                if (assembly.buffered.size >= MAX_BUFFERED_PACKETS) return IngestResult(false)
                assembly.buffered[packet.sequence] = kind.frames
                drainInOrder(assembly)
            }
            is VoiceBurstPacket.Kind.End -> {
                assembly.endTotalPackets = kind.totalDataPackets
                drainInOrder(assembly)
                recovery = finalizeIfComplete(assembly, blockStatus)
            }
            VoiceBurstPacket.Kind.Canceled -> cancelAssembly(assembly)
        }
        return IngestResult(true, recovery)
    }

    /** Swaps a finalized `voice_<burstID>.m4a` into its existing live row. */
    fun absorbFinalizedVoiceNote(message: BitchatMessage): Boolean {
        var recovery: (() -> Unit)? = null
        val absorbed = synchronized(this) {
            if (message.type != BitchatMessageType.Audio) return false
            val burstID = burstIDFromVoiceFileName(File(message.content).name) ?: return false
            val messageScope = if (message.isPrivate) LiveVoiceScope.DIRECT_MESSAGE else LiveVoiceScope.PUBLIC_MESH
            val peerID = message.senderPeerID ?: return false
            val blockStatus = AppStateStore.senderBlockStatus(peerID)
            if (blockStatus == true) {
                assemblies.values
                    .filter {
                        it.key.peerID.equals(peerID, ignoreCase = true) &&
                            it.key.scope == messageScope &&
                            it.key.burstID == burstID
                    }
                    .forEach { cancelAssembly(it, restoreNote = true, tombstonePublic = true) }
                if (messageScope == LiveVoiceScope.PUBLIC_MESH) {
                    discardFinishedPublicBurstsLocked { key ->
                        key.peerID.equals(peerID, ignoreCase = true) && key.burstID == burstID
                    }
                }
                File(message.content).delete()
                return@synchronized true
            }
            recovery = assemblies.entries.firstOrNull {
                it.key.peerID.equals(peerID, ignoreCase = true) &&
                    it.key.scope == messageScope &&
                    it.key.burstID == burstID
            }?.value?.let { finalizeAssembly(it, blockStatus) }
            pruneFinished()
            val entry = finishedBursts.entries.firstOrNull {
                it.key.peerID.equals(peerID, ignoreCase = true) &&
                    it.key.scope == messageScope &&
                    it.key.burstID == burstID
            } ?: return@synchronized false
            val finished = entry.value
            // A private note that both ends know by the same ID takes that ID, as on iOS, so
            // reactions and receipts can find it. The live bubble it replaces goes.
            val sharedID = message.id.takeIf {
                messageScope == LiveVoiceScope.DIRECT_MESSAGE &&
                    com.bitchat.android.model.PrivateMediaMessageIdentity.isStableID(it)
            }
            val replacement = message.copy(
                id = sharedID ?: finished.messageID,
                timestamp = finished.timestamp,
                sender = finished.nickname,
                senderPeerID = peerID,
                isPrivate = messageScope == LiveVoiceScope.DIRECT_MESSAGE
            )
            if (messageScope == LiveVoiceScope.DIRECT_MESSAGE) {
                AppStateStore.replacePrivateMessage(
                    peerID = peerID,
                    oldID = finished.messageID,
                    replacement = replacement,
                    forceRead = shouldMarkPrivateRead(messageScope, peerID)
                )
            } else {
                val isShown = AppStateStore.absorbPublicRecording(
                    finished.messageID, replacement.copy(id = message.id)
                )
                if (!isShown) File(message.content).delete()
            }
            finished.file.delete()
            finishedBursts.remove(entry.key)
            _events.tryEmit(LiveVoiceEvent.Absorbed(peerID, burstID, messageScope, message.content))
            true
        }
        recovery?.invoke()
        return absorbed
    }

    /**
     * Gives the live row of a group burst the identity of its finalized note, which arrives as a
     * reference to a file on a server. The row keeps playing the recording made from the stream,
     * so nothing has to be downloaded to hear it again. If parts of the stream were lost, the row
     * becomes the note instead, which can be fetched whole. Returns false if there is no such row.
     *
     * The note comes over the internet and the stream over the mesh, so the note may well arrive
     * first. A stream still coming in goes on, and its frames keep landing in the same row.
     */
    fun absorbFinalizedGroupNote(
        conversationID: String,
        message: BitchatMessage,
        onIncompleteRecovery: ((BitchatMessage) -> Unit)? = null
    ): Boolean {
        var recovery: (() -> Unit)? = null
        val absorbed = synchronized(this) {
            val burstID = groupNoteBurstID(message) ?: return false
            val peerID = message.senderPeerID ?: return false
            val key = AssemblyKey(peerID, LiveVoiceScope.GROUP, burstID, conversationID)
            assemblies[key]?.let { assembly ->
                if (assembly.note != null) return false
                assembly.note = message
                assembly.onIncompleteRecovery = onIncompleteRecovery
                val row = message.copy(
                    content = assembly.file.absolutePath, timestamp = assembly.message.timestamp
                )
                replaceLiveRow(conversationID, assembly.message.id, row)
                assembly.message = row
                publishLiveState()
                return true
            }
            pruneFinished()
            val finished = finishedBursts.remove(key) ?: return false
            val path = finished.file.absolutePath
            val row = message.copy(timestamp = finished.timestamp)
            replaceLiveRow(
                conversationID,
                finished.messageID,
                if (finished.isComplete) row.copy(content = path) else row
            )
            if (!finished.isComplete) finished.file.delete()
            _events.tryEmit(LiveVoiceEvent.Absorbed(peerID, burstID, LiveVoiceScope.GROUP, path))
            if (!finished.isComplete && onIncompleteRecovery != null) {
                recovery = { onIncompleteRecovery(row) }
            }
            true
        }
        recovery?.invoke()
        return absorbed
    }

    private fun replaceLiveRow(conversationID: String, liveID: String, row: BitchatMessage) =
        AppStateStore.replacePrivateMessage(
            peerID = conversationID,
            oldID = liveID,
            replacement = row,
            forceRead = shouldMarkPrivateRead(LiveVoiceScope.GROUP, conversationID)
        )

    private fun groupNoteBurstID(message: BitchatMessage): String? {
        if (message.type != BitchatMessageType.Audio) return null
        return burstIDFromVoiceFileName(message.mediaFileName)
    }

    /** The finalized note of this group burst, if it got here before any of the stream did. */
    private fun groupNote(key: AssemblyKey): BitchatMessage? {
        val conversationID = key.groupConversationID ?: return null
        return groupRows(conversationID).lastOrNull {
            it.wireMessageID != null && it.senderPeerID == key.peerID &&
                groupNoteBurstID(it) == key.burstID
        }
    }

    private fun groupRows(conversationID: String): List<BitchatMessage> =
        AppStateStore.privateMessages.value[conversationID].orEmpty()

    /** We are no longer in this group: stop its voices and forget them. */
    @Synchronized
    fun discardGroup(conversationID: String) {
        queuedInternetPlaybacks.removeAll { it.key.groupConversationID.equals(conversationID, ignoreCase = true) }
        assemblies.values.filter { it.key.groupConversationID.equals(conversationID, ignoreCase = true) }
            .forEach(::cancelAssembly)
        finishedBursts.keys.removeAll { it.groupConversationID.equals(conversationID, ignoreCase = true) }
        playedBursts.keys.removeAll { it.groupConversationID.equals(conversationID, ignoreCase = true) }
        silencedBursts.removeAll { it.groupConversationID.equals(conversationID, ignoreCase = true) }
        claimedInternetBursts.keys.removeAll { it.groupConversationID.equals(conversationID, ignoreCase = true) }
        stopInternetPlaybacksLocked { it.groupConversationID.equals(conversationID, ignoreCase = true) }
        publishLiveState()
    }

    /** Stops active playback and forgets pending live voice state for a blocked sender. */
    @Synchronized
    fun discardPeer(peerIDs: Collection<String>) {
        val normalizedPeerIDs = peerIDs.asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedPeerIDs.isEmpty()) return
        fun matches(peerID: String?) = peerID?.lowercase(Locale.ROOT) in normalizedPeerIDs

        queuedInternetPlaybacks.removeAll { matches(it.key.peerID) }
        claimedInternetBursts.keys.removeAll { matches(it.peerID) }
        stopInternetPlaybacksLocked { matches(it.peerID) }
        var stoppedActivePlayer = false
        assemblies.values
            .filter { matches(it.key.peerID) }
            .forEach { assembly ->
                if (assembly.player != null && assembly.player === activePlayer) {
                    stoppedActivePlayer = true
                }
                cancelAssembly(assembly, restoreNote = true, tombstonePublic = true)
            }
        // Stop buffered audio even after finalizeAssembly removed the assembly from assemblies;
        // activePlayer keeps speaker ownership until onFinished releases it and drains the queue.
        if (!stoppedActivePlayer && matches(activePlayerPeerID)) {
            activePlayer?.stop()
        }
        // Completed private and group recordings stay in conversation history; only public ones are deleted.
        discardFinishedPublicBurstsLocked { matches(it.peerID) }
        publishLiveState()
        drainQueuedInternetPlaybackLocked()
    }

    private fun discardFinishedPublicBurstsLocked(matches: (AssemblyKey) -> Boolean) {
        pruneFinished()
        finishedBursts.entries
            .filter { (key, _) -> key.scope == LiveVoiceScope.PUBLIC_MESH && matches(key) }
            .forEach { (key, finished) ->
                finishedBursts.remove(key)
                AppStateStore.removePublicMessage(finished.messageID, permanently = true)
                finished.file.delete()
            }
    }

    @Synchronized
    fun reset() {
        queuedInternetPlaybacks.clear()
        assemblies.values.toList().forEach(::cancelAssembly)
        val current = activePlayer
        activePlayer = null
        activePlayerPeerID = null
        current?.stop()
        stopInternetPlaybacksLocked()
        activeFilePlayer?.stop()
        activeFilePlayer = null
        _playbackLevel.value = 0f
        finishedBursts.clear()
        playedBursts.clear()
        silencedBursts.clear()
        claimedInternetBursts.clear()
        publishLiveState()
    }

    private fun createAssembly(
        key: AssemblyKey,
        nickname: String,
        recipientNickname: String,
        timestampMs: Long,
        note: BitchatMessage?
    ): Assembly? {
        val file = File(
            liveDirectory(),
            "voice_live_${key.burstID}_${key.peerID}_${key.fileSuffix}.aac"
        )
        file.parentFile?.mkdirs()
        file.delete()
        val output = runCatching { FileOutputStream(file) }.getOrNull() ?: return null
        val conversationID = key.privateConversationID
        val message = note?.copy(content = file.absolutePath) ?: BitchatMessage(
            id = UUID.randomUUID().toString().uppercase(),
            sender = nickname,
            content = file.absolutePath,
            type = BitchatMessageType.Audio,
            timestamp = Date(timestampMs),
            isPrivate = conversationID != null,
            recipientNickname = recipientNickname.takeIf { conversationID != null },
            senderPeerID = key.peerID
        )
        if (conversationID != null) {
            val isRead = shouldMarkPrivateRead(key.scope, conversationID)
            if (note != null) AppStateStore.upsertPrivateMessage(conversationID, message, isRead)
            else AppStateStore.addPrivateMessage(conversationID, message, isRead)
        } else {
            AppStateStore.addPublicMessage(message, isLive = true)
        }
        val player = if (canAutoplay(key, senderAlreadyChecked = true)) {
            stopInternetPlaybacksLocked()
            val previous = activePlayer
            activePlayer = null
            activePlayerPeerID = null
            previous?.stop()
            lateinit var created: LivePlaybackHandle
            // Only the newest player may drive the level; a superseded one finishing late
            // must not zero the meter under the voice now playing.
            val onLevel: (Float) -> Unit = { level ->
                if (activePlayer === created) _playbackLevel.value = level
            }
            val onFinished: () -> Unit = {
                synchronized(this@LiveVoiceManager) {
                    if (activePlayer === created) {
                        activePlayer = null
                        activePlayerPeerID = null
                        _playbackLevel.value = 0f
                        drainQueuedInternetPlaybackLocked()
                    }
                }
            }
            created = livePlayerFactoryForTest?.invoke(onLevel, onFinished)
                ?: PttAudioPlayer(onLevel, onFinished)
            activePlayer = created
            activePlayerPeerID = key.peerID
            created
        } else null
        return Assembly(key, nickname, message, file, output, System.currentTimeMillis(), player)
            .also { it.note = note }
    }

    private fun drainInOrder(assembly: Assembly) {
        while (true) {
            val frames = assembly.buffered.remove(assembly.nextSequence)
            if (frames != null) {
                frames.forEach { frame ->
                    runCatching { assembly.output.write(AdtsFramer.frame(frame)) }
                }
                runCatching { assembly.output.flush() }
                assembly.deliveredFrames += frames.size
                assembly.deliveredPackets++
                assembly.player?.enqueue(frames)
                assembly.nextSequence = (assembly.nextSequence + 1) and 0xFFFF
                assembly.gapJob?.cancel()
                assembly.gapJob = null
                continue
            }
            if (assembly.buffered.isNotEmpty() && assembly.gapJob == null) {
                val key = assembly.key
                assembly.gapJob = scope.launch {
                    delay(GAP_SKIP_MS)
                    val recovery = synchronized(this@LiveVoiceManager) {
                        val current = assemblies[key] ?: return@synchronized null
                        if (current !== assembly) return@synchronized null
                        val blockStatus = AppStateStore.senderBlockStatus(current.key.peerID)
                        if (blockStatus != false) {
                            cancelAssembly(
                                current,
                                restoreNote = true,
                                tombstonePublic = blockStatus == true
                            )
                            return@synchronized null
                        }
                        current.buffered.firstKey()?.let { skipGap(current, it) }
                        current.gapJob = null
                        drainInOrder(current)
                        finalizeIfComplete(current, blockStatus)
                    }
                    recovery?.invoke()
                }
            }
            return
        }
    }

    private fun finalizeIfComplete(assembly: Assembly, blockStatus: Boolean?): (() -> Unit)? {
        val total = assembly.endTotalPackets ?: return null
        return if (assembly.nextSequence > total) finalizeAssembly(assembly, blockStatus) else null
    }

    private fun finalizeAssembly(assembly: Assembly): (() -> Unit)? {
        if (assemblies[assembly.key] !== assembly) return null
        return finalizeAssembly(assembly, AppStateStore.senderBlockStatus(assembly.key.peerID))
    }

    private fun finalizeAssembly(assembly: Assembly, blockStatus: Boolean?): (() -> Unit)? {
        if (assemblies[assembly.key] !== assembly) return null
        if (blockStatus != false) {
            cancelAssembly(
                assembly,
                restoreNote = true,
                tombstonePublic = blockStatus == true
            )
            return null
        }
        if (assemblies.remove(assembly.key) == null) return null
        assembly.idleJob?.cancel()
        assembly.gapJob?.cancel()
        while (assembly.buffered.isNotEmpty()) {
            skipGap(assembly, assembly.buffered.firstKey())
            drainInOrder(assembly)
            if (assembly.gapJob != null) {
                assembly.gapJob?.cancel()
                assembly.gapJob = null
            }
        }
        runCatching { assembly.output.close() }
        assembly.player?.finishAfterDrain()
        val missingPackets = assembly.endTotalPackets
            ?.let { total -> (total - assembly.deliveredPackets).coerceAtLeast(assembly.missingPackets) }
            ?: assembly.missingPackets
        val note = assembly.note
        if (assembly.deliveredFrames == 0) {
            val restoredNote = if (note != null) showNote(assembly, note) else null
            if (note == null) removeBubble(assembly)
            assembly.file.delete()
            publishLiveState()
            queueDownloadedNoteLocked(assembly)
            drainQueuedInternetPlaybackLocked()
            val callback = assembly.onIncompleteRecovery
            return if (restoredNote != null && callback != null) {
                { callback(restoredNote) }
            } else {
                null
            }
        }
        val fallback = File(
            assembly.file.parentFile,
            "voice_${assembly.key.burstID}_${assembly.key.peerID}_${assembly.key.fileSuffix}.aac"
        )
        fallback.delete()
        val isComplete = assembly.endTotalPackets != null && missingPackets == 0
        if (isComplete) recordPlayed(assembly.key)
        val keepsRecording = note == null || (isComplete && showsRecording(assembly))
        val restoredNote = if (note != null && !keepsRecording) showNote(assembly, note) else null
        if (assembly.file.renameTo(fallback)) assembly.file = fallback
        val finalizedMessage = assembly.message.copy(content = assembly.file.absolutePath)
        val conversationID = assembly.key.privateConversationID
        if (conversationID != null) {
            if (keepsRecording) AppStateStore.upsertPrivateMessage(
                conversationID,
                finalizedMessage,
                shouldMarkPrivateRead(assembly.key.scope, conversationID)
            )
        } else {
            val isShown = AppStateStore.upsertPublicMessage(finalizedMessage)
            if (!isShown) assembly.file.delete()
        }
        pruneFinished()
        if (note == null) finishedBursts[assembly.key] = FinishedBurst(
            key = assembly.key,
            messageID = assembly.message.id,
            nickname = assembly.nickname,
            file = assembly.file,
            timestamp = assembly.message.timestamp,
            expiresAtMs = System.currentTimeMillis() + FINISHED_TTL_MS,
            dataPackets = assembly.deliveredPackets,
            frames = assembly.deliveredFrames,
            bytes = assembly.receivedBytes,
            isComplete = isComplete
        )
        _events.tryEmit(
            LiveVoiceEvent.Finished(
                assembly.key.peerID,
                assembly.key.burstID,
                assembly.key.scope,
                assembly.deliveredPackets,
                assembly.deliveredFrames,
                assembly.receivedBytes,
                assembly.endTotalPackets,
                missingPackets,
                assembly.file.absolutePath
            )
        )
        if (note != null) {
            _events.tryEmit(
                LiveVoiceEvent.Absorbed(
                    assembly.key.peerID, assembly.key.burstID, assembly.key.scope,
                    assembly.file.absolutePath
                )
            )
            if (!keepsRecording) assembly.file.delete()
        }
        publishLiveState()
        if (!isComplete) queueDownloadedNoteLocked(assembly)
        drainQueuedInternetPlaybackLocked()
        val callback = assembly.onIncompleteRecovery
        return if (restoredNote != null && callback != null) {
            { callback(restoredNote) }
        } else {
            null
        }
    }

    /** The stream lost parts of the burst, but its whole recording is already here. */
    private fun queueDownloadedNoteLocked(assembly: Assembly) {
        val file = assembly.downloadedNote ?: return
        enqueueInternetPlaybackLocked(assembly.key, assembly.nickname, file)
    }

    /** Turns the row back into the note that can be fetched whole, unless that already happened. */
    private fun showNote(assembly: Assembly, note: BitchatMessage): BitchatMessage? {
        if (!showsRecording(assembly)) return null
        val conversationID = requireNotNull(assembly.key.groupConversationID)
        val restored = note.copy(timestamp = assembly.message.timestamp)
        AppStateStore.upsertPrivateMessage(
            conversationID,
            restored,
            shouldMarkPrivateRead(assembly.key.scope, conversationID)
        )
        return restored
    }

    /** Whether the row still plays the recording this assembly is writing. */
    private fun showsRecording(assembly: Assembly): Boolean =
        groupRows(requireNotNull(assembly.key.groupConversationID))
            .any { it.id == assembly.message.id && it.content == assembly.message.content }

    private fun cancelAssembly(
        assembly: Assembly,
        restoreNote: Boolean = false,
        tombstonePublic: Boolean = false
    ) {
        if (assemblies.remove(assembly.key) == null) return
        assembly.idleJob?.cancel()
        assembly.gapJob?.cancel()
        assembly.player?.stop()
        runCatching { assembly.output.close() }
        val note = assembly.note
        if (restoreNote && note != null) {
            showNote(assembly, note)
        } else {
            removeBubble(assembly, tombstonePublic)
        }
        assembly.file.delete()
        _events.tryEmit(
            LiveVoiceEvent.Canceled(assembly.key.peerID, assembly.key.burstID, assembly.key.scope)
        )
        publishLiveState()
        drainQueuedInternetPlaybackLocked()
    }

    private fun skipGap(assembly: Assembly, nextAvailableSequence: Int) {
        val distance = (nextAvailableSequence - assembly.nextSequence) and 0xFFFF
        if (distance in 1..0x7FFF) assembly.missingPackets += distance
        assembly.nextSequence = nextAvailableSequence
    }

    private fun removeBubble(assembly: Assembly, tombstonePublic: Boolean = false) {
        if (assembly.key.privateConversationID != null) {
            AppStateStore.removePrivateMessage(assembly.message.id)
        } else {
            AppStateStore.removePublicMessage(assembly.message.id, permanently = tombstonePublic)
        }
    }

    private fun rescheduleIdle(assembly: Assembly) {
        assembly.idleJob?.cancel()
        val key = assembly.key
        assembly.idleJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            val recovery = synchronized(this@LiveVoiceManager) {
                assemblies[key]?.let(::finalizeAssembly)
            }
            recovery?.invoke()
        }
    }

    private fun publishLiveState() {
        _liveMessageIDs.value = assemblies.values.mapTo(linkedSetOf()) { it.message.id }
        val meshTalkers = assemblies.values.map {
            LiveTalker(
                peerID = it.key.peerID,
                nickname = it.nickname,
                scope = it.key.scope,
                groupConversationID = it.key.groupConversationID,
                transport = LiveVoiceTransport.MESH
            )
        }
        val internetTalkers = activeInternetPlaybacks.values.map {
            LiveTalker(
                peerID = it.key.peerID,
                nickname = it.nickname,
                scope = it.key.scope,
                groupConversationID = it.key.groupConversationID,
                transport = LiveVoiceTransport.INTERNET
            )
        }
        _activeTalkers.value = meshTalkers + internetTalkers
        _activePublicTalker.value = assemblies.values
            .firstOrNull { it.key.scope == LiveVoiceScope.PUBLIC_MESH }
            ?.nickname
    }

    private fun internetGroupKey(
        peerID: String,
        conversationID: String,
        burstID: String
    ): AssemblyKey = AssemblyKey(peerID, LiveVoiceScope.GROUP, burstID.lowercase(), conversationID)

    private fun stopInternetPlaybacksLocked(predicate: (AssemblyKey) -> Boolean = { true }) {
        val toStop = activeInternetPlaybacks.entries.filter { predicate(it.key) }
        if (toStop.isEmpty()) return
        toStop.forEach { (key, playback) ->
            activeInternetPlaybacks.remove(key)
            if (activeFilePlayer === playback.player) {
                activeFilePlayer = null
                _playbackLevel.value = 0f
            }
            playback.player.stop()
        }
    }

    private fun prunePlayed() {
        val now = System.currentTimeMillis()
        playedBursts.entries.removeAll { it.value <= now }
        while (playedBursts.size > PLAYED_CAP) {
            val oldest = playedBursts.minByOrNull { it.value }?.key ?: break
            playedBursts.remove(oldest)
        }
    }

    private fun recordPlayed(key: AssemblyKey) {
        prunePlayed()
        while (playedBursts.size >= PLAYED_CAP) {
            val oldest = playedBursts.minByOrNull { it.value }?.key ?: break
            playedBursts.remove(oldest)
        }
        playedBursts[key] = System.currentTimeMillis() + FINISHED_TTL_MS
    }

    private fun pruneFinished() {
        val now = System.currentTimeMillis()
        finishedBursts.entries.removeAll { it.value.expiresAtMs <= now }
        while (finishedBursts.size >= FINISHED_CAP) {
            val oldest = finishedBursts.minByOrNull { it.value.expiresAtMs }?.key ?: break
            finishedBursts.remove(oldest)
        }
    }

    private fun canAutoplay(key: AssemblyKey, senderAlreadyChecked: Boolean = false): Boolean =
        LiveVoicePreferences.isEnabled(context) && appForeground && key !in silencedBursts &&
            (senderAlreadyChecked || AppStateStore.senderBlockStatus(key.peerID) == false) &&
            isAudible(key.scope, key.privateConversationID)

    private fun isAudible(scope: LiveVoiceScope, conversationID: String?): Boolean {
        val tuned = tunedScope ?: return isVisible(scope, conversationID)
        return tuned == scope && (scope == LiveVoiceScope.PUBLIC_MESH ||
            tunedPeerID.equals(conversationID, ignoreCase = true))
    }

    private fun isVisible(scope: LiveVoiceScope, conversationID: String?): Boolean =
        appForeground &&
            visibleScope == scope &&
            (scope == LiveVoiceScope.PUBLIC_MESH || visiblePeerID == conversationID)

    /**
     * Separate from [isVisible]/[isAudible]: audio may keep playing on Info/Shared Media pages,
     * while private messages are only marked read when the thread or tuned walkie is active.
     */
    private fun shouldMarkPrivateRead(scope: LiveVoiceScope, conversationID: String): Boolean =
        AppStateStore.isViewingPrivateConversation(conversationID) ||
            (appForeground && tunedScope == scope && tunedPeerID.equals(conversationID, ignoreCase = true))

    private fun liveDirectory(): File = File(context.cacheDir, "files/incoming").apply { mkdirs() }
}
