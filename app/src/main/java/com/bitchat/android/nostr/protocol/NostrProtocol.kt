package com.bitchat.android.nostr.protocol

import com.bitchat.android.nostr.dm.DmRelayListEvents
import com.bitchat.android.nostr.geohash.GeohashBridgeEvents
import com.bitchat.android.nostr.placefeed.PlaceFeedEvents

/**
 * NIP-17 / NIP-59 Protocol Implementation for Private Direct Messages & Kind-10050 DM Relay Lists.
 *
 * Supports both:
 * - BitChat legacy `v2:` envelopes (XChaCha20-Poly1305) for backward compatibility with deployed
 *   BitChat iOS/Android clients.
 * - Standard NIP-17 / NIP-44 v2 / NIP-59 envelopes (secp256k1 x-only ECDH, HKDF-SHA256,
 *   padded RFC 8439 ChaCha20 + HMAC-SHA256) for interoperability with standard Nostr clients
 *   (Damus, Amethyst, Primal, 0xchat, etc.) and BitChat NIP-44 v2 peers.
 *
 * This is the entry point for the rest of the app. The functions are documented where they are
 * implemented: [NostrPrivateEnvelope], [NostrPrivateEnvelopeReader], [DmRelayListEvents],
 * [PlaceFeedEvents], [GeohashBridgeEvents] and [NostrTagParsing].
 */
object NostrProtocol {

    /** Minimum committed NIP-13 leading-zero bit count for verified PoW badges & filters. */
    const val VERIFIED_POW_THRESHOLD_BITS = 8

    /** Maximum NIP-92 `imeta` attachments parsed or attached per Place Feed post. */
    const val MAX_ATTACHMENTS_PER_NOTE = 4

    /** NIP-10 thread reference parsed from or encoded into a kind-1 event's tags. */
    data class ThreadReference(
        val rootEventID: String,
        val replyEventID: String? = null,
        val replyAuthorPubkey: String? = null
    )

    /**
     * NIP-92 `imeta` attachment metadata for a Blossom content-addressed image blob.
     * Strictly requires a validated public HTTPS URL and 64-char hex SHA-256 hash.
     */
    data class MediaAttachment(
        val url: String,
        val mimeType: String,
        val sha256Hex: String,
        val sizeBytes: Int? = null,
        val dimensions: String? = null
    ) {
        val id: String get() = "$sha256Hex|$url"
    }

    /** Parsed NIP-25 kind-7 reaction target. */
    data class ReactionTarget(
        val targetEventID: String,
        val emoji: String
    )

    /**
     * Largest plain NIP-17 message body, in UTF-8 bytes, that BitChat sends or accepts. It keeps
     * every NIP-44 v2 layer within its 65,535-byte plaintext limit.
     */
    const val MAX_STANDARD_NIP17_PLAINTEXT_BYTES = 16_384

    fun fitsStandardNip17Plaintext(content: String): Boolean =
        content.toByteArray(Charsets.UTF_8).size <= MAX_STANDARD_NIP17_PLAINTEXT_BYTES

    enum class EnvelopeFormat {
        LEGACY_V2,
        NIP44_V2
    }

    data class DecryptedPrivateMessage(
        val content: String,
        val senderPubkey: String,
        val timestamp: Int,
        val format: EnvelopeFormat,
        val rumorId: String,
        val rumorTags: List<List<String>>
    ) {
        /**
         * For NIP-17 multi-device self-copies (`senderPubkey == localPubkey`),
         * returns the first `p` tag pointing to a remote peer pubkey.
         */
        fun firstPeerRecipientPubkey(excludingLocalPubkey: String): String? {
            val normalizedLocal = excludingLocalPubkey.lowercase()
            for (tag in rumorTags) {
                if (tag.size >= 2 && tag[0] == "p") {
                    val candidate = tag[1].lowercase()
                    if (HEX_64_REGEX.matches(candidate) && candidate != normalizedLocal) {
                        return candidate
                    }
                }
            }
            return null
        }
    }

    /** A standard NIP-17 DM: the recipient's gift wrap and the sender's own copy of the same rumor. */
    data class Nip17Outgoing(
        val rumorId: String,
        val toRecipient: NostrEvent,
        val selfCopy: NostrEvent
    )

    /** Largest base64 NIP-44 v2 payload (65,535 plaintext bytes), per the NIP-44 spec. */
    const val MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES = 87_472

    /**
     * Bound for BitChat legacy `v2:` envelopes, which have no spec maximum. The largest one our
     * sender produces is a group message at `GroupMessageDelivery.MAX_CONTENT_LENGTH` code points
     * of four-byte UTF-8, about 573 KB after the three base64 layers. Kept with headroom so the
     * receiver is never stricter than the sender.
     */
    const val MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES = 640 * 1024

    const val MAX_DM_RELAYS = 8

    internal val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

    // Private envelopes

