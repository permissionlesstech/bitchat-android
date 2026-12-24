package com.bitchat.android.mesh.peer

import com.bitchat.android.model.PeerInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Offline verified peer identities retained up to 6 hours so departed senders' public messages
 * can be cryptographically verified without re-introducing ghost online peers.
 *
 * Reads are lock-free. Functions named `...Locked` expect the caller to hold the monitor of the
 * owning [PeerManager].
 */
internal class HistoricalPeerStore(
    private val clockMs: () -> Long,
    private val monoClockMs: () -> Long,
    private val livePeer: (peerID: String) -> PeerInfo?,
    private val onRecorded: () -> Unit
) {
    private data class Entry(
        val info: PeerInfo,
        val announcedAtMs: Long,
        val fromLivePeer: Boolean,
        val recordedAtMonoMs: Long,
        val insertSeq: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private var insertSeq: Long = 0L

    fun isEmpty(): Boolean = entries.isEmpty()

    fun remove(peerID: String) {
        entries.remove(peerID)
    }

    fun clear() {
        entries.clear()
    }

    /** Drops an identity that a newer verified announcement of the same peer contradicts. */
    fun removeIfKeysDiffer(peerID: String, noisePublicKey: ByteArray, signingPublicKey: ByteArray) {
        val staleHistorical = entries[peerID]
        if (staleHistorical != null && (
            !staleHistorical.info.signingPublicKey.contentEquals(signingPublicKey) ||
            !staleHistorical.info.noisePublicKey.contentEquals(noisePublicKey)
        )) {
            entries.remove(peerID, staleHistorical)
        }
    }

    fun recordLocked(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        announcedAtMs: Long,
        fromLivePeer: Boolean,
        forceReplace: Boolean
    ): Boolean {
        if (peerID == "unknown") return false
        val now = clockMs()
        if (announcedAtMs > now + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS ||
            announcedAtMs < now - HISTORICAL_PEER_MAX_AGE_MS
        ) {
            return false
        }

        if (!forceReplace) {
            val active = livePeer(peerID)
            if (active?.noisePublicKey != null && !active.noisePublicKey!!.contentEquals(noisePublicKey)) {
                return false
            }
            if (active?.signingPublicKey != null && !active.signingPublicKey!!.contentEquals(signingPublicKey)) {
                return false
            }
        }

        val monoNow = monoClockMs()
        val existing = entries[peerID]?.takeUnless { entry ->
            val expired = (now - entry.announcedAtMs) > HISTORICAL_PEER_MAX_AGE_MS ||
                (!entry.fromLivePeer && (monoNow - entry.recordedAtMonoMs) > UNREFERENCED_HISTORICAL_PEER_GRACE_MS)
            if (expired) {
                entries.remove(peerID, entry)
            }
            expired
        }
        if (existing != null && !forceReplace) {
            if (existing.info.noisePublicKey != null &&
                !existing.info.noisePublicKey!!.contentEquals(noisePublicKey)
            ) {
                return false
            }
            if (existing.info.signingPublicKey != null &&
                !existing.info.signingPublicKey!!.contentEquals(signingPublicKey)
            ) {
                return false
            }
            if (announcedAtMs < existing.announcedAtMs) {
                if (fromLivePeer && !existing.fromLivePeer) {
                    entries[peerID] = existing.copy(fromLivePeer = true)
                    trimLocked()
                }
                return entries[peerID]?.info?.signingPublicKey?.contentEquals(signingPublicKey) == true
            }
        }

        val effectiveFromLivePeer = fromLivePeer || (existing != null && !forceReplace && existing.fromLivePeer)
        if (!effectiveFromLivePeer && existing == null) {
            val promotedCount = entries.values.count { it.fromLivePeer }
            if (promotedCount >= MAX_HISTORICAL_PEERS) {
                return false
            }
        }

        val noiseCopy = noisePublicKey.copyOf()
        val signingCopy = signingPublicKey.copyOf()
        val entryRecordedAtMonoMs = if (existing != null && !forceReplace) existing.recordedAtMonoMs else monoNow
        val entryInsertSeq = if (existing != null && !forceReplace) existing.insertSeq else ++insertSeq
        entries[peerID] = Entry(
            info = PeerInfo(
                id = peerID,
                nickname = nickname,
                isConnected = false,
                isDirectConnection = false,
                noisePublicKey = noiseCopy,
                signingPublicKey = signingCopy,
                isVerifiedNickname = true,
                lastSeen = announcedAtMs,
                capabilities = null,
                hasVerifiedAnnouncement = true,
                verifiedAnnouncementNoisePublicKey = noiseCopy.copyOf(),
                bridgeGeohash = null
            ),
            announcedAtMs = announcedAtMs,
            fromLivePeer = effectiveFromLivePeer,
            recordedAtMonoMs = entryRecordedAtMonoMs,
            insertSeq = entryInsertSeq
        )
        trimLocked()
        onRecorded()
        return entries[peerID]?.info?.signingPublicKey?.contentEquals(signingPublicKey) == true
    }

    /**
     * Promotes a sync-learned entry once a cryptographically verified message arrives from the peer
     * so unreferenced orphan announces can no longer evict them.
     */
    fun promoteLocked(peerID: String) {
        val existing = entries[peerID] ?: return
        if (!existing.fromLivePeer) {
            entries[peerID] = existing.copy(fromLivePeer = true)
            trimLocked()
        }
    }

    /** Returns the identity of a peer who is no longer online, or null if absent/expired. */
    fun get(peerID: String): PeerInfo? {
        val entry = entries[peerID] ?: return null
        val now = clockMs()
        if (now - entry.announcedAtMs > HISTORICAL_PEER_MAX_AGE_MS) {
            entries.remove(peerID, entry)
            return null
        }
        if (!entry.fromLivePeer && (monoClockMs() - entry.recordedAtMonoMs) > UNREFERENCED_HISTORICAL_PEER_GRACE_MS) {
            entries.remove(peerID, entry)
            return null
        }
        return entry.info
    }

    fun removeExpired(now: Long, monoNow: Long) {
        val expiredHistorical = entries.entries
            .filter { (_, entry) ->
                (now - entry.announcedAtMs) > HISTORICAL_PEER_MAX_AGE_MS ||
                    (!entry.fromLivePeer && (monoNow - entry.recordedAtMonoMs) > UNREFERENCED_HISTORICAL_PEER_GRACE_MS)
            }
            .map { it.key to it.value }
        expiredHistorical.forEach { (peerID, entry) ->
            entries.remove(peerID, entry)
        }
    }

    private fun trimLocked() {
        val monoNow = monoClockMs()
        val expiredOrphans = entries.entries
            .filter { (_, entry) ->
                !entry.fromLivePeer && (monoNow - entry.recordedAtMonoMs) > UNREFERENCED_HISTORICAL_PEER_GRACE_MS
            }
            .map { it.key to it.value }
        expiredOrphans.forEach { (peerID, entry) ->
            entries.remove(peerID, entry)
        }

        // Evict unreferenced sync-learned entries in strict FIFO arrival order so backdated
        // legitimate peers cannot be immediately evicted by newer-timestamped attacker announces.
        val unreferencedFifo =
            compareBy<Map.Entry<String, Entry>> { it.value.recordedAtMonoMs }
                .thenBy { it.value.insertSeq }
                .thenBy { it.value.announcedAtMs }

        var unreferencedCount = entries.values.count { !it.fromLivePeer }
        while (unreferencedCount > MAX_UNREFERENCED_HISTORICAL_PEERS) {
            val oldestUnreferenced = entries.entries
                .asSequence()
                .filter { !it.value.fromLivePeer }
                .minWithOrNull(unreferencedFifo)
                ?: break
            if (entries.remove(oldestUnreferenced.key, oldestUnreferenced.value)) {
                unreferencedCount--
            } else {
                break
            }
        }
        while (entries.size > MAX_HISTORICAL_PEERS) {
            val victim = entries.entries
                .asSequence()
                .filter { !it.value.fromLivePeer }
                .minWithOrNull(unreferencedFifo)
                ?: entries.entries.minByOrNull { it.value.announcedAtMs }
                ?: break
            if (!entries.remove(victim.key, victim.value)) {
                break
            }
        }
    }

    companion object {
        const val MAX_HISTORICAL_PEERS = 500
        const val MAX_UNREFERENCED_HISTORICAL_PEERS = 64
        const val UNREFERENCED_HISTORICAL_PEER_GRACE_MS = 30_000L
        const val HISTORICAL_PEER_MAX_AGE_MS = AnnouncementIdentityValidator.HISTORICAL_MAX_AGE_MS
    }
}
