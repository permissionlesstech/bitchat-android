package com.bitchat.android.nostr

import android.util.Log
import com.bitchat.android.net.PublicInternet
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
object NostrProtocol {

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

    private const val TAG = "NostrProtocol"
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
        val normalizedRecipient = normalizeHexPubkey(recipientPubkey)
        val normalizedWrapTarget = normalizeHexPubkey(wrapRecipientPubkey ?: recipientPubkey)
        val normalizedSender = normalizeHexPubkey(senderIdentity.publicKeyHex)

        val rumorTags = buildList(1 + extraRumorTags.size) {
            add(listOf("p", normalizedRecipient))
            addAll(extraRumorTags)
        }

        val rumorBase = NostrEvent(
            pubkey = normalizedSender,
            createdAt = rumorCreatedAt,
            kind = NostrKind.DIRECT_MESSAGE,
            tags = rumorTags,
            content = content,
            sig = null
        )
        val rumor = rumorBase.copy(id = rumorBase.computeEventIdHex())

        val seal = createSeal(
            rumor = rumor,
            recipientPubkey = normalizedWrapTarget,
            senderPrivateKey = senderIdentity.privateKeyHex,
            senderPublicKey = normalizedSender,
            format = EnvelopeFormat.NIP44_V2
        )

        return createGiftWrap(
            seal = seal,
            recipientPubkey = normalizedWrapTarget,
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
     * Create a geohash-scoped text note (kind 1) with optional nickname.
     */
    suspend fun createGeohashTextNote(
        content: String,
        geohash: String,
        senderIdentity: NostrIdentity,
        nickname: String? = null
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash))

        if (!nickname.isNullOrEmpty()) {
            tags.add(listOf("n", nickname))
        }

        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.TEXT_NOTE,
            tags = tags,
            content = content
        )

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create a geohash-scoped presence event (kind 20001).
     * Has no content and no nickname, used for participant counting.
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
