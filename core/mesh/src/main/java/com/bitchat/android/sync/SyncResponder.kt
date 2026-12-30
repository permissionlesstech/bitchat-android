package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.GCSFilter
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Answers sync requests with the stored packets the requesting peer is missing. */
internal class SyncResponder(
    private val scope: CoroutineScope,
    private val store: GossipPacketStore,
    private val archive: GossipArchiveCoordinator,
    private val board: BoardSyncSource,
    private val responseLimiter: PeerResponseLimiter,
    private val unannouncedLimiter: UnannouncedMessageLimiter,
    private val wallClockMs: () -> Long,
    private val sendToPeer: suspend (peerID: String, packet: BitchatPacket) -> Unit
) {
    private data class PendingSyncResponse(
        val peerID: String,
        val requestedTypes: SyncTypeFlags,
        val request: RequestSyncPacket
    )

    private data class ServableCandidates(
        val freshAnnouncements: Map<String, Pair<String, BitchatPacket>>,
        val historicalAnnouncements: Map<String, Pair<String, BitchatPacket>>,
        val nonAnnouncePackets: List<Pair<String, BitchatPacket>>
    )

    private val pendingSyncResponses = LinkedHashMap<Pair<String, SyncTypeFlags>, PendingSyncResponse>()

    /** One reply job per requesting peer, so a slow link holds up only its own replies. */
    private val responseJobs = HashMap<String, Job>()

    fun cancelAll() {
        synchronized(pendingSyncResponses) {
            pendingSyncResponses.clear()
            responseJobs.values.forEach { it.cancel() }
            responseJobs.clear()
        }
    }

    fun handleRequestSync(fromPeerID: String, request: RequestSyncPacket) {
        // Per-peer rate limit: max 8 responses per 30s so one peer cannot starve others.
        if (responseLimiter.isRateLimited(fromPeerID)) {
            Log.d(TAG, "Rate-limiting REQUEST_SYNC from ${fromPeerID.take(8)}")
            return
        }

        // Peers that predate typed requests only understand public messages.
        val requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES
        val requesterKey = fromPeerID.lowercase()
        val queueKey = requesterKey to requestedTypes

        synchronized(pendingSyncResponses) {
            val alreadyQueued = queueKey in pendingSyncResponses
            if (!alreadyQueued && !responseLimiter.tryConsume(fromPeerID)) {
                return
            }
            pendingSyncResponses[queueKey] = PendingSyncResponse(fromPeerID, requestedTypes, request)
            while (pendingSyncResponses.size > MAX_PENDING_SYNC_RESPONSES) {
                val oldest = pendingSyncResponses.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                } else {
                    break
                }
            }
            if (responseJobs[requesterKey]?.isActive != true) {
                val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { drainSyncResponses(requesterKey) }
                // A short reply can already be finished, and has then unregistered itself.
                if (job.isActive) responseJobs[requesterKey] = job
            }
        }
    }

    private fun collectServableCandidates(types: SyncTypeFlags): ServableCandidates {
        val now = wallClockMs()
        val maxAnnouncementAgeMs = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
        val freshAnnouncements = HashMap<String, Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.ANNOUNCE)) {
            for ((peer, pair) in store.latestAnnouncementByPeer.entries) {
                if (pair.second.timestamp > Long.MAX_VALUE.toULong()) continue
                val ts = pair.second.timestamp.toLong()
                if (now - ts <= maxAnnouncementAgeMs && ts <= now + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS) {
                    freshAnnouncements[peer] = pair
                }
            }
        }

        val nonAnnouncePackets = ArrayList<Pair<String, BitchatPacket>>()
        var prunedAny = false
        if (types.contains(MessageType.MESSAGE)) {
            synchronized(store.messages) {
                if (store.removeExpiredMessagesLocked(now)) {
                    prunedAny = true
                    archive.markMessagesExpiredLocked()
                }
                for ((id, packet) in store.messages) {
                    nonAnnouncePackets.add(id to packet)
                }
            }
        }
        if (types.contains(MessageType.GROUP_MESSAGE)) {
            if (store.groupMessages.collectFresh(now, nonAnnouncePackets)) prunedAny = true
        }
        if (types.contains(MessageType.FRAGMENT)) {
            if (store.fragments.collectFresh(now, nonAnnouncePackets)) prunedAny = true
        }
        if (types.contains(MessageType.FILE_TRANSFER)) {
            if (store.fileTransfers.collectFresh(now, nonAnnouncePackets)) prunedAny = true
        }
        nonAnnouncePackets.addAll(board.candidates(types))

        val historicalAnnouncements = HashMap<String, Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.ANNOUNCE) && types.contains(MessageType.MESSAGE)) {
            for ((peer, stored) in store.messageSenderAnnouncements.entries) {
                if (stored.packet.timestamp > Long.MAX_VALUE.toULong()) continue
                val ts = stored.packet.timestamp.toLong()
                if (now - ts <= GossipSyncManager.HISTORICAL_ANNOUNCE_MAX_AGE_MS &&
                    ts <= now + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS
                ) {
                    historicalAnnouncements[peer] = stored.id to stored.packet
                }
            }
        }

        if (prunedAny) {
            store.markChanged()
        }
        return ServableCandidates(freshAnnouncements, historicalAnnouncements, nonAnnouncePackets)
    }

    private suspend fun drainSyncResponses(requesterKey: String) {
        val context = currentCoroutineContext()
        while (true) {
            val next = synchronized(pendingSyncResponses) {
                // A cancelled job must not unregister the one that replaced it.
                context.ensureActive()
                val queueKey = pendingSyncResponses.keys.firstOrNull { it.first == requesterKey }
                if (queueKey == null) {
                    responseJobs.remove(requesterKey)
                    return
                }
                pendingSyncResponses.remove(queueKey)
            } ?: continue

            // Decode GCS into sorted set for membership checks
            val sorted = GCSFilter.decodeToSortedSet(next.request.p, next.request.m, next.request.data)
            fun mightContain(id: ByteArray): Boolean {
                val v = GCSFilter.h64(id) % next.request.m
                val nonZeroV = if (v == 0L) 1L else v
                return GCSFilter.contains(sorted, nonZeroV)
            }

            val since = next.request.sinceTimestamp
            val candidates = collectServableCandidates(next.requestedTypes)
            val includeAnnounces = next.requestedTypes.contains(MessageType.ANNOUNCE)

            val missingNonAnnounce = ArrayList<Pair<String, BitchatPacket>>()
            val sendersWithMissingMessages = HashSet<String>()
            for ((id, packet) in candidates.nonAnnouncePackets) {
                if (since != null && packet.timestamp < since) continue
                if (mightContain(packetIdToBytes(id))) continue
                if (packet.type == MessageType.MESSAGE.value) {
                    val sender = packet.senderID.toHexString()
                    val hasSenderAnnounce =
                        sender in candidates.freshAnnouncements || sender in candidates.historicalAnnouncements
                    if (includeAnnounces && !hasSenderAnnounce) {
                        if (!unannouncedLimiter.tryConsume(requesterKey, id, sender)) {
                            continue
                        }
                    }
                    sendersWithMissingMessages.add(sender)
                }
                missingNonAnnounce.add(id to packet)
            }

            val missingAnnounces = ArrayList<Pair<String, BitchatPacket>>()
            if (includeAnnounces) {
                for ((sender, pair) in candidates.freshAnnouncements) {
                    val (id, packet) = pair
                    val withinWindow = since == null ||
                        packet.timestamp >= since ||
                        sender in sendersWithMissingMessages
                    if (!withinWindow) continue
                    if (mightContain(packetIdToBytes(id))) continue
                    missingAnnounces.add(pair)
                }
                for (sender in sendersWithMissingMessages) {
                    if (sender in candidates.freshAnnouncements) continue
                    val historical = candidates.historicalAnnouncements[sender] ?: continue
                    if (mightContain(packetIdToBytes(historical.first))) continue
                    missingAnnounces.add(historical)
                }
            }

            missingAnnounces.sortWith(
                compareBy<Pair<String, BitchatPacket>> { it.second.timestamp }.thenBy { it.first }
            )
            missingNonAnnounce.sortWith(
                compareBy<Pair<String, BitchatPacket>> { it.second.timestamp }.thenBy { it.first }
            )

            val missing = ArrayList<Pair<String, BitchatPacket>>(
                missingAnnounces.size + missingNonAnnounce.size
            ).apply {
                addAll(missingAnnounces)
                addAll(missingNonAnnounce)
            }
            missing.forEachIndexed { index, (_, packet) ->
                if (index > 0) delay(20L)
                currentCoroutineContext().ensureActive()
                sendToPeer(
                    next.peerID,
                    packet.copy(
                        ttl = AppConstants.SYNC_TTL_HOPS,
                        isSyncReply = packet.type == MessageType.BOARD_POST.value
                    )
                )
            }
        }
    }

    private companion object {
        const val TAG = "GossipSyncManager"
        const val MAX_PENDING_SYNC_RESPONSES: Int = 32
    }
}
