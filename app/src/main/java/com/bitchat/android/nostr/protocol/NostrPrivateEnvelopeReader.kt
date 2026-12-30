package com.bitchat.android.nostr.protocol

import android.util.Log
import com.bitchat.android.nostr.protocol.NostrEnvelopeCipher.decryptLayer
import com.bitchat.android.nostr.protocol.NostrEnvelopeCipher.maximumCiphertextBytes
import com.bitchat.android.nostr.protocol.NostrProtocol.DecryptedPrivateMessage
import com.bitchat.android.nostr.protocol.NostrProtocol.EnvelopeFormat
import com.bitchat.android.nostr.protocol.NostrProtocol.HEX_64_REGEX
import com.google.gson.JsonArray
import com.google.gson.JsonParser

/** Opens received gift wraps and rejects every envelope that is not fully valid. */
internal object NostrPrivateEnvelopeReader {
    private const val TAG = "NostrProtocol"
    private const val MAX_INNER_TAGS = 256
    private const val MAX_INNER_TAG_ELEMENTS = 16
    private const val MAX_INNER_TAG_ELEMENT_CHARS = 2_048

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
        outerSignatureAlreadyVerified: Boolean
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
        outerSignatureAlreadyVerified: Boolean
    ): Triple<String, String, Int>? {
        val detailed = decryptPrivateMessageDetailed(
            giftWrap = giftWrap,
            recipientIdentity = recipientIdentity,
            outerSignatureAlreadyVerified = outerSignatureAlreadyVerified
        ) ?: return null
        return Triple(detailed.content, detailed.senderPubkey, detailed.timestamp)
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
        val createdAt = NostrTimestampPolicy.exactJsonInt(jsonObject.get("created_at")) ?: return null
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
