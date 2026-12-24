package com.bitchat.android.sync

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.GCSFilter
import com.bitchat.android.protocol.sync.SyncDefaults
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString

/**
 * Encodes the filter that tells peers which stored packets this node already has. Results are
 * cached per [SyncTypeFlags] until a packet, an expiry or a setting changes them, unless they cover
 * notices.
 */
internal class SyncSnapshotBuilder(
    private val store: GossipPacketStore,
    private val archive: GossipArchiveCoordinator,
    private val board: BoardSyncSource,
    private val configProvider: GossipSyncManager.ConfigProvider,
    private val wallClockMs: () -> Long
) {
    private data class SyncSnapshot(
        val packets: List<Pair<String, BitchatPacket>>,
        val filter: GCSFilter.Params,
        val sinceTimestamp: ULong?
    ) {
        fun toRequest(types: SyncTypeFlags): ByteArray = RequestSyncPacket(
            p = filter.p,
            m = filter.m.coerceAtLeast(1),
            data = filter.data,
            types = types,
            sinceTimestamp = sinceTimestamp
        ).encode()
    }

    private data class CachedSnapshot(
        val version: Long,
        val expiresAtWallMs: Long,
        val cap: Int,
        val maxBytes: Int,
        val fpr: Double,
        val snapshot: SyncSnapshot,
        var gcsPayload: ByteArray? = null
    )

    // Defaults (configurable constants)
    private val defaultMaxBytes = SyncDefaults.DEFAULT_FILTER_BYTES
    private val defaultFpr = SyncDefaults.DEFAULT_FPR_PERCENT

    private val snapshotCacheLock = Any()
    private val snapshotCache = HashMap<SyncTypeFlags, CachedSnapshot>()

    /** Releases the packets held by cached snapshots. */
    fun clearCache() {
        synchronized(snapshotCacheLock) {
            snapshotCache.clear()
        }
    }

    /**
     * Payloads that ask for public messages and notices, in one request if one filter holds all we
     * have. Android up to 2.2.0 ignores the requested types: a request for notices alone tells it
     * that we have no messages, and it sends all of its own.
     *
     * If they do not fit, [SyncSnapshot.sinceTimestamp] would cut off either old notices or old
     * messages, so notices get a request of their own, only in a round where [isBoardRound] is set.
     */
    fun primaryRequests(isBoardRound: Boolean): List<ByteArray> {
        if (!board.isKept) return listOf(buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))
        val types = GossipSyncManager.PRIMARY_SYNC_TYPES.union(SyncTypeFlags.BOARD)
        val everything = buildSyncSnapshot(types)
        if (everything.sinceTimestamp == null) return listOf(everything.toRequest(types))
        return listOfNotNull(
            buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES),
            if (isBoardRound) buildGcsPayload(SyncTypeFlags.BOARD) else null
        )
    }

    fun buildGcsPayload(types: SyncTypeFlags): ByteArray {
        val snapshot = buildSyncSnapshot(types)
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types]
            if (cached != null && cached.snapshot === snapshot) {
                cached.gcsPayload?.let { return it }
            }
        }
        val encoded = snapshot.toRequest(types)
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types]
            if (cached != null && cached.snapshot === snapshot) {
                cached.gcsPayload = encoded
            }
        }
        return encoded
    }

    private fun buildSyncSnapshot(types: SyncTypeFlags): SyncSnapshot {
        val maxBytes = try { configProvider.gcsMaxBytes() } catch (_: Exception) { defaultMaxBytes }
        val fpr = try { configProvider.gcsTargetFpr() } catch (_: Exception) { defaultFpr }
        val configuredCap = configProvider.seenCapacity().coerceAtLeast(1)
        val cap = if (types == GossipSyncManager.MEDIA_SYNC_TYPES) {
            maxOf(configuredCap, GossipSyncManager.FRAGMENT_CAPACITY + GossipSyncManager.FILE_TRANSFER_CAPACITY)
        } else {
            configuredCap
        }
        val now = wallClockMs()
        val version = store.version

        // Notices change without [GossipPacketStore.version] changing, so rounds with them are never cached.
        val isCacheable = !types.contains(MessageType.BOARD_POST)
        if (isCacheable) synchronized(snapshotCacheLock) {
            val existing = snapshotCache[types]
            if (existing != null &&
                existing.version == version &&
                now <= existing.expiresAtWallMs &&
                existing.cap == cap &&
                existing.maxBytes == maxBytes &&
                existing.fpr == fpr
            ) {
                return existing.snapshot
            }
        }

        val maxAnnouncementAgeMs = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
        var earliestExpiryWallMs = Long.MAX_VALUE
        val announcements = HashMap<String, Pair<String, BitchatPacket>>()
        val storedAnnouncements =
            if (types.contains(MessageType.ANNOUNCE)) store.latestAnnouncementByPeer else emptyMap()
        for ((peer, pair) in storedAnnouncements.entries) {
            val ts = pair.second.timestamp.toLong()
            if (now - ts <= maxAnnouncementAgeMs) {
                announcements[peer] = pair
                val expiresAt = ts + maxAnnouncementAgeMs
                if (expiresAt < earliestExpiryWallMs) {
                    earliestExpiryWallMs = expiresAt
                }
            }
        }

        val nonAnnouncePackets = collectFreshNonAnnouncePackets(types, now)
        for ((_, packet) in nonAnnouncePackets) {
            BroadcastPacketPolicy.expiresAtMs(packet)?.let {
                earliestExpiryWallMs = minOf(earliestExpiryWallMs, it)
            }
        }
        val candidates = announcements.values.toMutableList()
        candidates.addAll(nonAnnouncePackets)
        candidates.addAll(board.candidates(types))

        sortNewestFirst(candidates, now)
        val limit = minOf(cap, GCSFilter.estimateMaxElementsForSize(maxBytes, GCSFilter.deriveP(fpr)))
        val selected = selectWithAnnouncements(candidates, announcements, types, limit)
        val filter = GCSFilter.buildFilter(selected.map { packetIdToBytes(it.first) }, maxBytes, fpr)
        // buildFilter can trim further to meet its byte budget. Offer exactly what it encoded.
        val encodedCount = filter.includedCount.coerceIn(0, selected.size)
        val included = selected.take(encodedCount)

        val totalNonAnnounce = candidates.count { it.second.type != MessageType.ANNOUNCE.value }
        val includedNonAnnounce = included.filter { it.second.type != MessageType.ANNOUNCE.value }
        val sinceTimestamp = if (includedNonAnnounce.size < totalNonAnnounce) {
            includedNonAnnounce.minOfOrNull { it.second.timestamp }
        } else {
            null
        }

        val snapshot = SyncSnapshot(included, filter, sinceTimestamp)

        if (isCacheable) synchronized(snapshotCacheLock) {
            if (store.version == version) {
                snapshotCache[types] = CachedSnapshot(
                    version = version,
                    expiresAtWallMs = earliestExpiryWallMs,
                    cap = cap,
                    maxBytes = maxBytes,
                    fpr = fpr,
                    snapshot = snapshot
                )
            }
        }
        return snapshot
    }

    /** Dropping expired packets leaves the store version alone: cached snapshots carry their own expiry. */
    private fun collectFreshNonAnnouncePackets(types: SyncTypeFlags, now: Long): List<Pair<String, BitchatPacket>> {
        val packets = ArrayList<Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.MESSAGE)) {
            synchronized(store.messages) {
                if (store.removeExpiredMessagesLocked(now)) {
                    archive.markMessagesExpiredLocked()
                }
                for ((id, packet) in store.messages) {
                    packets.add(id to packet)
                }
            }
        }
        if (types.contains(MessageType.GROUP_MESSAGE)) {
            store.groupMessages.collectFresh(now, packets)
        }
        if (types.contains(MessageType.FRAGMENT)) {
            store.fragments.collectFresh(now, packets)
        }
        if (types.contains(MessageType.FILE_TRANSFER)) {
            store.fileTransfers.collectFresh(now, packets)
        }
        return packets
    }

    // Stable tie-breaking makes equal caches advertise the same window on different nodes.
    // Clamp future-dated ANNOUNCE sort timestamps to the broadcast future-skew ceiling so +10m
    // announces cannot starve legitimate +2m messages out of the primary GCS filter.
    private fun sortNewestFirst(candidates: MutableList<Pair<String, BitchatPacket>>, now: Long) {
        val maxFutureTimestamp = (
            if (now > Long.MAX_VALUE - BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS) {
                Long.MAX_VALUE
            } else {
                now + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS
            }
            ).coerceAtLeast(0L).toULong()
        candidates.sortWith(
            compareByDescending<Pair<String, BitchatPacket>> { (_, packet) ->
                if (packet.type == MessageType.ANNOUNCE.value) {
                    minOf(packet.timestamp, maxFutureTimestamp)
                } else {
                    packet.timestamp
                }
            }
                .thenBy { if (it.second.type == MessageType.ANNOUNCE.value) 1 else 0 }
                .thenBy { it.first }
        )
    }

    /** Takes candidates up to [limit], each message right after its sender's announcement. */
    private fun selectWithAnnouncements(
        candidates: List<Pair<String, BitchatPacket>>,
        announcements: Map<String, Pair<String, BitchatPacket>>,
        types: SyncTypeFlags,
        limit: Int
    ): List<Pair<String, BitchatPacket>> {
        val selectedById = linkedMapOf<String, BitchatPacket>()
        for ((id, packet) in candidates) {
            if (id in selectedById) continue
            val announcement = if (packet.type == MessageType.MESSAGE.value && types.contains(MessageType.ANNOUNCE)) {
                val sender = packet.senderID.toHexString()
                announcements[sender]?.takeUnless { it.first in selectedById }
            } else null
            val required = if (announcement == null) 1 else 2
            if (selectedById.size + required > limit) {
                if (selectedById.isEmpty() && required > limit && limit >= 1) {
                    // When limit == 1 cannot fit both a message and its sender announce, admit
                    // the candidate packet itself rather than emitting an empty GCS filter.
                    selectedById[id] = packet
                }
                break
            }
            // Keep every prefix dependency-closed: filter encoding may trim its tail.
            if (announcement != null) selectedById[announcement.first] = announcement.second
            selectedById[id] = packet
        }
        return selectedById.entries.map { it.key to it.value }
    }
}
