package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProofOfWork
import com.bitchat.android.nostr.protocol.NostrProtocol.MAX_ATTACHMENTS_PER_NOTE
import com.bitchat.android.nostr.protocol.NostrProtocol.MediaAttachment
import com.bitchat.android.nostr.protocol.NostrProtocol.ThreadReference
import com.bitchat.android.nostr.protocol.NostrTagParsing.imetaTag
import com.bitchat.android.nostr.protocol.NostrTagParsing.isValidHexIdentifier
import com.bitchat.android.nostr.protocol.NostrTagParsing.normalizeReactionContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thrown when a requested NIP-13 difficulty could not be mined within the iteration budget. */
class PoWMiningFailedException(val difficulty: Int) :
    IllegalStateException("Proof of work at difficulty $difficulty did not finish")

/** Creates the signed events of the Place Feed: notes, reactions and deletions. */
internal object PlaceFeedEvents {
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
        nickname: String?,
        expiresAtSeconds: Long?,
        urgent: Boolean,
        replyTo: ThreadReference?,
        teleported: Boolean,
        attachments: List<MediaAttachment>,
        createdAtSeconds: Int,
        powDifficulty: Int?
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
        createdAtSeconds: Int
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
        geohash: String?,
        createdAtSeconds: Int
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
}
