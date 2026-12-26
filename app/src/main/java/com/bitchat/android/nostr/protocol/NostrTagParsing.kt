package com.bitchat.android.nostr.protocol

import com.bitchat.android.net.PublicInternet
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.protocol.NostrProtocol.MAX_ATTACHMENTS_PER_NOTE
import com.bitchat.android.nostr.protocol.NostrProtocol.MediaAttachment
import com.bitchat.android.nostr.protocol.NostrProtocol.ReactionTarget
import com.bitchat.android.nostr.protocol.NostrProtocol.ThreadReference
import java.text.BreakIterator

/** Validates and reads the tags and short values of public events, which anyone may have written. */
internal object NostrTagParsing {
    private val DIMENSIONS_REGEX = Regex("^[0-9]{1,6}x[0-9]{1,6}$")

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

    fun isValidHexIdentifier(value: String): Boolean {
        if (value.isEmpty() || value.length > 64) return false
        return value.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
        }
    }
}
