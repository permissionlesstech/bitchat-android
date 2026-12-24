package com.bitchat.android.features.voice

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** A downloaded group burst that is playing aloud. */
internal class InternetPlayback(
    val key: VoiceBurstKey,
    val nickname: String,
    val player: WalkiePlaybackHandle
)

/**
 * Plays group bursts that came over the internet as downloaded clips, one after the other and never
 * over a live voice. Functions are called with [lock] held.
 */
internal class InternetBurstPlayer(
    private val lock: Any,
    private val audibility: VoiceAudibility,
    private val history: VoiceBurstHistory,
    private val level: MutableStateFlow<Float>,
    private val events: MutableSharedFlow<LiveVoiceEvent>,
    private val nowMs: () -> Long,
    private val createPlayer: (File, (Float) -> Unit, (Boolean, Long) -> Unit) -> WalkiePlaybackHandle,
    /** Whether this burst is coming in over the mesh right now. */
    private val isArrivingLive: (VoiceBurstKey) -> Boolean,
    /** A live burst is playing aloud, or its last buffered words are. */
    private val isLiveVoiceHeard: () -> Boolean,
    private val onPlayingChanged: () -> Unit
) {
    private class QueuedPlayback(
        val key: VoiceBurstKey,
        val nickname: String,
        val file: File,
        val expiresAtMs: Long
    )

    /** Bursts whose internet copy is being downloaded to play aloud, and when that stops being timely. */
    private val claimedBursts = linkedMapOf<VoiceBurstKey, Long>()
    private val activePlaybacks = linkedMapOf<VoiceBurstKey, InternetPlayback>()
    private val queuedPlaybacks = ArrayDeque<QueuedPlayback>()
    @Volatile private var activePlayer: WalkiePlaybackHandle? = null

    val playing: Collection<InternetPlayback> get() = activePlaybacks.values

    /** Every burst that is playing, about to be downloaded for playing, or waiting its turn. */
    val pending: Set<VoiceBurstKey>
        get() = activePlaybacks.keys + claimedBursts.keys + queuedPlaybacks.map { it.key }

    fun isPlaying(key: VoiceBurstKey): Boolean = key in activePlaybacks

    /** Whether nobody has played, claimed or queued this burst yet. */
    fun isUnclaimed(key: VoiceBurstKey): Boolean {
        if ((claimedBursts[key] ?: 0L) > nowMs()) return false
        if (key in activePlaybacks) return false
        return queuedPlaybacks.none { it.key == key }
    }

    fun claim(key: VoiceBurstKey) {
        claimedBursts[key] = nowMs() + CLAIM_TTL_MS
    }

    fun releaseClaim(key: VoiceBurstKey) {
        claimedBursts.remove(key)
    }

    /** Gives up the claim and says whether it still held. */
    fun redeemClaim(key: VoiceBurstKey): Boolean {
        val claimedUntilMs = claimedBursts.remove(key)
        return claimedUntilMs != null && claimedUntilMs > nowMs()
    }

    /** Plays the clip, now or after what is on the speaker. Returns false if it won't play. */
    fun play(key: VoiceBurstKey, nickname: String, file: File): Boolean {
        if (!isPlayable(key, file)) return false
        // Never cut off a voice that is already playing; delayed clips wait for their turn.
        if (isLiveVoiceHeard() || activePlaybacks.isNotEmpty()) {
            enqueue(key, nickname, file)
            return true
        }
        return start(key, nickname, file)
    }

    private fun isPlayable(key: VoiceBurstKey, file: File): Boolean =
        file.isFile &&
            history.finished(key)?.isComplete != true &&
            !history.wasPlayed(key) &&
            key !in activePlaybacks &&
            audibility.canAutoplay(key)

    fun enqueue(key: VoiceBurstKey, nickname: String, file: File) {
        val now = nowMs()
        queuedPlaybacks.removeAll { it.expiresAtMs <= now }
        if (queuedPlaybacks.any { it.key == key }) return
        while (queuedPlaybacks.size >= MAX_QUEUED_PLAYBACKS) {
            queuedPlaybacks.removeFirst()
        }
        queuedPlaybacks.addLast(
            QueuedPlayback(
                key = key,
                nickname = nickname,
                file = file,
                expiresAtMs = now + QUEUED_TTL_MS
            )
        )
    }

    /** Starts the next clip that waits, if the speaker is free. */
    fun playNext() {
        if (isLiveVoiceHeard() || activePlaybacks.isNotEmpty()) return
        val now = nowMs()
        history.pruneFinished()
        history.prunePlayed()
        while (queuedPlaybacks.isNotEmpty()) {
            val next = queuedPlaybacks.removeFirst()
            if (next.expiresAtMs <= now) continue
            if (isArrivingLive(next.key) || !isPlayable(next.key, next.file)) continue
            if (start(next.key, next.nickname, next.file)) return
        }
    }

    private fun start(key: VoiceBurstKey, nickname: String, file: File): Boolean {
        val conversationID = key.groupConversationID ?: return false
        history.recordPlayed(key)
        stop()
        level.value = 0f

        fun emitPlayed(durationMs: Long) {
            events.tryEmit(
                LiveVoiceEvent.InternetPlayed(
                    peerID = key.peerID,
                    burstID = key.burstID,
                    scope = LiveVoiceScope.GROUP,
                    conversationID = conversationID,
                    path = file.absolutePath,
                    durationMs = durationMs
                )
            )
        }

        val createdRef = AtomicReference<WalkiePlaybackHandle?>(null)
        var finishedBeforeInit = false
        var earlyFinish: Pair<Boolean, Long>? = null
        val onLevel: (Float) -> Unit = { value ->
            val current = createdRef.get()
            if (current != null && activePlayer === current) {
                level.value = value
            }
        }
        val onFinished: (Boolean, Long) -> Unit = { completedNormally, durationMs ->
            synchronized(lock) {
                val current = createdRef.get()
                if (current == null) {
                    finishedBeforeInit = true
                    earlyFinish = completedNormally to durationMs
                    return@synchronized
                }
                // Whoever stops a player takes it off the list first, so this one ended by itself.
                val endedByItself = activePlaybacks[key]?.player === current
                if (endedByItself) activePlaybacks.remove(key)
                if (activePlayer === current) {
                    activePlayer = null
                    level.value = 0f
                }
                onPlayingChanged()
                if (completedNormally) emitPlayed(durationMs)
                // An unplayable clip must not hold up the ones behind it.
                if (endedByItself) playNext()
            }
        }
        val player = createPlayer(file, onLevel, onFinished)
        createdRef.set(player)
        events.tryEmit(LiveVoiceEvent.Started(key.peerID, key.burstID, LiveVoiceScope.GROUP))
        if (finishedBeforeInit) {
            val (completedNormally, durationMs) = earlyFinish!!
            onPlayingChanged()
            if (completedNormally) emitPlayed(durationMs)
            playNext()
        } else {
            activePlayer = player
            activePlaybacks[key] = InternetPlayback(key, nickname, player)
            onPlayingChanged()
        }
        return true
    }

    fun stop(predicate: (VoiceBurstKey) -> Boolean = { true }) {
        val toStop = activePlaybacks.entries.filter { predicate(it.key) }
        if (toStop.isEmpty()) return
        toStop.forEach { (key, playback) ->
            activePlaybacks.remove(key)
            if (activePlayer === playback.player) {
                activePlayer = null
                level.value = 0f
            }
            playback.player.stop()
        }
    }

    /** Stops the player even if no playback is on record for it. */
    fun stopPlayer() {
        stop()
        activePlayer?.stop()
        activePlayer = null
    }

    fun stopInaudible() {
        stop { !audibility.isAudible(it) }
        dropClaims { !audibility.isAudible(it) }
        dropQueued { !audibility.isAudible(it) }
    }

    fun dropClaims(predicate: (VoiceBurstKey) -> Boolean = { true }) {
        claimedBursts.keys.removeAll { predicate(it) }
    }

    fun dropQueued(predicate: (VoiceBurstKey) -> Boolean = { true }) {
        queuedPlaybacks.removeAll { predicate(it.key) }
    }

    private companion object {
        const val MAX_QUEUED_PLAYBACKS = 4
        const val QUEUED_TTL_MS = 45_000L
        /** How long a fresh clip may take to download and still play aloud by itself. */
        const val CLAIM_TTL_MS = 60_000L
    }
}
