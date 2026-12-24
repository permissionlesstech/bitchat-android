package com.bitchat.android.features.voice

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.bitchat.android.mesh.GroupVoiceRoute
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Shared phone/Wear receiver: bounded assembly, live playback, bubble state and note absorption.
 *
 * The one lock of the live voice classes is this object. It is taken before that of
 * [AppStateStore], never the other way round.
 */
class LiveVoiceManager private constructor(private val context: Context) {
    companion object {
        // The manager constructor immediately narrows this to context.applicationContext.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: LiveVoiceManager? = null

        fun getInstance(context: Context): LiveVoiceManager = instance ?: synchronized(this) {
            instance ?: LiveVoiceManager(context.applicationContext).also { instance = it }
        }

        fun burstIDFromVoiceFileName(fileName: String): String? = VoiceBurstFileName.burstID(fileName)

        /**
         * The name a recorded voice note is sent under. A live burst keeps its own, so the
         * receiver swaps it for the stream it already played and both ends derive the same
         * message ID; any other note gets a fresh unique name.
         */
        fun outgoingVoiceNoteName(localFileName: String): String =
            VoiceBurstFileName.outgoingNote(localFileName)
    }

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

    @VisibleForTesting
    var filePlayerFactoryForTest:
        ((File, (Float) -> Unit, (Boolean, Long) -> Unit) -> WalkiePlaybackHandle)? = null

    @VisibleForTesting
    var livePlayerFactoryForTest: (((Float) -> Unit, () -> Unit) -> LivePlaybackHandle)? = null

    @VisibleForTesting
    var clockForTest: (() -> Long)? = null

    private fun nowMs(): Long = clockForTest?.invoke() ?: System.currentTimeMillis()

    private val audibility = VoiceAudibility(context)
    private val history = VoiceBurstHistory()
    private val rows = LiveVoiceRows(audibility)
    private val livePlayer = LiveBurstPlayer(
        lock = this,
        level = _playbackLevel,
        createPlayer = { onLevel, onFinished ->
            livePlayerFactoryForTest?.invoke(onLevel, onFinished) ?: PttAudioPlayer(onLevel, onFinished)
        },
        onPlayedOut = ::playNextInternetBurst
    )
    private val internet = InternetBurstPlayer(
        lock = this,
        audibility = audibility,
        history = history,
        level = _playbackLevel,
        events = _events,
        nowMs = ::nowMs,
        createPlayer = { file, onLevel, onFinished ->
            filePlayerFactoryForTest?.invoke(file, onLevel, onFinished) ?: WalkieFilePlayer(file, onLevel, onFinished)
        },
        isArrivingLive = ::isArrivingLive,
        isLiveVoiceHeard = ::isLiveVoiceHeard,
        onPlayingChanged = ::publishLiveState
    )
    private val receiver = LiveVoiceReceiver(
        lock = this,
        directory = ::liveDirectory,
        audibility = audibility,
        history = history,
        rows = rows,
        livePlayer = livePlayer,
        internet = internet,
        events = _events,
        onAssembliesChanged = ::publishLiveState
    )

    init {
        liveDirectory().listFiles()
            ?.filter { VoiceBurstFileName.isPartial(it.name) }
            ?.forEach { it.delete() }
        onHeadphonesRemoved(context, ::silenceCurrentVoices)
    }

    private fun playNextInternetBurst() {
        internet.playNext()
    }

    private fun isArrivingLive(key: VoiceBurstKey): Boolean = receiver.assembly(key) != null

    private fun isLiveVoiceHeard(): Boolean =
        livePlayer.isBusy || receiver.arriving.any { it.player != null && audibility.isAudible(it.key) }

    fun setAppForeground(foreground: Boolean) {
        audibility.appForeground = foreground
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
        audibility.silence(receiver.arrivingKeys + internet.pending)
        stopPlayingLocked()
    }

    private fun stopPlayingLocked() {
        livePlayer.stop()
        receiver.mute()
        internet.stop()
        internet.dropClaims()
        internet.dropQueued()
        _playbackLevel.value = 0f
        publishLiveState()
    }

    @Synchronized
    fun showPublicMesh() {
        audibility.show(LiveVoiceScope.PUBLIC_MESH, null)
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun showDirectMessage(peerID: String) {
        audibility.show(LiveVoiceScope.DIRECT_MESSAGE, peerID)
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun showGroup(conversationID: String) {
        audibility.show(LiveVoiceScope.GROUP, conversationID)
        stopInaudibleInternetPlaybacksLocked()
    }

    /**
     * While the phone's walkie-talkie is open it is tuned to one channel, and that channel, not
     * the conversation behind it, decides which new live bursts play aloud. [peerID] is the mesh
     * peer for a DM, the conversation ID for a group, and ignored for `#mesh`.
     */
    @Synchronized
    fun tuneWalkie(scope: LiveVoiceScope, peerID: String?) {
        audibility.tune(scope, peerID)
        stopInaudibleInternetPlaybacksLocked()
    }

    /** The walkie-talkie closed: autoplay follows the visible conversation again. */
    @Synchronized
    fun clearWalkieTuning() {
        audibility.clearTuning()
        stopInaudibleInternetPlaybacksLocked()
    }

    @Synchronized
    fun clearVisibleConversation() {
        audibility.show(null, null)
        stopInaudibleInternetPlaybacksLocked()
    }

    private fun stopInaudibleInternetPlaybacksLocked() {
        internet.stopInaudible()
        publishLiveState()
    }

    @Synchronized
    fun isWalkieTunedToGroup(conversationID: String): Boolean = audibility.isTunedToGroup(conversationID)

    @Synchronized
    fun canAutoplayInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ): Boolean {
        if (!audibility.isListening) return false
        if (!audibility.isAudible(LiveVoiceScope.GROUP, conversationID)) return false
        history.pruneFinished()
        history.prunePlayed()
        val key = internetGroupKey(peerID, conversationID, burstID)
        return !isArrivingLive(key) &&
            history.finished(key)?.isComplete != true &&
            !history.wasPlayed(key) &&
            !audibility.isSilenced(key) &&
            internet.isUnclaimed(key)
    }

    @Synchronized
    fun claimInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ): Boolean {
        if (!canAutoplayInternetGroupBurst(peerID, conversationID, burstID)) return false
        internet.claim(internetGroupKey(peerID, conversationID, burstID))
        return true
    }

