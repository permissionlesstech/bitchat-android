package com.bitchat.android.sync

import android.content.Context
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.util.toHexString
import java.util.Date

/**
 * Fail-closed validator and silent UI hydrator for the local 6-hour public message archive.
 *
 * Verifies every restored announcement and public message signature before anything enters
 * [GossipSyncManager] or [AppStateStore.publicMessages], filters blocked peers, records offline
 * historical sender keys in [PeerManager] without marking departed peers online, and hydrates
 * `#mesh` chronologically without triggering notifications, sounds, or mention alerts.
 */
class GossipArchiveRestoreCoordinator(
    private val myPeerID: String,
    private val peerManager: PeerManager,
    private val localSigningPublicKeyProvider: () -> ByteArray?,
    private val localNicknameProvider: () -> String,
    private val verifyEd25519: (signature: ByteArray, data: ByteArray, publicKey: ByteArray) -> Boolean,
    private val authenticatedSigningKeyProvider: (noisePublicKey: ByteArray) -> ByteArray?,
    private val blockedFingerprintsProvider: () -> Set<String>,
    private val spamFilterCheck: ((BitchatMessage) -> Boolean)? = null,
    private val hydrateMessages: (List<BitchatMessage>) -> Unit = AppStateStore::restorePublicMessages,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : GossipSyncManager.ArchiveRestoreHandler {

    private val myPeerKey = myPeerID.lowercase()

    override fun validateRestoredArchive(
        snapshot: GossipMessageArchive.ArchiveSnapshot
    ): GossipMessageArchive.ArchiveSnapshot {
        if (snapshot.messages.isEmpty()) {
            return GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())
        }

        val now = clockMs()
        val blockedFingerprints = try {
            blockedFingerprintsProvider().mapTo(HashSet()) { it.lowercase() }
        } catch (_: Exception) {
            emptySet()
        }
        val blockedPeerPrefixes = blockedFingerprints.mapNotNullTo(HashSet()) { fp ->
            if (fp.length >= 16) fp.take(16) else null
        }

        val verifiedAnnouncesBySender = LinkedHashMap<String, Pair<BitchatPacket, IdentityAnnouncement>>()
        for (packet in snapshot.announcements) {
            val sender = packet.senderID.toHexString()
            if (sender != myPeerKey && sender in blockedPeerPrefixes) continue
            val announcement = AnnouncementIdentityValidator.verify(
                packet = packet,
                claimedPeerID = sender,
                nowMs = now,
                allowHistorical = true,
                verifyEd25519 = verifyEd25519
            ) ?: continue
            val fingerprint = ContactIdentityResolver.fingerprintHex(announcement.noisePublicKey).lowercase()
            if (sender != myPeerKey && fingerprint in blockedFingerprints) continue

            val persistedSigningKey = authenticatedSigningKeyProvider(announcement.noisePublicKey)
            if (persistedSigningKey != null &&
                !persistedSigningKey.contentEquals(announcement.signingPublicKey)
            ) {
                continue
            }
            val matchesAuthenticatedSigningKey = persistedSigningKey != null &&
                persistedSigningKey.contentEquals(announcement.signingPublicKey)

            val existingPeer = peerManager.getPeerInfo(sender) ?: peerManager.getHistoricalPeerInfo(sender)
            if (existingPeer?.noisePublicKey != null &&
                !existingPeer.noisePublicKey!!.contentEquals(announcement.noisePublicKey)
            ) {
                continue
            }
            if (!matchesAuthenticatedSigningKey &&
                existingPeer?.signingPublicKey != null &&
                !existingPeer.signingPublicKey!!.contentEquals(announcement.signingPublicKey)
            ) {
                continue
            }

            val prev = verifiedAnnouncesBySender[sender]
            if (prev == null || packet.timestamp >= prev.first.timestamp) {
                verifiedAnnouncesBySender[sender] = packet to announcement
            }
        }

        val validMessages = ArrayList<BitchatPacket>(snapshot.messages.size)
        val validSenders = HashSet<String>()
        for (packet in snapshot.messages) {
            if (packet.type != MessageType.MESSAGE.value) continue
            if (!BroadcastPacketPolicy.isBroadcast(packet)) continue
            if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) continue
            val signature = packet.signature ?: continue
            if (signature.size != ED25519_SIGNATURE_BYTES) continue

            val sender = packet.senderID.toHexString()
            if (sender != myPeerKey && sender in blockedPeerPrefixes) continue

            val signingKey = if (sender == myPeerKey) {
                localSigningPublicKeyProvider()
            } else {
                verifiedAnnouncesBySender[sender]?.second?.signingPublicKey
                    ?: peerManager.getPeerInfo(sender)?.signingPublicKey
                    ?: peerManager.getHistoricalPeerInfo(sender)?.signingPublicKey
            } ?: continue

            val canonicalData = packet.toBinaryDataForSigning() ?: continue
            if (!verifyEd25519(signature, canonicalData, signingKey)) continue

            validMessages.add(packet)
            validSenders.add(sender)
        }

        val validAnnouncements = validSenders.mapNotNull { sender ->
            verifiedAnnouncesBySender[sender]?.first
        }
        return GossipMessageArchive.ArchiveSnapshot(validMessages, validAnnouncements)
    }

    override fun onPublicMessagesRestored(snapshot: GossipMessageArchive.ArchiveSnapshot) {
        if (snapshot.messages.isEmpty()) return

        val decodedAnnounces = HashMap<String, IdentityAnnouncement>()
        for (packet in snapshot.announcements) {
            if (packet.timestamp > Long.MAX_VALUE.toULong()) continue
            val sender = packet.senderID.toHexString()
            val announcement = IdentityAnnouncement.decode(packet.payload) ?: continue
            decodedAnnounces[sender] = announcement
            if (sender != myPeerKey) {
                val persistedSigningKey = authenticatedSigningKeyProvider(announcement.noisePublicKey)
                val matchesAuthenticatedSigningKey = persistedSigningKey != null &&
                    persistedSigningKey.contentEquals(announcement.signingPublicKey)
                peerManager.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = sender,
                    nickname = PeerNickname.orAnonymous(announcement.nickname, sender),
                    noisePublicKey = announcement.noisePublicKey,
                    signingPublicKey = announcement.signingPublicKey,
                    announcedAtMs = packet.timestamp.toLong(),
                    fromLivePeer = true,
                    forceReplace = matchesAuthenticatedSigningKey
                )
            }
        }

        val ownNickname = try {
            localNicknameProvider().ifBlank { myPeerID }
        } catch (_: Exception) {
            myPeerID
        }

        val orderedPackets = snapshot.messages.sortedWith(
            compareBy<BitchatPacket> { it.timestamp }
                .thenBy { PacketIdUtil.computeIdBytes(it).toHexString() }
        )

        // Evaluate restored 6-hour archive messages against an isolated one-shot filter with a
        // 6-hour backdate window instead of widening the global live SpamFilter.shared clamp.
        val effectiveSpamFilterCheck: (BitchatMessage) -> Boolean =
            spamFilterCheck ?: createArchiveSpamFilterCheck()

        val projected = ArrayList<BitchatMessage>(orderedPackets.size)
        for (packet in orderedPackets) {
            if (packet.timestamp > Long.MAX_VALUE.toULong()) continue
            val sender = packet.senderID.toHexString()
            val senderName = if (sender == myPeerKey) {
                ownNickname
            } else {
                PeerNickname.clean(decodedAnnounces[sender]?.nickname)
                    ?: peerManager.getPeerNickname(sender)?.takeIf { it.isNotBlank() }
                    ?: peerManager.getHistoricalPeerInfo(sender)?.nickname?.takeIf { it.isNotBlank() }
                    ?: PeerNickname.orAnonymous(null, sender)
            }
            val message = BitchatMessage(
                id = PacketIdUtil.computeIdHex(packet).uppercase(),
                sender = senderName,
                content = String(packet.payload, Charsets.UTF_8),
                senderPeerID = sender,
                timestamp = Date(packet.timestamp.toLong()),
                author = if (sender == myPeerKey) MessageAuthor.Me else MessageAuthor.Other
            )
            if (sender != myPeerKey && effectiveSpamFilterCheck(message)) continue
            projected.add(message)
        }

        if (projected.isNotEmpty()) {
            hydrateMessages(projected)
        }
    }

    private fun createArchiveSpamFilterCheck(): (BitchatMessage) -> Boolean {
        if (!SpamFilter.shared.enabled) {
            return { false }
        }
        val archiveFilter = SpamFilter(
            config = SpamFilter.shared.config.copy(
                maxBackdateMs = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS
            ),
            clock = clockMs
        )
        archiveFilter.debugBypass = SpamFilter.shared.debugBypass
        return { message ->
            runCatching {
                archiveFilter.shouldHide(message, SpamFilter.meshSenderKey(message))
            }.getOrDefault(false)
        }
    }

    companion object {
        private const val ED25519_SIGNATURE_BYTES = 64
        private const val PREFS_NAME = "bitchat_prefs"
        private const val BLOCKED_USERS_KEY = "blocked_users"

        fun loadBlockedFingerprints(context: Context): Set<String> = try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getStringSet(BLOCKED_USERS_KEY, emptySet())
                ?.toSet()
                ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }
}
