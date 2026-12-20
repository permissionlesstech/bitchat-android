package com.bitchat.android.nostr

import android.util.Log
import com.bitchat.android.net.PublicInternet
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.BreakIterator

/**
 * NIP-17 Protocol Implementation for Private Direct Messages
 * Compatible with iOS implementation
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
     * Create NIP-17 private message gift-wrap (receiver copy only per iOS)
     * Returns a single gift-wrapped event ready for relay broadcast
     */
    fun createPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity
    ): List<NostrEvent> {
        Log.d(TAG, "Creating private message for recipient: ${recipientPubkey.take(16)}...")
        
        // 1. Create the rumor (unsigned kind 14) with p-tag
        val rumorBase = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.DIRECT_MESSAGE,
            tags = listOf(listOf("p", recipientPubkey)),
            content = content
        )
        val rumorId = rumorBase.computeEventIdHex()
        val rumor = rumorBase.copy(id = rumorId)
        
        // 2. Seal the rumor with 2 hours of slack inside iOS's 24-hour lookback.
        val sealedEvent = createSeal(
            rumor = rumor,
            recipientPubkey = recipientPubkey,
            senderPrivateKey = senderIdentity.privateKeyHex,
            senderPublicKey = senderIdentity.publicKeyHex
        )
        
        // 3. Gift wrap to recipient (kind 1059)
        val giftWrapToRecipient = createGiftWrap(
            seal = sealedEvent,
            recipientPubkey = recipientPubkey
        )
        Log.d(TAG, "Created gift wrap: toRecipient=${giftWrapToRecipient.id.take(16)}...")
        return listOf(giftWrapToRecipient)
    }
    
    /**
     * Decrypt a received NIP-17 message
     * Returns (content, senderPubkey, timestamp) or null if decryption fails
     */
    fun decryptPrivateMessage(
        giftWrap: NostrEvent,
        recipientIdentity: NostrIdentity
    ): Triple<String, String, Int>? {
        Log.v(TAG, "Starting decryption of gift wrap: ${giftWrap.id.take(16)}...")
        
        return try {
            // 1. Unwrap the gift wrap
            val seal = unwrapGiftWrap(giftWrap, recipientIdentity.privateKeyHex)
                ?: run {
                    Log.w(TAG, "❌ Failed to unwrap gift wrap")
                    return null
                }
            
            Log.v(TAG, "Successfully unwrapped gift wrap from: ${seal.pubkey.take(16)}...")

            if (seal.kind != NostrKind.SEAL || !seal.isValidSignature()) {
                Log.w(TAG, "❌ Invalid NIP-17 seal signature")
                return null
            }

            // 2. Open the seal
            val rumor = openSeal(seal, recipientIdentity.privateKeyHex)
                ?: run {
                    Log.w(TAG, "❌ Failed to open seal")
                    return null
                }

            if (seal.pubkey != rumor.pubkey) {
                Log.w(TAG, "❌ NIP-17 seal pubkey does not match rumor pubkey")
                return null
            }

            Log.v(TAG, "Successfully opened seal")
            
            Triple(rumor.content, rumor.pubkey, rumor.createdAt)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt private message: ${e.message}")
            null
        }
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
     * Create a geohash-scoped ephemeral public message (kind 20000)
     * Includes Proof of Work mining if enabled in settings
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
                // Start mining state for animated indicators
                PoWPreferenceManager.startMining()
                
                // Mine the event before signing
                val minedEvent = NostrProofOfWork.mineEvent(
                    event = event,
                    targetDifficulty = powSettings.difficulty,
                    maxIterations = 2_000_000 // Allow up to 2M iterations for reasonable mining time
                )
                
                if (minedEvent != null) {
                    event = minedEvent
                    val actualDifficulty = NostrProofOfWork.calculateDifficulty(event.id)
                    Log.d(TAG, "✅ PoW mining successful: target=${powSettings.difficulty}, actual=$actualDifficulty, nonce=${NostrProofOfWork.getNonce(event)}")
                } else {
                    Log.w(TAG, "❌ PoW mining failed, proceeding without PoW")
                }
            } finally {
                // Always stop mining state when done (success or failure)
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
    
    private fun createSeal(
        rumor: NostrEvent,
        recipientPubkey: String,
        senderPrivateKey: String,
        senderPublicKey: String
    ): NostrEvent {
        val rumorJSON = gson.toJson(rumor)
        
        val encrypted = NostrCrypto.encryptNIP44(
            plaintext = rumorJSON,
            recipientPublicKeyHex = recipientPubkey,
            senderPrivateKeyHex = senderPrivateKey
        )
        
        val seal = NostrEvent(
            pubkey = senderPublicKey,
            createdAt = NostrCrypto.randomizeTimestampUpToPast(),
            kind = NostrKind.SEAL,
            tags = emptyList(),
            content = encrypted
        )
        
        // NIP-17 requires the seal to be signed by the sender identity key.
        return seal.sign(senderPrivateKey)
    }
    
    private fun createGiftWrap(
        seal: NostrEvent,
        recipientPubkey: String
    ): NostrEvent {
        val sealJSON = gson.toJson(seal)
        
        // Create new ephemeral key for gift wrap
        val (wrapPrivateKey, wrapPublicKey) = NostrCrypto.generateKeyPair()
        Log.v(TAG, "Creating gift wrap with ephemeral key")
        
        // Encrypt the seal with the new ephemeral key
        val encrypted = NostrCrypto.encryptNIP44(
            plaintext = sealJSON,
            recipientPublicKeyHex = recipientPubkey,
            senderPrivateKeyHex = wrapPrivateKey
        )
        
        val giftWrap = NostrEvent(
            pubkey = wrapPublicKey,
            createdAt = NostrCrypto.randomizeTimestampUpToPast(),
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", recipientPubkey)), // Tag recipient
            content = encrypted
        )
        
        // Sign with the gift wrap ephemeral key
        return giftWrap.sign(wrapPrivateKey)
    }
    
    private fun unwrapGiftWrap(
        giftWrap: NostrEvent,
        recipientPrivateKey: String
    ): NostrEvent? {
        return try {
            val decrypted = NostrCrypto.decryptNIP44(
                ciphertext = giftWrap.content,
                senderPublicKeyHex = giftWrap.pubkey,
                recipientPrivateKeyHex = recipientPrivateKey
            )
            
            val jsonElement = JsonParser.parseString(decrypted)
            if (!jsonElement.isJsonObject) {
                Log.w(TAG, "Decrypted gift wrap is not a JSON object")
                return null
            }
            
            val jsonObject = jsonElement.asJsonObject
            val seal = NostrEvent(
                id = jsonObject.get("id")?.asString ?: "",
                pubkey = jsonObject.get("pubkey")?.asString ?: "",
                createdAt = jsonObject.get("created_at")?.asInt ?: 0,
                kind = jsonObject.get("kind")?.asInt ?: 0,
                tags = parseTagsFromJson(jsonObject.get("tags")?.asJsonArray) ?: emptyList(),
                content = jsonObject.get("content")?.asString ?: "",
                sig = jsonObject.get("sig")?.asString
            )
            
            Log.v(TAG, "Unwrapped seal with kind: ${seal.kind}")
            seal
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unwrap gift wrap: ${e.message}")
            null
        }
    }
    
    private fun openSeal(
        seal: NostrEvent,
        recipientPrivateKey: String
    ): NostrEvent? {
        return try {
            val decrypted = NostrCrypto.decryptNIP44(
                ciphertext = seal.content,
                senderPublicKeyHex = seal.pubkey,
                recipientPrivateKeyHex = recipientPrivateKey
            )
            
            val jsonElement = JsonParser.parseString(decrypted)
            if (!jsonElement.isJsonObject) {
                Log.w(TAG, "Decrypted seal is not a JSON object")
                return null
            }
            
            val jsonObject = jsonElement.asJsonObject
            NostrEvent(
                id = jsonObject.get("id")?.asString ?: "",
                pubkey = jsonObject.get("pubkey")?.asString ?: "",
                createdAt = jsonObject.get("created_at")?.asInt ?: 0,
                kind = jsonObject.get("kind")?.asInt ?: 0,
                tags = parseTagsFromJson(jsonObject.get("tags")?.asJsonArray) ?: emptyList(),
                content = jsonObject.get("content")?.asString ?: "",
                sig = jsonObject.get("sig")?.asString
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open seal: ${e.message}")
            null
        }
    }
    
    private fun parseTagsFromJson(tagsArray: com.google.gson.JsonArray?): List<List<String>>? {
        if (tagsArray == null) return emptyList()
        
        return try {
            tagsArray.map { tagElement ->
                if (tagElement.isJsonArray) {
                    val tagArray = tagElement.asJsonArray
                    tagArray.map { it.asString }
                } else {
                    emptyList()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse tags: ${e.message}")
            null
        }
    }
}