    @Synchronized
    fun releaseInternetGroupBurst(
        peerID: String,
        conversationID: String,
        burstID: String
    ) {
        internet.releaseClaim(internetGroupKey(peerID, conversationID, burstID))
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
        val key = internetGroupKey(peerID, conversationID, burstID)
        val held = internet.redeemClaim(key)
        if (requireClaim && !held) return false
        history.pruneFinished()
        history.prunePlayed()
        receiver.assembly(key)?.let { assembly ->
            if (file.isFile) assembly.downloadedNote = file
            return false
        }
        return internet.play(key, nickname, file)
    }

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
            val key = VoiceBurstKey(peerID, scope, VoiceBurstPacket.burstIDHex(packet.burstID))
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
            val key = VoiceBurstKey(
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
        key: VoiceBurstKey,
        nickname: String,
        recipientNickname: String,
        packet: VoiceBurstPacket,
        payloadSize: Int,
        timestampMs: Long
    ): LiveVoiceIngestResult =
        if (LiveVoicePreferences.isEnabled(context)) {
            receiver.ingest(key, nickname, recipientNickname, packet, payloadSize, timestampMs)
        } else {
            LiveVoiceIngestResult(true)
        }

    /** Swaps a finalized `voice_<burstID>.m4a` into its existing live row. */
    fun absorbFinalizedVoiceNote(message: BitchatMessage): Boolean {
        var recovery: (() -> Unit)? = null
        val absorbed = synchronized(this) {
            if (message.type != BitchatMessageType.Audio) return false
            val burstID = burstIDFromVoiceFileName(File(message.content).name) ?: return false
            val messageScope = if (message.isPrivate) LiveVoiceScope.DIRECT_MESSAGE else LiveVoiceScope.PUBLIC_MESH
            val peerID = message.senderPeerID ?: return false
            val key = VoiceBurstKey(peerID, messageScope, burstID)
            recovery = receiver.assembly(key)?.let(receiver::finish)
            history.pruneFinished()
            val finished = history.finished(key) ?: return@synchronized false
            rows.replaceWithNote(finished, message)
            finished.file.delete()
            history.removeFinished(key)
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
            val burstID = rows.groupNoteBurstID(message) ?: return false
            val peerID = message.senderPeerID ?: return false
            val key = VoiceBurstKey(peerID, LiveVoiceScope.GROUP, burstID, conversationID)
            receiver.assembly(key)?.let { assembly ->
                if (assembly.note != null) return false
                assembly.note = message
                assembly.onIncompleteRecovery = onIncompleteRecovery
                val row = message.copy(
                    content = assembly.file.absolutePath, timestamp = assembly.message.timestamp
                )
                rows.replaceInGroup(conversationID, assembly.message.id, row)
                assembly.message = row
                publishLiveState()
                return true
            }
            history.pruneFinished()
            val finished = history.removeFinished(key) ?: return false
            val path = finished.file.absolutePath
            val row = message.copy(timestamp = finished.timestamp)
            rows.replaceInGroup(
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

    /** We are no longer in this group: stop its voices and forget them. */
    @Synchronized
    fun discardGroup(conversationID: String) {
        internet.dropQueued { it.isInGroup(conversationID) }
        receiver.cancelAll { it.isInGroup(conversationID) }
        history.forgetGroup(conversationID)
        audibility.forgetSilencedInGroup(conversationID)
        internet.dropClaims { it.isInGroup(conversationID) }
        internet.stop { it.isInGroup(conversationID) }
        publishLiveState()
    }

    @Synchronized
    fun reset() {
        internet.dropQueued()
        receiver.cancelAll()
        livePlayer.stop()
        internet.stopPlayer()
        _playbackLevel.value = 0f
        history.clear()
        audibility.forgetSilenced()
        internet.dropClaims()
        publishLiveState()
    }

    private fun publishLiveState() {
        _liveMessageIDs.value = receiver.arriving.mapTo(linkedSetOf()) { it.message.id }
        val meshTalkers = receiver.arriving.map {
            LiveTalker(
                peerID = it.key.peerID,
                nickname = it.nickname,
                scope = it.key.scope,
                groupConversationID = it.key.groupConversationID,
                transport = LiveVoiceTransport.MESH
            )
        }
        val internetTalkers = internet.playing.map {
            LiveTalker(
                peerID = it.key.peerID,
                nickname = it.nickname,
                scope = it.key.scope,
                groupConversationID = it.key.groupConversationID,
                transport = LiveVoiceTransport.INTERNET
            )
        }
        _activeTalkers.value = meshTalkers + internetTalkers
        _activePublicTalker.value = receiver.arriving
            .firstOrNull { it.key.scope == LiveVoiceScope.PUBLIC_MESH }
            ?.nickname
    }

    private fun internetGroupKey(
        peerID: String,
        conversationID: String,
        burstID: String
    ): VoiceBurstKey = VoiceBurstKey(peerID, LiveVoiceScope.GROUP, burstID.lowercase(), conversationID)

    private fun liveDirectory(): File = File(context.cacheDir, "files/incoming").apply { mkdirs() }
}
