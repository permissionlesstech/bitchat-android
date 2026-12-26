package com.bitchat.android.sync

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.incoming.GroupMessagePacketPolicy
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.toHexString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Public packets and announcements this node can offer to sync peers.
 *
 * [messages] is also the monitor for itself and for the archive bookkeeping that must change
 * together with it. Functions named `...Locked` expect the caller to hold it.
 */
internal class GossipPacketStore(private val monotonicClockMs: () -> Long) {
    /**
     * Key-bearing announcement retained for a sender with fresh 6h MESSAGE packets, so peers
     * catching up on departed senders' public history can verify Ed25519 signatures.
     */
    data class StoredHistoricalAnnouncement(
        val id: String,
        val packet: BitchatPacket,
        val recordedAtMonoMs: Long
    )

    // - broadcast messages: keep up to seenCapacity() most recent within 6 hours, keyed by packetId
    val messages = LinkedHashMap<String, BitchatPacket>()
    // - private-group ciphertext: relayed without membership, bounded by count + bytes + 6 hours
    val groupMessages = BoundedPacketCache(
        maxCount = GossipSyncManager.GROUP_MESSAGE_CAPACITY,
        maxBytes = GossipSyncManager.GROUP_MESSAGE_MAX_BYTES,
        isFresh = GroupMessagePacketPolicy::isFresh
    )
    // - broadcast fragments: bounded by 600 entries + 4 MiB + 15 minutes
    val fragments = BoundedPacketCache(
        maxCount = GossipSyncManager.FRAGMENT_CAPACITY,
        maxBytes = GossipSyncManager.FRAGMENT_MAX_BYTES,
        isFresh = BroadcastPacketPolicy::isFreshBroadcast
    )
    // - broadcast file transfers: bounded by 200 entries + 4 MiB + 15 minutes
    val fileTransfers = BoundedPacketCache(
        maxCount = GossipSyncManager.FILE_TRANSFER_CAPACITY,
        maxBytes = GossipSyncManager.FILE_TRANSFER_MAX_BYTES,
        isFresh = BroadcastPacketPolicy::isFreshBroadcast
    )
    // - announcements: only keep latest per sender peerID within STALE_PEER_TIMEOUT_MS
    val latestAnnouncementByPeer = ConcurrentHashMap<String, Pair<String, BitchatPacket>>()
    val messageSenderAnnouncements = ConcurrentHashMap<String, StoredHistoricalAnnouncement>()

    private val stateVersion = AtomicLong(0L)

    /** Changes whenever a filter built from the stored packets may be out of date. */
    val version: Long get() = stateVersion.get()

    fun markChanged() {
        stateVersion.incrementAndGet()
    }

    fun putLatestAnnouncement(sender: String, id: String, packet: BitchatPacket, cap: Int) {
        latestAnnouncementByPeer[sender] = id to packet
        while (latestAnnouncementByPeer.size > cap) {
            val it = latestAnnouncementByPeer.entries.iterator()
            if (it.hasNext()) { it.next(); it.remove() } else break
        }
    }

    fun hasMessagesFromLocked(sender: String): Boolean =
        messages.values.any { it.senderID.toHexString() == sender }

