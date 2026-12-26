package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.incoming.GroupMessagePacketPolicy
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString

/** Decides which packets seen on the mesh are fresh and public enough to be stored for sync. */
internal class GossipPacketIntake(
    private val store: GossipPacketStore,
    private val archive: GossipArchiveCoordinator,
    private val unannouncedLimiter: UnannouncedMessageLimiter,
    private val configProvider: GossipSyncManager.ConfigProvider,
    private val wallClockMs: () -> Long,
    private val wakeMaintenance: () -> Unit
) {
    fun onPublicPacketSeen(packet: BitchatPacket) {
        val mt = MessageType.fromValue(packet.type) ?: return
        val isBroadcast = BroadcastPacketPolicy.isBroadcast(packet)
        val isAnnouncement = mt == MessageType.ANNOUNCE
        val isBroadcastMessage = mt == MessageType.MESSAGE && isBroadcast
        val isGroupMessage = mt == MessageType.GROUP_MESSAGE && isBroadcast
        val isBroadcastFragment = mt == MessageType.FRAGMENT && isBroadcast
        val isBroadcastFile = mt == MessageType.FILE_TRANSFER && isBroadcast
        if (!isAnnouncement && !isBroadcastMessage && !isGroupMessage && !isBroadcastFragment && !isBroadcastFile) {
            return
        }

        val now = wallClockMs()
        when {
            isGroupMessage -> {
                if (!GroupMessagePacketPolicy.isFresh(packet, now)) return
                if (GroupMessagePacketPolicy.isSilentTelemetry(packet.payload)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                store.groupMessages.add(id, packet)
                store.markChanged()
                wakeMaintenance()
            }
            isBroadcastMessage -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                val sender = packet.senderID.toHexString()
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                synchronized(store.messages) {
                    store.messages[id] = packet
                    removeOldestEntries(store.messages, cap)
                    store.latestAnnouncementByPeer[sender]?.let { (announceId, announcePacket) ->
                        store.recordHistoricalAnnouncementLocked(sender, announceId, announcePacket, cap)
                    }
                    archive.markPacketStoredLocked(packet)
                }
                store.markChanged()
                wakeMaintenance()
            }
            isBroadcastFragment -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val fragmentPayload = FragmentPayload.decode(packet.payload) ?: return
                if (!fragmentPayload.isValid()) return
                if (!SyncTypeFlags.isSyncableFragmentOriginalType(fragmentPayload.originalType)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                store.fragments.add(id, packet)
                store.markChanged()
                wakeMaintenance()
            }
            isBroadcastFile -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                store.fileTransfers.add(id, packet)
                store.markChanged()
                wakeMaintenance()
            }
            isAnnouncement -> {
                if (packet.timestamp > Long.MAX_VALUE.toULong()) return
                val age = now - packet.timestamp.toLong()
                if (age < -AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS) {
                    return
                }
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                val sender = packet.senderID.toHexString()
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                if (age <= AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                    store.putLatestAnnouncement(sender, id, packet, cap)
                    unannouncedLimiter.forgetSender(sender)
                    synchronized(store.messages) {
                        if (store.hasMessagesFromLocked(sender)) {
                            store.recordHistoricalAnnouncementLocked(sender, id, packet, cap)
                            archive.markPacketStoredLocked(packet)
                        }
                    }
                    store.markChanged()
                    wakeMaintenance()
                } else if (packet.ttl == AppConstants.SYNC_TTL_HOPS &&
                    age <= GossipSyncManager.HISTORICAL_ANNOUNCE_MAX_AGE_MS
                ) {
                    val updated = synchronized(store.messages) {
                        val recorded = store.recordHistoricalAnnouncementLocked(sender, id, packet, cap)
                        if (recorded && store.hasMessagesFromLocked(sender)) {
                            archive.markPacketStoredLocked(packet)
                        }
                        recorded
                    }
                    unannouncedLimiter.forgetSender(sender)
                    if (updated) {
                        wakeMaintenance()
                    }
                } else {
                    Log.d(TAG, "Ignoring stale ANNOUNCE (age=${age}ms > ${AppConstants.Mesh.STALE_PEER_TIMEOUT_MS}ms)")
                    return
                }
            }
        }
    }

    private companion object {
        const val TAG = "GossipSyncManager"
    }
}
