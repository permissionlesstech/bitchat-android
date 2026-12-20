package com.bitchat.android.nostr

import android.util.Log
import com.bitchat.android.net.PublicInternet
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.BreakIterator

/**
 * NIP-17 / NIP-59 Protocol Implementation for Private Direct Messages & Kind-10050 DM Relay Lists.
 *
 * Supports both:
 * - BitChat legacy `v2:` envelopes (XChaCha20-Poly1305) for backward compatibility with deployed
 *   BitChat iOS/Android clients.
 * - Standard NIP-17 / NIP-44 v2 / NIP-59 envelopes (secp256k1 x-only ECDH, HKDF-SHA256,
 *   padded RFC 8439 ChaCha20 + HMAC-SHA256) for interoperability with standard Nostr clients
 *   (Damus, Amethyst, Primal, 0xchat, etc.) and BitChat NIP-44 v2 peers.
 */
/** Thrown when a requested NIP-13 difficulty could not be mined within the iteration budget. */
class PoWMiningFailedException(val difficulty: Int) :
    IllegalStateException("Proof of work at difficulty $difficulty did not finish")

object NostrProtocol {

    private val DIMENSIONS_REGEX = Regex("^[0-9]{1,6}x[0-9]{1,6}$")
    
    private const val TAG = "NostrProtocol"
    private val gson = Gson()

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

    /** Largest base64 NIP-44 v2 payload (65,535 plaintext bytes), per the NIP-44 spec. */
    const val MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES = 87_472

    /**
     * Bound for BitChat legacy `v2:` envelopes, which have no spec maximum. The largest one our
     * sender produces is a group message at `GroupMessageDelivery.MAX_CONTENT_LENGTH` code points
     * of four-byte UTF-8, about 573 KB after the three base64 layers. Kept with headroom so the
     * receiver is never stricter than the sender.
     */
    const val MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES = 640 * 1024

    private fun maximumCiphertextBytes(format: EnvelopeFormat): Int = when (format) {
        EnvelopeFormat.LEGACY_V2 -> MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES
        EnvelopeFormat.NIP44_V2 -> MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES
    }
    const val MAX_DM_RELAYS = 8
    private const val MAX_INNER_TAGS = 256
    private const val MAX_INNER_TAG_ELEMENTS = 16
    private const val MAX_INNER_TAG_ELEMENT_CHARS = 2_048
    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

    private val compactGson = GsonBuilder().disableHtmlEscaping().create()

