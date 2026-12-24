package com.bitchat.android.nostr.dm

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.protocol.NostrIdentity
import java.util.Date

/** Takes in decrypted DMs that were sent to a per-geohash identity. */
internal class GeohashDmReceiver(
    private val repo: GeohashRepository,
    private val senderNames: NostrDmSenderNames,
    private val noisePayloads: NoisePayloadProcessor
) {
    suspend fun handleGeohashDm(
        content: String,
        senderPubkey: String,
        convKey: String,
        geohash: String,
        messageTimestamp: Date,
        recipientIdentity: NostrIdentity
    ) {
        // Geohash DMs accept both LEGACY_V2 and NIP44_V2 outer wraps for bitchat1: payloads,
        // never process account plaintext DMs, and never contaminate account NostrPeerInteropStore.
        if (!content.startsWith("bitchat1:")) return
        val packet = decodeEmbeddedBitChatPacket(content) ?: return

        // Groups belong strictly to the account identity.
        if (packet.type == com.bitchat.android.protocol.MessageType.GROUP_MESSAGE.value) return
        if (packet.type != com.bitchat.android.protocol.MessageType.NOISE_ENCRYPTED.value) return

        val noisePayload = NoisePayload.decode(packet.payload) ?: return
        if (noisePayload.type == NoisePayloadType.GROUP_INVITE ||
            noisePayload.type == NoisePayloadType.GROUP_KEY_UPDATE
        ) {
            return
        }

        repo.putNostrKeyMapping(convKey, senderPubkey)
        GeohashAliasRegistry.put(convKey, senderPubkey)
        repo.setConversationGeohash(convKey, geohash)
        GeohashConversationRegistry.set(convKey, geohash)

        // Ensure sender appears in geohash people list even if they haven't posted publicly yet
        val cached = repo.getCachedNickname(senderPubkey)
        if (cached == null) {
            val base = repo.displayNameForNostrPubkeyUI(senderPubkey).substringBefore("#")
            repo.cacheNickname(senderPubkey, base)
        }
        repo.updateParticipant(geohash, senderPubkey, messageTimestamp)

        val conversationID = ContactDirectory.canonicalConversationId(convKey)
        val senderNickname = senderNames.senderDisplayName(conversationID, senderPubkey, geohash)

        noisePayloads.processNoisePayload(
            payload = noisePayload,
            conversationID = conversationID,
            senderNickname = senderNickname,
            timestamp = messageTimestamp,
            senderPubkey = senderPubkey,
            recipientIdentity = recipientIdentity,
            isGeohashDm = true
        )
    }
}