    /** Returns whether any message had expired. */
    fun removeExpiredMessagesLocked(nowMs: Long): Boolean =
        messages.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, nowMs) }

    fun hasFreshMediaCandidates(nowMs: Long): Boolean = fragments.hasFresh(nowMs) || fileTransfers.hasFresh(nowMs)

    fun isEmpty(): Boolean {
        if (latestAnnouncementByPeer.isNotEmpty()) return false
        if (messageSenderAnnouncements.isNotEmpty()) return false
        if (synchronized(messages) { messages.isNotEmpty() }) return false
        if (groupMessages.isNotEmpty()) return false
        if (fragments.isNotEmpty()) return false
        if (fileTransfers.isNotEmpty()) return false
        return true
    }

    fun peersWithStaleAnnouncements(nowMs: Long): List<String> {
        val stalePeers = mutableListOf<String>()
        for ((peerID, pair) in latestAnnouncementByPeer.entries) {
            val pkt = pair.second
            val age = nowMs - pkt.timestamp.toLong()
            if (age > AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                stalePeers.add(peerID)
            }
        }
        return stalePeers
    }

    /** Drops historical announcements that are too old or whose sender has no cached message left. */
    fun removeUnneededHistoricalAnnouncements(nowMs: Long, activeMessageSenders: Set<String>) {
        val nowMono = monotonicClockMs()
        val histIt = messageSenderAnnouncements.entries.iterator()
        while (histIt.hasNext()) {
            val (sender, stored) = histIt.next()
            val expiredByAge = stored.packet.timestamp > Long.MAX_VALUE.toULong() ||
                (nowMs - stored.packet.timestamp.toLong()) > GossipSyncManager.HISTORICAL_ANNOUNCE_MAX_AGE_MS
            val orphaned = sender !in activeMessageSenders &&
                (nowMono - stored.recordedAtMonoMs) > HISTORICAL_ANNOUNCE_ORPHAN_GRACE_MS
            if (expiredByAge || orphaned) {
                histIt.remove()
            }
        }
    }

    fun recordHistoricalAnnouncementLocked(
        sender: String,
        id: String,
        packet: BitchatPacket,
        cap: Int
    ): Boolean {
        val existing = messageSenderAnnouncements[sender]
        if (existing != null && packet.timestamp < existing.packet.timestamp) {
            return false
        }
        if (existing != null && existing.id == id) {
            return false
        }
        val referencedSenders = messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
        val isReferenced = sender in referencedSenders
        val orphanCap = minOf(GossipSyncManager.MAX_ORPHAN_HISTORICAL_ANNOUNCEMENTS, cap)

        messageSenderAnnouncements[sender] = StoredHistoricalAnnouncement(
            id = id,
            packet = packet,
            recordedAtMonoMs = monotonicClockMs()
        )

        // Cap orphan (unreferenced) historical announces separately so an orphan TTL=0 flood can
        // never evict a departed sender who still has cached 6-hour messages.
        var orphanCount = messageSenderAnnouncements.keys.count { it !in referencedSenders }
        while (orphanCount > orphanCap) {
            val oldestOrphan = messageSenderAnnouncements.entries
                .asSequence()
                .filter { it.key !in referencedSenders }
                .minWithOrNull(
                    compareBy<Map.Entry<String, StoredHistoricalAnnouncement>> { it.value.recordedAtMonoMs }
                        .thenBy { it.value.packet.timestamp }
                ) ?: break
            if (messageSenderAnnouncements.remove(oldestOrphan.key, oldestOrphan.value)) {
                orphanCount--
            } else {
                break
            }
        }

        // Cap referenced entries at `cap`, always evicting any remaining orphans before referenced senders.
        var referencedCount = messageSenderAnnouncements.keys.count { it in referencedSenders }
        while (referencedCount > cap) {
            val victim = messageSenderAnnouncements.entries
                .asSequence()
                .filter { it.key !in referencedSenders }
                .minByOrNull { it.value.packet.timestamp }
                ?: messageSenderAnnouncements.entries.minByOrNull { it.value.packet.timestamp }
                ?: break
            val removedKey = victim.key
            if (messageSenderAnnouncements.remove(removedKey, victim.value)) {
                if (removedKey in referencedSenders) referencedCount--
            } else {
                break
            }
        }
        return isReferenced || messageSenderAnnouncements[sender]?.id == id
    }

    private companion object {
        const val HISTORICAL_ANNOUNCE_ORPHAN_GRACE_MS: Long = 30_000L
    }
}

/** Raw bytes of a stored packet ID, as they go into and are checked against a GCS filter. */
internal fun packetIdToBytes(hex: String): ByteArray {
    val clean = if (hex.length % 2 == 0) hex else "0$hex"
    val out = ByteArray(clean.length ushr 1)
    var i = 0
    var pos = 0
    while (pos < clean.length) {
        val hi = hexNibbleOrNegative(clean[pos]).coerceAtLeast(0)
        val lo = hexNibbleOrNegative(clean[pos + 1]).coerceAtLeast(0)
        out[i++] = ((hi shl 4) or lo).toByte()
        pos += 2
    }
    return out
}