    /**
     * Create a private message gift-wrap (receiver copy only).
     * Defaults to [EnvelopeFormat.LEGACY_V2] for backward compatibility with deployed BitChat peers.
     */
    fun createPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        format: EnvelopeFormat = EnvelopeFormat.LEGACY_V2,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): List<NostrEvent> {
        if (format == EnvelopeFormat.NIP44_V2) {
            return listOf(
                createNip17PrivateMessage(
                    content = content,
                    recipientPubkey = recipientPubkey,
                    senderIdentity = senderIdentity,
                    rumorCreatedAt = rumorCreatedAt
                )
            )
        }

        val normalizedRecipient = normalizeHexPubkey(recipientPubkey)
        Log.d(TAG, "Creating legacy private message for recipient: ${normalizedRecipient.take(16)}...")

        // 1. Create the rumor (unsigned kind 14) with p-tag
        val rumorBase = NostrEvent(
            pubkey = senderIdentity.publicKeyHex.lowercase(),
            createdAt = rumorCreatedAt,
            kind = NostrKind.DIRECT_MESSAGE,
            tags = listOf(listOf("p", normalizedRecipient)),
            content = content
        )
        val rumor = rumorBase.copy(id = rumorBase.computeEventIdHex())

        // 2. Seal the rumor with randomized past timestamp (inside iOS's 24-hour lookback)
        val sealedEvent = createSeal(
            rumor = rumor,
            recipientPubkey = normalizedRecipient,
            senderPrivateKey = senderIdentity.privateKeyHex,
            senderPublicKey = senderIdentity.publicKeyHex.lowercase(),
            format = EnvelopeFormat.LEGACY_V2
        )

        // 3. Gift wrap to recipient (kind 1059) with ephemeral key
        val giftWrapToRecipient = createGiftWrap(
            seal = sealedEvent,
            recipientPubkey = normalizedRecipient,
            format = EnvelopeFormat.LEGACY_V2
        )
        Log.d(TAG, "Created legacy gift wrap: toRecipient=${giftWrapToRecipient.id.take(16)}...")
        return listOf(giftWrapToRecipient)
    }

    /**
     * Creates a BitChat-embedded (`bitchat1:`) private message in [preferredFormat].
     *
     * A NIP-44 v2 layer carries at most [Nip44v2.MAX_PLAINTEXT_SIZE] bytes, which is less than the
     * largest payload BitChat senders accept (e.g. a maximum-length group message). When the
     * content does not fit, this falls back to [EnvelopeFormat.LEGACY_V2], which every BitChat
     * receiver still reads, instead of failing the send on every retry.
     */
    fun createBitchatPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        preferredFormat: EnvelopeFormat
    ): List<NostrEvent> {
        if (preferredFormat == EnvelopeFormat.NIP44_V2) {
            try {
                return createPrivateMessage(content, recipientPubkey, senderIdentity, EnvelopeFormat.NIP44_V2)
            } catch (_: Nip44v2.Nip44v2Exception.InvalidPlaintextLength) {
                Log.d(TAG, "Payload exceeds NIP-44 v2 bounds; using the legacy envelope")
            }
        }
        return createPrivateMessage(content, recipientPubkey, senderIdentity, EnvelopeFormat.LEGACY_V2)
    }

    /**
     * Create a standard NIP-17 / NIP-44 v2 / NIP-59 private DM gift-wrap (kind 1059).
     */
    fun createNip17PrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        extraRumorTags: List<List<String>> = emptyList(),
        wrapRecipientPubkey: String? = null,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent {
        val rumor = createNip17Rumor(content, recipientPubkey, senderIdentity, extraRumorTags, rumorCreatedAt)
        return wrapNip17Rumor(rumor, normalizeHexPubkey(wrapRecipientPubkey ?: recipientPubkey), senderIdentity)
    }

    /** A standard NIP-17 DM: the recipient's gift wrap and the sender's own copy of the same rumor. */
    data class Nip17Outgoing(
        val rumorId: String,
        val toRecipient: NostrEvent,
        val selfCopy: NostrEvent
    )

    /**
     * Creates a standard NIP-17 DM and, as NIP-17 asks of senders, a copy of the same rumor
     * gift-wrapped to [senderIdentity], so other clients on this account can show it as sent.
     */
    fun createNip17PrivateMessageWithSelfCopy(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        rumorCreatedAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): Nip17Outgoing {
        val rumor = createNip17Rumor(content, recipientPubkey, senderIdentity, emptyList(), rumorCreatedAt)
        return Nip17Outgoing(
            rumorId = rumor.id,
            toRecipient = wrapNip17Rumor(rumor, normalizeHexPubkey(recipientPubkey), senderIdentity),
            selfCopy = wrapNip17Rumor(rumor, normalizeHexPubkey(senderIdentity.publicKeyHex), senderIdentity)
        )
    }

    private fun createNip17Rumor(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        extraRumorTags: List<List<String>>,
        rumorCreatedAt: Int
    ): NostrEvent {
        val rumorTags = buildList(1 + extraRumorTags.size) {
            add(listOf("p", normalizeHexPubkey(recipientPubkey)))
            addAll(extraRumorTags)
        }
        val rumorBase = NostrEvent(
            pubkey = normalizeHexPubkey(senderIdentity.publicKeyHex),
            createdAt = rumorCreatedAt,
            kind = NostrKind.DIRECT_MESSAGE,
            tags = rumorTags,
            content = content,
            sig = null
        )
        return rumorBase.copy(id = rumorBase.computeEventIdHex())
    }

    private fun wrapNip17Rumor(
        rumor: NostrEvent,
        wrapTarget: String,
        senderIdentity: NostrIdentity
    ): NostrEvent {
        val seal = createSeal(
            rumor = rumor,
            recipientPubkey = wrapTarget,
            senderPrivateKey = senderIdentity.privateKeyHex,
            senderPublicKey = normalizeHexPubkey(senderIdentity.publicKeyHex),
            format = EnvelopeFormat.NIP44_V2
        )
        return createGiftWrap(
            seal = seal,
            recipientPubkey = wrapTarget,
            format = EnvelopeFormat.NIP44_V2
        )
    }

    /**
     * Checks whether the outer tags of [giftWrap] address [recipientPubkeyHex] and no other key.
     * Matches iOS `NostrProtocol.isGiftWrapAddressed`.
     */
    fun isGiftWrapAddressed(giftWrap: NostrEvent, recipientPubkeyHex: String): Boolean {
        val normalizedRecipient = recipientPubkeyHex.lowercase()
        if (!HEX_64_REGEX.matches(normalizedRecipient)) return false

        if (giftWrap.content.startsWith("v2:")) {
            return giftWrap.tags.size == 1 &&
                giftWrap.tags[0].size == 2 &&
                giftWrap.tags[0][0] == "p" &&
                giftWrap.tags[0][1].equals(normalizedRecipient, ignoreCase = true)
        }
        val pTags = giftWrap.tags.filter { it.firstOrNull() == "p" }
        if (pTags.isEmpty()) return false
        return pTags.all { tag ->
            tag.size >= 2 && tag[1].equals(normalizedRecipient, ignoreCase = true)
        }
    }

    /**
     * Decrypt a received private envelope (auto-detecting BitChat legacy `v2:` vs. standard NIP-44 v2)
     * with strict fail-closed NIP-59 / NIP-17 validation.
     */
    fun decryptPrivateMessageDetailed(
        giftWrap: NostrEvent,
        recipientIdentity: NostrIdentity,
        outerSignatureAlreadyVerified: Boolean = false
    ): DecryptedPrivateMessage? {
        return try {
            // 0. Bound and authenticate the untrusted outer envelope before any decryption work.
            val outerFormat = if (giftWrap.content.startsWith("v2:")) {
                EnvelopeFormat.LEGACY_V2
            } else {
                EnvelopeFormat.NIP44_V2
            }
            if (giftWrap.content.toByteArray(Charsets.UTF_8).size > maximumCiphertextBytes(outerFormat)) {
                Log.w(TAG, "Rejecting DM: oversized outer envelope ciphertext")
                return null
            }
            if (giftWrap.kind != NostrKind.GIFT_WRAP) {
                Log.w(TAG, "Rejecting DM: unexpected outer kind=${giftWrap.kind}")
                return null
            }
            val recipientHex = recipientIdentity.publicKeyHex.lowercase()
            if (!isGiftWrapAddressed(giftWrap, recipientHex)) {
                Log.w(TAG, "Rejecting DM: gift wrap is not exclusively addressed to recipient")
                return null
            }
            if (!outerSignatureAlreadyVerified && !giftWrap.isValidSignature()) {
                Log.w(TAG, "Rejecting DM: invalid outer gift wrap signature")
                return null
            }

            // 1. Unwrap the gift wrap
            val seal = unwrapGiftWrap(giftWrap, recipientIdentity.privateKeyHex, outerFormat)
                ?: return null

            // 2. Authenticate the seal: kind 13, empty tags (NIP-59), valid sender signature.
            if (seal.kind != NostrKind.SEAL || seal.tags.isNotEmpty() || !seal.isValidSignature()) {
                Log.w(TAG, "Rejecting DM: malformed seal or invalid seal signature")
                return null
            }

            // 3. Require consistent inner/outer format to prevent downgrade or format confusion.
            val innerFormat = if (seal.content.startsWith("v2:")) {
                EnvelopeFormat.LEGACY_V2
            } else {
                EnvelopeFormat.NIP44_V2
            }
            if (innerFormat != outerFormat) {
                Log.w(TAG, "Rejecting DM: mismatched inner/outer envelope format")
                return null
            }

            // 4. Open the seal
            val rumor = openSeal(seal, recipientIdentity.privateKeyHex, innerFormat)
                ?: return null

            // 5. Validate the unsigned inner rumor and bind sender to seal signer.
            if (rumor.kind != NostrKind.DIRECT_MESSAGE || rumor.sig != null) {
                Log.w(TAG, "Rejecting DM: rumor must be unsigned kind 14")
                return null
            }
            if (!seal.pubkey.equals(rumor.pubkey, ignoreCase = true)) {
                Log.w(TAG, "Rejecting DM: seal pubkey does not match rumor pubkey")
                return null
            }

            val validInnerTags = when (innerFormat) {
                EnvelopeFormat.LEGACY_V2 -> validLegacyInnerMessageTags(rumor.tags, recipientHex)
                EnvelopeFormat.NIP44_V2 -> validNip17InnerMessageTags(
                    rumor.tags,
                    recipientPubkeyHex = recipientHex,
                    senderPubkeyHex = seal.pubkey.lowercase()
                )
            }
            if (!validInnerTags) {
                Log.w(TAG, "Rejecting DM: invalid inner rumor tags for format=$innerFormat")
                return null
            }

            val canonicalRumorId = rumor.computeEventIdHex()
            if (rumor.id.isNotEmpty() && !rumor.id.equals(canonicalRumorId, ignoreCase = true)) {
                Log.w(TAG, "Rejecting DM: claimed rumor ID does not match canonical NIP-01 digest")
                return null
            }

            DecryptedPrivateMessage(
                content = rumor.content,
                senderPubkey = seal.pubkey.lowercase(),
                timestamp = rumor.createdAt,
                format = innerFormat,
                rumorId = canonicalRumorId,
                rumorTags = rumor.tags
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt private message: ${e.message}")
            null
        }
    }

    /**
     * Decrypt a received NIP-17 / BitChat private message.
     * Returns (content, senderPubkey, timestamp) or null if validation/decryption fails.
     */
    fun decryptPrivateMessage(
        giftWrap: NostrEvent,
        recipientIdentity: NostrIdentity,
        outerSignatureAlreadyVerified: Boolean = false
    ): Triple<String, String, Int>? {
        val detailed = decryptPrivateMessageDetailed(
            giftWrap = giftWrap,
            recipientIdentity = recipientIdentity,
            outerSignatureAlreadyVerified = outerSignatureAlreadyVerified
        ) ?: return null
        return Triple(detailed.content, detailed.senderPubkey, detailed.timestamp)
    }

    /**
     * Validates and normalizes a public-internet `wss://` relay URL.
     *
     * Rejects non-`wss://` schemes, credentials, queries, fragments, localhost, `.local`,
     * `.internal`, `.home.arpa`, `.onion`, private/link-local/reserved IP literals, and
     * malformed URLs via [PublicInternet.httpsUrl].
     */
    fun normalizeRelayUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("wss://", ignoreCase = true)) return null
        if ('?' in trimmed || '#' in trimmed) return null

        val httpsEquivalent = "https://" + trimmed.substring(6)
        val parsed = PublicInternet.httpsUrl(httpsEquivalent) ?: return null
        if (parsed.encodedQuery != null || parsed.fragment != null) return null

        val portSuffix = if (parsed.port != 443) ":${parsed.port}" else ""
        val normalizedPath = parsed.encodedPath.let { path ->
            if (path == "/") "" else path.trimEnd('/')
        }
        return "wss://${parsed.host}$portSuffix$normalizedPath"
    }

    /**
     * Create a signed NIP-17 kind-10050 DM relay list event.
     * Filters to valid public `wss://` relay URLs, deduplicates, and caps at [MAX_DM_RELAYS].
     */
    fun createDmRelayListEvent(
        relayUrls: List<String>,
        senderIdentity: NostrIdentity,
        createdAt: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent {
        val sanitized = relayUrls
            .mapNotNull(::normalizeRelayUrl)
            .distinct()
            .take(MAX_DM_RELAYS)
        val tags = sanitized.map { listOf("relay", it) }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex.lowercase(),
            createdAt = createdAt,
            kind = NostrKind.DM_RELAY_LIST,
            tags = tags,
            content = ""
        )
        return event.sign(senderIdentity.privateKeyHex)
    }

    /**
     * Parses valid public `wss://` relay URLs from a verified NIP-17 kind-10050 event.
     * Returns an empty list if kind or signature verification fails.
     */
    fun parseDmRelayList(event: NostrEvent): List<String> {
        if (event.kind != NostrKind.DM_RELAY_LIST || !event.isValidSignature()) {
            return emptyList()
        }
        val seen = LinkedHashSet<String>()
        for (tag in event.tags) {
            if (tag.size >= 2 && tag[0] == "relay") {
                val normalized = normalizeRelayUrl(tag[1]) ?: continue
                seen.add(normalized)
                if (seen.size >= MAX_DM_RELAYS) break
            }
        }
        return seen.toList()
    }

    /**
     * Create a geohash-scoped text note (kind 1) for Place Feed, compatible with iOS
     * `NostrProtocol.createGeohashTextNote`. Supports optional NIP-40 expiration, urgency,
     * teleport marker, NIP-10 thread reply tags, NIP-92 `imeta` attachments, and optional
     * NIP-13 Proof-of-Work mining.
     */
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
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash.lowercase()))

        val trimmedNick = nickname?.trim()
        if (!trimmedNick.isNullOrEmpty()) {
            tags.add(listOf("n", trimmedNick))
        }

        if (expiresAtSeconds != null && expiresAtSeconds > 0L) {
            tags.add(listOf("expiration", expiresAtSeconds.toString()))
        }

        if (urgent) {
            tags.add(listOf("t", "urgent"))
        }

        if (teleported) {
            tags.add(listOf("t", "teleport"))
        }

        if (replyTo != null && isValidHexIdentifier(replyTo.rootEventID)) {
            val rootId = replyTo.rootEventID.lowercase()
            tags.add(listOf("e", rootId, "", "root"))
            val directReply = replyTo.replyEventID?.lowercase()
            if (directReply != null && directReply != rootId && isValidHexIdentifier(directReply)) {
                tags.add(listOf("e", directReply, "", "reply"))
            }
            val authorPubkey = replyTo.replyAuthorPubkey?.lowercase()
            if (authorPubkey != null && isValidHexIdentifier(authorPubkey)) {
                tags.add(listOf("p", authorPubkey))
            }
        }

        for (attachment in attachments.take(MAX_ATTACHMENTS_PER_NOTE)) {
            tags.add(imetaTag(attachment))
        }

        var event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.TEXT_NOTE,
            tags = tags,
            content = content
        )

        val effectivePow = powDifficulty ?: run {
            val powSettings = PoWPreferenceManager.getCurrentSettings()
            if (powSettings.enabled && powSettings.difficulty > 0) powSettings.difficulty else 0
        }
        if (effectivePow > 0) {
            try {
                PoWPreferenceManager.startMining()
                // Expected work is 2^difficulty hashes; allow ~5x that so a requested difficulty
                // almost never runs out of iterations.
                val budget = if (effectivePow >= 30) Int.MAX_VALUE
                else maxOf(2_000_000L, (1L shl effectivePow) * 5L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                // Fail closed: never silently publish an unmined note when PoW was requested.
                event = NostrProofOfWork.mineEvent(
                    event = event,
                    targetDifficulty = effectivePow,
                    maxIterations = budget
                ) ?: throw PoWMiningFailedException(effectivePow)
            } finally {
                PoWPreferenceManager.stopMining()
            }
        }

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create a NIP-25 reaction (kind 7) targeting a Place Feed post or reply.
     * Carries the place's `g` tag so the single per-place subscription receives both posts
     * and reactions without extra Tor sockets. Matches iOS `createGeohashReactionEvent`.
     */
    suspend fun createGeohashReactionEvent(
        emoji: String,
        targetEventID: String,
        targetAuthorPubkey: String?,
        geohash: String,
        senderIdentity: NostrIdentity,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = withContext(Dispatchers.Default) {
        val normalizedEmoji = normalizeReactionContent(emoji) ?: "❤️"
        val tags = mutableListOf(
            listOf("g", geohash.lowercase()),
            listOf("e", targetEventID.trim().lowercase())
        )
        val author = targetAuthorPubkey?.trim()?.lowercase()
        if (author != null && isValidHexIdentifier(author)) {
            tags.add(listOf("p", author))
        }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.REACTION,
            tags = tags,
            content = normalizedEmoji
        )
        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create a NIP-09 deletion request (kind 5) for one of our own events.
     * Matches iOS `createDeleteEvent`.
     */
    suspend fun createDeleteEvent(
        eventID: String,
        senderIdentity: NostrIdentity,
        geohash: String? = null,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000).toInt()
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf(listOf("e", eventID.trim().lowercase()))
        val normGeohash = geohash?.trim()?.lowercase()
        if (!normGeohash.isNullOrEmpty()) {
            tags.add(listOf("g", normGeohash))
        }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.DELETION,
            tags = tags,
            content = ""
        )
        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Passive read-only NIP-13 PoW validator matching iOS `validatedPoWDifficulty`.
     * Returns the committed target difficulty if `["nonce", <nonce>, <target>]` is valid
     * (`1..256`) and the event ID meets at least that many leading zero bits; else 0.
     */
    fun validatedPoWDifficulty(idHex: String, tags: List<List<String>>): Int {
        val nonceTag = tags.firstOrNull { it.size >= 3 && it[0] == "nonce" } ?: return 0
        val committed = nonceTag[2].toIntOrNull() ?: return 0
        if (committed <= 0 || committed > 256) return 0
        val normalizedId = idHex.trim().lowercase()
        if (normalizedId.length != 64 || !isValidHexIdentifier(normalizedId)) return 0
        val leadingZeros = NostrProofOfWork.calculateDifficulty(normalizedId)
        return if (leadingZeros >= committed) committed else 0
    }

    /**
     * Parse a NIP-10 thread reference from a kind-1 note's tags.
     * Prefers marked `e` tags (`root` / `reply`, ignoring `mention`); falls back to
     * positional `e` tags when no markers are present. Matches iOS `parseThreadReference`.
     */
    fun parseThreadReference(tags: List<List<String>>): ThreadReference? {
        var markedRoot: String? = null
        var markedReply: String? = null
        val positionalEventIDs = mutableListOf<String>()
        var replyAuthorPubkey: String? = null

        for (tag in tags) {
            if (tag.size < 2) continue
            when (tag[0].lowercase()) {
                "e" -> {
                    val candidate = tag[1].trim().lowercase()
                    if (!isValidHexIdentifier(candidate)) continue
                    val marker = if (tag.size >= 4) tag[3].trim().lowercase() else ""
                    when (marker) {
                        "root" -> if (markedRoot == null) markedRoot = candidate
                        "reply" -> markedReply = candidate
                        "mention" -> continue
                        else -> positionalEventIDs.add(candidate)
                    }
                }
                "p" -> {
                    val candidate = tag[1].trim().lowercase()
                    if (isValidHexIdentifier(candidate)) {
                        replyAuthorPubkey = candidate
                    }
                }
            }
        }

        if (markedRoot != null) {
            return ThreadReference(
                rootEventID = markedRoot,
                replyEventID = if (markedReply == markedRoot) null else markedReply,
                replyAuthorPubkey = replyAuthorPubkey
            )
        }
        if (markedReply != null) {
            return ThreadReference(
                rootEventID = markedReply,
                replyEventID = null,
                replyAuthorPubkey = replyAuthorPubkey
            )
        }
        val first = positionalEventIDs.firstOrNull() ?: return null
        val last = if (positionalEventIDs.size > 1) positionalEventIDs.last() else null
        return ThreadReference(
            rootEventID = first,
            replyEventID = if (last == first) null else last,
            replyAuthorPubkey = replyAuthorPubkey
        )
    }

    /**
     * Parse a NIP-40 `expiration` tag value (Unix seconds).
     * Non-numeric, negative, or out-of-range values return null cleanly.
     */
    fun parseExpirationEpochSeconds(rawValue: String): Long? {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toLongOrNull() ?: return null
        return if (parsed > 0L) parsed else null
    }

    /**
     * Parse a NIP-25 kind-7 reaction event into its target event ID and normalized display
     * emoji. NIP-25 puts the reacted-to event last when other `e` references (e.g. a thread
     * root) are included, so the last valid `e` tag is the target; our own reactions, like
     * iOS's, carry exactly one.
     */
    fun parseReactionTarget(event: NostrEvent): ReactionTarget? {
        if (event.kind != NostrKind.REACTION) return null
        val emoji = normalizeReactionContent(event.content) ?: return null
        val target = event.tags.asReversed().firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("e", ignoreCase = true)) {
                tag[1].trim().lowercase().takeIf { isValidHexIdentifier(it) }
            } else {
                null
            }
        } ?: return null
        return ReactionTarget(targetEventID = target, emoji = emoji)
    }

    /**
     * Normalize NIP-25 reaction content: empty or `"+"` maps to `"❤️"`, `"-"` is ignored,
     * and custom strings are restricted to a single emoji grapheme cluster (<= 16 UTF-8 bytes)
     * so arbitrary text cannot render as a reaction pill. Matches iOS `normalizeReactionContent`.
     */
    fun normalizeReactionContent(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "+") return "❤️"
        if (trimmed == "-") return null
        if (trimmed.toByteArray(Charsets.UTF_8).size > 16) return null

        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(trimmed)
        var graphemeCount = 0
        while (iterator.next() != BreakIterator.DONE) {
            graphemeCount++
            if (graphemeCount > 1) return null
        }
        if (graphemeCount != 1) return null

        var hasEmojiCodepoint = false
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            i += Character.charCount(cp)
            if (isEmojiScalar(cp)) {
                hasEmojiCodepoint = true
                break
            }
        }
        return if (hasEmojiCodepoint) trimmed else null
    }

    private fun isEmojiScalar(cp: Int): Boolean {
        if (cp == 0xFE0F) return true
        if (cp in 0x1F000..0x1FAFF) return true
        if (cp in 0x2600..0x27BF) return true
        if (cp in 0x2300..0x23FF) return true
        if (cp in 0x2B00..0x2BFF) return true
        if (cp == 0x203C || cp == 0x2049 || cp == 0x2122 || cp == 0x2139 ||
            cp == 0x00A9 || cp == 0x00AE || cp == 0x3030 || cp == 0x303D ||
            cp == 0x3297 || cp == 0x3299
        ) return true
        return cp > 0x7F && Character.getType(cp) == Character.OTHER_SYMBOL.toInt()
    }

    /** Encode a [MediaAttachment] as a NIP-92 `imeta` tag matching iOS. */
    fun imetaTag(attachment: MediaAttachment): List<String> {
        val fields = mutableListOf(
            "imeta",
            "url ${attachment.url}",
            "m ${attachment.mimeType.lowercase()}",
            "x ${attachment.sha256Hex.lowercase()}"
        )
        attachment.sizeBytes?.takeIf { it > 0 }?.let { fields.add("size $it") }
        attachment.dimensions?.trim()?.takeIf { it.isNotEmpty() }?.let { fields.add("dim $it") }
        return fields
    }

    /**
     * Parse up to [MAX_ATTACHMENTS_PER_NOTE] validated NIP-92 `imeta` tags.
     * Rejects non-HTTPS URLs, local/private hosts, non-image MIME types, and missing/invalid
     * 64-char SHA-256 digests (`x`). Matches iOS `parseMediaAttachments`.
     */
    fun parseMediaAttachments(tags: List<List<String>>): List<MediaAttachment> {
        val attachments = mutableListOf<MediaAttachment>()
        val seenHashes = mutableSetOf<String>()

        for (tag in tags) {
            if (tag.size < 2 || !tag[0].equals("imeta", ignoreCase = true)) continue
            var urlString: String? = null
            // Fail closed: a missing or over-long `m` field rejects the attachment rather than
            // defaulting to an image type.
            var mimeType: String? = null
            var mimeInvalid = false
            var sha256Hex: String? = null
            var sizeBytes: Int? = null
            var dimensions: String? = null

            for (idx in 1 until tag.size) {
                val field = tag[idx]
                val spaceIdx = field.indexOf(' ')
                if (spaceIdx <= 0) continue
                val key = field.substring(0, spaceIdx).lowercase()
                val value = field.substring(spaceIdx + 1).trim()
                if (value.isEmpty()) continue
                when (key) {
                    "url" -> urlString = value
                    "m" -> if (value.length <= 64) mimeType = value.lowercase() else mimeInvalid = true
                    "x" -> {
                        val lower = value.lowercase()
                        if (lower.length == 64 && isValidHexIdentifier(lower)) {
                            sha256Hex = lower
                        }
                    }
                    "size" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { sizeBytes = it }
                    // Untrusted layout input: keep only plain "WxH" positive integers.
                    "dim" -> dimensions = value.lowercase().takeIf { DIMENSIONS_REGEX.matches(it) }
                        ?.takeIf { dim -> dim.split('x').all { (it.toIntOrNull() ?: 0) in 1..100_000 } }
                }
            }

            val rawUrl = urlString ?: continue
            val validatedUrl = PublicInternet.httpsUrl(rawUrl)?.toString() ?: continue
            val hash = sha256Hex ?: continue
            if (mimeInvalid) continue
            val mime = mimeType?.takeIf { it.startsWith("image/") } ?: continue
            if (!seenHashes.add(hash)) continue

            attachments.add(
                MediaAttachment(
                    url = validatedUrl,
                    mimeType = mime,
                    sha256Hex = hash,
                    sizeBytes = sizeBytes,
                    dimensions = dimensions
                )
            )
            if (attachments.size >= MAX_ATTACHMENTS_PER_NOTE) break
        }
        return attachments
    }

    /**
     * Decode either a 64-character hex pubkey or an `npub1...` Bech32 string
     * into canonical lowercase 64-char hex. Matches iOS `normalizePubkeyHex`.
     */
    fun normalizePubkeyHex(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("npub1")) {
            return try {
                val (hrp, data) = Bech32.decode(lower)
                if (hrp == "npub" && data.size == 32) data.toHexString().lowercase() else null
            } catch (_: Exception) {
                null
            }
        }
        return if (lower.length == 64 && isValidHexIdentifier(lower)) lower else null
    }

    internal fun isValidHexIdentifier(value: String): Boolean {
        if (value.isEmpty() || value.length > 64) return false
        return value.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
        }
    }

    /**
     * Create a geohash-scoped presence event (kind 20001)
     * Has no content and no nickname, used for participant counting
     */
    suspend fun createGeohashPresenceEvent(
        geohash: String,
        senderIdentity: NostrIdentity
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash))

        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = tags,
            content = ""
        )

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create a geohash-scoped ephemeral public message (kind 20000).
     * Includes Proof of Work mining if enabled in settings.
     */
    suspend fun createEphemeralGeohashEvent(
        content: String,
        geohash: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null,
        teleported: Boolean = false
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash))

        if (!nickname.isNullOrEmpty()) {
            tags.add(listOf("n", nickname))
        }

        if (teleported) {
            // Use tag consistent with event handlers ("t","teleport")
            tags.add(listOf("t", "teleport"))
        }

        var event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = tags,
            content = content
        )

        // Check if Proof of Work is enabled
        val powSettings = PoWPreferenceManager.getCurrentSettings()
        if (powSettings.enabled && powSettings.difficulty > 0) {
            Log.d(TAG, "PoW enabled for geohash event: difficulty=${powSettings.difficulty}")

            try {
                PoWPreferenceManager.startMining()

                val minedEvent = NostrProofOfWork.mineEvent(
                    event = event,
                    targetDifficulty = powSettings.difficulty,
                    maxIterations = 2_000_000
                )

                if (minedEvent != null) {
                    event = minedEvent
                    val actualDifficulty = NostrProofOfWork.calculateDifficulty(event.id)
                    Log.d(TAG, "PoW mining successful: target=${powSettings.difficulty}, actual=$actualDifficulty, nonce=${NostrProofOfWork.getNonce(event)}")
                } else {
                    Log.w(TAG, "PoW mining failed, proceeding without PoW")
                }
            } finally {
                PoWPreferenceManager.stopMining()
            }
        }

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create an iOS-compatible public `#mesh` rendezvous event (kind 20000) tagged with `r`
     * (precision-6 cell), optional `n` (nickname), and optional `m` (`[stableId, meshSenderId,
     * timestampMs]`) for radio/bridge duplicate reconciliation.
     */
    fun createBridgeMeshEvent(
        content: String,
        cell: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null,
        meshSenderId: String? = null,
        meshTimestampMs: Long? = null,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000L).toInt()
    ): NostrEvent {
        val tags = mutableListOf(listOf("r", cell))
        nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { tags += listOf("n", it) }
        val sender = meshSenderId?.trim()?.takeIf { it.isNotEmpty() }
        if (sender != null && meshTimestampMs != null) {
            val stableId = com.bitchat.android.model.MeshMessageIdentity.stableID(
                sender,
                meshTimestampMs,
                content
            )
            tags += listOf("m", stableId, sender, meshTimestampMs.toString())
        }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = tags,
            content = content
        )
        return senderIdentity.signEvent(event)
    }

    /** Create an iOS-compatible mesh-bridge presence heartbeat (kind 20001) tagged with `r`. */
    fun createBridgePresenceEvent(
        cell: String,
        senderIdentity: NostrIdentity,
        createdAtSeconds: Int = (System.currentTimeMillis() / 1000L).toInt()
    ): NostrEvent {
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = listOf(listOf("r", cell)),
            content = ""
        )
        return senderIdentity.signEvent(event)
    }
    
    // MARK: - Private Methods

    private fun normalizeHexPubkey(pubkeyHex: String): String {
        val normalized = pubkeyHex.trim().lowercase()
        require(HEX_64_REGEX.matches(normalized) && NostrCrypto.isValidPublicKey(normalized)) {
            "Invalid 32-byte hex Nostr public key"
        }
        return normalized
    }

    private fun validLegacyInnerMessageTags(
        tags: List<List<String>>,
        recipientPubkeyHex: String
    ): Boolean {
        if (tags.isEmpty()) return true
        return tags.size == 1 &&
            tags[0].size == 2 &&
            tags[0][0] == "p" &&
            tags[0][1].equals(recipientPubkeyHex, ignoreCase = true)
    }

    private fun validNip17InnerMessageTags(
        tags: List<List<String>>,
        recipientPubkeyHex: String,
        senderPubkeyHex: String
    ): Boolean {
        if (tags.isEmpty()) return true
        val pTags = tags.filter { it.firstOrNull() == "p" }
        if (pTags.isEmpty()) return false
        val addressesRecipient = pTags.any { tag ->
            tag.size >= 2 && tag[1].equals(recipientPubkeyHex, ignoreCase = true)
        }
        val isSelfCopy = senderPubkeyHex.equals(recipientPubkeyHex, ignoreCase = true) &&
            pTags.any { tag -> tag.size >= 2 && HEX_64_REGEX.matches(tag[1].lowercase()) }
        return addressesRecipient || isSelfCopy
    }

    private fun createSeal(
        rumor: NostrEvent,
        recipientPubkey: String,
        senderPrivateKey: String,
        senderPublicKey: String,
        format: EnvelopeFormat
    ): NostrEvent {
        val rumorJson = compactGson.toJson(rumor)
        val encrypted = encryptLayer(
            plaintext = rumorJson,
            recipientPubkeyHex = recipientPubkey,
            senderPrivateKeyHex = senderPrivateKey,
            format = format
        )

        val seal = NostrEvent(
            pubkey = senderPublicKey,
            createdAt = NostrCrypto.randomizeTimestampUpToPast(),
            kind = NostrKind.SEAL,
            tags = emptyList(),
            content = encrypted
        )

        // NIP-59 requires the seal to be signed by the sender identity key.
        return seal.sign(senderPrivateKey)
    }

    private fun createGiftWrap(
        seal: NostrEvent,
        recipientPubkey: String,
        format: EnvelopeFormat
    ): NostrEvent {
        val sealJson = compactGson.toJson(seal)

        // Create new ephemeral key for gift wrap
        val (wrapPrivateKey, wrapPublicKey) = NostrCrypto.generateKeyPair()

        val encrypted = encryptLayer(
            plaintext = sealJson,
            recipientPubkeyHex = recipientPubkey,
            senderPrivateKeyHex = wrapPrivateKey,
            format = format
        )

        val giftWrap = NostrEvent(
            pubkey = wrapPublicKey,
            createdAt = NostrCrypto.randomizeTimestampUpToPast(),
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", recipientPubkey)),
            content = encrypted
        )

        return giftWrap.sign(wrapPrivateKey)
    }

    private fun encryptLayer(
        plaintext: String,
        recipientPubkeyHex: String,
        senderPrivateKeyHex: String,
        format: EnvelopeFormat
    ): String {
        return when (format) {
            EnvelopeFormat.LEGACY_V2 -> NostrCrypto.encryptLegacyBitChatEnvelope(
                plaintext = plaintext,
                recipientPublicKeyHex = recipientPubkeyHex,
                senderPrivateKeyHex = senderPrivateKeyHex
            )
            EnvelopeFormat.NIP44_V2 -> {
                val convKey = Nip44v2.conversationKey(senderPrivateKeyHex, recipientPubkeyHex)
                try {
                    Nip44v2.encrypt(plaintext = plaintext, conversationKey = convKey)
                } finally {
                    convKey.fill(0)
                }
            }
        }
    }

    private fun decryptLayer(
        ciphertext: String,
        senderPubkeyHex: String,
        recipientPrivateKeyHex: String,
        format: EnvelopeFormat
    ): String? {
        if (ciphertext.toByteArray(Charsets.UTF_8).size > maximumCiphertextBytes(format)) {
            return null
        }
        return when (format) {
            EnvelopeFormat.LEGACY_V2 -> NostrCrypto.decryptLegacyBitChatEnvelope(
                ciphertext = ciphertext,
                senderPublicKeyHex = senderPubkeyHex,
                recipientPrivateKeyHex = recipientPrivateKeyHex
            )
            EnvelopeFormat.NIP44_V2 -> {
                if (!Nip44v2.isLikelyNip44v2Payload(ciphertext)) return null
                val convKey = Nip44v2.conversationKey(recipientPrivateKeyHex, senderPubkeyHex)
                try {
                    Nip44v2.decrypt(payload = ciphertext, conversationKey = convKey)
                } finally {
                    convKey.fill(0)
                }
            }
        }
    }

    private fun unwrapGiftWrap(
        giftWrap: NostrEvent,
        recipientPrivateKey: String,
        format: EnvelopeFormat
    ): NostrEvent? {
        return try {
            val decrypted = decryptLayer(
                ciphertext = giftWrap.content,
                senderPubkeyHex = giftWrap.pubkey,
                recipientPrivateKeyHex = recipientPrivateKey,
                format = format
            ) ?: return null
            parseInnerEventJson(decrypted, maximumCiphertextBytes(format))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unwrap gift wrap: ${e.message}")
            null
        }
    }

    private fun openSeal(
        seal: NostrEvent,
        recipientPrivateKey: String,
        format: EnvelopeFormat
    ): NostrEvent? {
        return try {
            val decrypted = decryptLayer(
                ciphertext = seal.content,
                senderPubkeyHex = seal.pubkey,
                recipientPrivateKeyHex = recipientPrivateKey,
                format = format
            ) ?: return null
            parseInnerEventJson(decrypted, maximumCiphertextBytes(format))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open seal: ${e.message}")
            null
        }
    }

    private fun parseInnerEventJson(decryptedJson: String, maximumBytes: Int): NostrEvent? {
        if (decryptedJson.toByteArray(Charsets.UTF_8).size > maximumBytes) {
            return null
        }
        val jsonElement = JsonParser.parseString(decryptedJson)
        if (!jsonElement.isJsonObject) return null

        val jsonObject = jsonElement.asJsonObject
        val pubkey = jsonObject.get("pubkey")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val createdAt = jsonObject.get("created_at")?.takeIf { it.isJsonPrimitive }?.asInt ?: return null
        val kind = jsonObject.get("kind")?.takeIf { it.isJsonPrimitive }?.asInt ?: return null
        val content = jsonObject.get("content")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val tagsElement = jsonObject.get("tags") ?: return null
        if (!tagsElement.isJsonArray) return null
        val tags = parseTagsFromJson(tagsElement.asJsonArray) ?: return null
        val id = jsonObject.get("id")?.takeIf { !it.isJsonNull }?.let {
            if (it.isJsonPrimitive) it.asString else return null
        } ?: ""
        val sig = jsonObject.get("sig")?.takeIf { !it.isJsonNull }?.let {
            if (it.isJsonPrimitive) it.asString else return null
        }

        return NostrEvent(
            id = id,
            pubkey = pubkey,
            createdAt = createdAt,
            kind = kind,
            tags = tags,
            content = content,
            sig = sig
        )
    }

    private fun parseTagsFromJson(tagsArray: JsonArray): List<List<String>>? {
        if (tagsArray.size() > MAX_INNER_TAGS) return null
        return try {
            val result = ArrayList<List<String>>(tagsArray.size())
            for (tagElement in tagsArray) {
                if (!tagElement.isJsonArray) return null
                val tagArray = tagElement.asJsonArray
                if (tagArray.size() > MAX_INNER_TAG_ELEMENTS) return null
                val elements = ArrayList<String>(tagArray.size())
                for (el in tagArray) {
                    if (!el.isJsonPrimitive || !el.asJsonPrimitive.isString) return null
                    val str = el.asString
                    if (str.length > MAX_INNER_TAG_ELEMENT_CHARS) return null
                    elements.add(str)
                }
                result.add(elements)
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse tags: ${e.message}")
            null
        }
    }
}