    /** Defaults to [EnvelopeFormat.LEGACY_V2] for backward compatibility with deployed BitChat peers. */
    fun createPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        format: EnvelopeFormat = EnvelopeFormat.LEGACY_V2,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): List<NostrEvent> = NostrPrivateEnvelope.createPrivateMessage(
        content, recipientPubkey, senderIdentity, format, rumorCreatedAt
    )

    fun createBitchatPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        preferredFormat: EnvelopeFormat
    ): List<NostrEvent> = NostrPrivateEnvelope.createBitchatPrivateMessage(
        content, recipientPubkey, senderIdentity, preferredFormat
    )

    fun createNip17PrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        extraRumorTags: List<List<String>> = emptyList(),
        wrapRecipientPubkey: String? = null,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = NostrPrivateEnvelope.createNip17PrivateMessage(
        content, recipientPubkey, senderIdentity, extraRumorTags, wrapRecipientPubkey, rumorCreatedAt
    )

    fun createNip17PrivateMessageWithSelfCopy(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): Nip17Outgoing = NostrPrivateEnvelope.createNip17PrivateMessageWithSelfCopy(
        content, recipientPubkey, senderIdentity, rumorCreatedAt
    )

    fun isGiftWrapAddressed(giftWrap: NostrEvent, recipientPubkeyHex: String): Boolean =
        NostrPrivateEnvelopeReader.isGiftWrapAddressed(giftWrap, recipientPubkeyHex)

    fun decryptPrivateMessageDetailed(
        giftWrap: NostrEvent,
        recipientIdentity: NostrIdentity,
        outerSignatureAlreadyVerified: Boolean = false
    ): DecryptedPrivateMessage? = NostrPrivateEnvelopeReader.decryptPrivateMessageDetailed(
        giftWrap, recipientIdentity, outerSignatureAlreadyVerified
    )

    fun decryptPrivateMessage(
        giftWrap: NostrEvent,
        recipientIdentity: NostrIdentity,
        outerSignatureAlreadyVerified: Boolean = false
    ): Triple<String, String, Int>? = NostrPrivateEnvelopeReader.decryptPrivateMessage(
        giftWrap, recipientIdentity, outerSignatureAlreadyVerified
    )

    // DM relay lists

    fun normalizeRelayUrl(raw: String): String? = DmRelayListEvents.normalizeRelayUrl(raw)

    fun createDmRelayListEvent(
        relayUrls: List<String>,
        senderIdentity: NostrIdentity,
        createdAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = DmRelayListEvents.createDmRelayListEvent(relayUrls, senderIdentity, createdAt)

    fun parseDmRelayList(event: NostrEvent): List<String> = DmRelayListEvents.parseDmRelayList(event)

    // Place Feed

    suspend fun createGeohashTextNote(
        content: String,
        geohash: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null,
        expiresAtSeconds: Long? = null,
        urgent: Boolean = false,
        replyTo: ThreadReference? = null,
        teleported: Boolean = false,
        attachments: List<MediaAttachment> = emptyList(),
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000).toInt(),
        powDifficulty: Int? = null
    ): NostrEvent = PlaceFeedEvents.createGeohashTextNote(
        content = content,
        geohash = geohash,
        senderIdentity = senderIdentity,
        nickname = nickname,
        expiresAtSeconds = expiresAtSeconds,
        urgent = urgent,
        replyTo = replyTo,
        teleported = teleported,
        attachments = attachments,
        createdAtSeconds = createdAtSeconds,
        powDifficulty = powDifficulty
    )

    suspend fun createGeohashReactionEvent(
        emoji: String,
        targetEventID: String,
        targetAuthorPubkey: String?,
        geohash: String,
        senderIdentity: NostrIdentity,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = PlaceFeedEvents.createGeohashReactionEvent(
        emoji, targetEventID, targetAuthorPubkey, geohash, senderIdentity, createdAtSeconds
    )

    suspend fun createDeleteEvent(
        eventID: String,
        senderIdentity: NostrIdentity,
        geohash: String? = null,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = PlaceFeedEvents.createDeleteEvent(eventID, senderIdentity, geohash, createdAtSeconds)

    // Geohash channels and the mesh bridge

    suspend fun createGeohashPresenceEvent(
        geohash: String,
        senderIdentity: NostrIdentity
    ): NostrEvent = GeohashBridgeEvents.createGeohashPresenceEvent(geohash, senderIdentity)

    suspend fun createEphemeralGeohashEvent(
        content: String,
        geohash: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null,
        teleported: Boolean = false
    ): NostrEvent = GeohashBridgeEvents.createEphemeralGeohashEvent(
        content, geohash, senderIdentity, nickname, teleported
    )

    fun createBridgeMeshEvent(
        content: String,
        cell: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null,
        meshSenderId: String? = null,
        meshTimestampMs: Long? = null,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000L).toInt()
    ): NostrEvent = GeohashBridgeEvents.createBridgeMeshEvent(
        content, cell, senderIdentity, nickname, meshSenderId, meshTimestampMs, createdAtSeconds
    )

    fun createBridgePresenceEvent(
        cell: String,
        senderIdentity: NostrIdentity,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000L).toInt()
    ): NostrEvent = GeohashBridgeEvents.createBridgePresenceEvent(cell, senderIdentity, createdAtSeconds)

    // Tags and values of received events

    fun validatedPoWDifficulty(idHex: String, tags: List<List<String>>): Int =
        NostrTagParsing.validatedPoWDifficulty(idHex, tags)

    fun parseThreadReference(tags: List<List<String>>): ThreadReference? =
        NostrTagParsing.parseThreadReference(tags)

    fun parseExpirationEpochSeconds(rawValue: String): Long? =
        NostrTagParsing.parseExpirationEpochSeconds(rawValue)

    fun parseReactionTarget(event: NostrEvent): ReactionTarget? =
        NostrTagParsing.parseReactionTarget(event)

    fun normalizeReactionContent(raw: String): String? = NostrTagParsing.normalizeReactionContent(raw)

    fun imetaTag(attachment: MediaAttachment): List<String> = NostrTagParsing.imetaTag(attachment)

    fun parseMediaAttachments(tags: List<List<String>>): List<MediaAttachment> =
        NostrTagParsing.parseMediaAttachments(tags)

    fun normalizePubkeyHex(raw: String): String? = NostrTagParsing.normalizePubkeyHex(raw)

    internal fun isValidHexIdentifier(value: String): Boolean =
        NostrTagParsing.isValidHexIdentifier(value)
}
