package com.bitchat.android.services

import com.bitchat.android.nostr.Bech32
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.security.MessageDigest

object ContactIdentityResolver {
    private const val CONTACT_PREFIX = "contact_"
    private const val GEOHASH_DM_PREFIX = "nostr_geo_"
    private val meshPeerIdRegex = Regex("^[0-9a-fA-F]{16}$")
    private val noiseKeyRegex = Regex("^[0-9a-fA-F]{64}$")
    private val fingerprintRegex = Regex("^[0-9a-fA-F]{64}$")
    private val geohashRegex = Regex("^[0-9b-hjkmnp-z]{1,12}$")
    private val geohashDmRegex = Regex("^nostr_geo_([0-9b-hjkmnp-z]{1,12})_([0-9a-f]{64})$")
    private val fullNostrAccountRegex = Regex("^nostr_[0-9a-f]{64}$", RegexOption.IGNORE_CASE)

    data class GeohashDmConversation(
        val geohash: String,
        val pubkeyHex: String
    )

    fun isMeshPeerId(value: String): Boolean = meshPeerIdRegex.matches(value)

    fun isNoiseKeyHex(value: String): Boolean = noiseKeyRegex.matches(value)

    fun geohashDmConversationId(geohash: String, pubkeyHex: String): String? {
        val cleanGeohash = geohash.trim().lowercase()
        val cleanPubkey = nostrPubkeyHex(pubkeyHex) ?: return null
        if (!geohashRegex.matches(cleanGeohash)) return null
        return "$GEOHASH_DM_PREFIX${cleanGeohash}_$cleanPubkey"
    }

    fun parseGeohashDmConversationId(value: String): GeohashDmConversation? {
        val normalized = value.trim().lowercase()
        if (!normalized.startsWith(GEOHASH_DM_PREFIX)) return null
        val match = geohashDmRegex.matchEntire(normalized) ?: return null
        return GeohashDmConversation(
            geohash = match.groupValues[1],
            pubkeyHex = match.groupValues[2]
        )
    }

    fun isGeohashDmConversationId(value: String): Boolean =
        parseGeohashDmConversationId(value) != null

    fun isFullNostrAccountConversationId(value: String): Boolean =
        fullNostrAccountRegex.matches(value.trim())

    fun redactForLog(value: String?): String? =
        value?.let {
            when {
                isGeohashDmConversationId(it) -> "nostr_geo_<redacted>"
                isFullNostrAccountConversationId(it) -> "nostr_<redacted>"
                else -> it
            }
        }

    /**
     * True for account or legacy Nostr conversation aliases (`nostr_<16hex>` / `nostr:<hex>`).
     * Disjoint geohash DM IDs (`nostr_geo_<geohash>_<64hex>`) are excluded so contact resolution
     * never merges location-channel chats into saved contacts.
     */
    fun isNostrAlias(value: String): Boolean {
        val normalized = value.trim()
        return !isGeohashDmConversationId(normalized) &&
            (normalized.startsWith("nostr_", ignoreCase = true) ||
                normalized.startsWith("nostr:", ignoreCase = true))
    }

    fun noiseKeyHex(noisePublicKey: ByteArray): String = noisePublicKey.hexEncodedString()

    fun fingerprintHex(noisePublicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(noisePublicKey)
        return digest.hexEncodedString()
    }

    fun contactConversationIdForNoiseKey(noisePublicKey: ByteArray): String =
        CONTACT_PREFIX + fingerprintHex(noisePublicKey)

    fun contactConversationIdForFingerprint(fingerprint: String): String? =
        fingerprint
            .takeIf { fingerprintRegex.matches(it) }
            ?.let { CONTACT_PREFIX + it.lowercase() }

    fun isContactConversationId(value: String): Boolean =
        value.startsWith(CONTACT_PREFIX) &&
            fingerprintRegex.matches(value.removePrefix(CONTACT_PREFIX))

    fun fingerprintFromContactConversationId(value: String): String? =
        value
            .takeIf { isContactConversationId(it) }
            ?.removePrefix(CONTACT_PREFIX)
            ?.lowercase()

    fun peerIdForNoiseKey(noisePublicKey: ByteArray): String =
        fingerprintHex(noisePublicKey).take(16)

    fun peerIdForNoiseKeyHex(noiseKeyHex: String): String? =
        bytesFromHex(noiseKeyHex)
            ?.takeIf { it.size == 32 }
            ?.let { peerIdForNoiseKey(it) }

    fun bytesFromHex(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        if (!clean.matches(Regex("^[0-9a-fA-F]+$"))) return null
        return clean.dataFromHexString()
    }

    fun nostrPubkeyHex(value: String): String? {
        val clean = value.trim()
        if (clean.startsWith("npub1", ignoreCase = true)) {
            return try {
                val (hrp, data) = Bech32.decode(clean)
                if (hrp == "npub" && data.size == 32) data.hexEncodedString() else null
            } catch (_: Exception) {
                null
            }
        }
        return clean
            .takeIf { noiseKeyRegex.matches(it) }
            ?.lowercase()
    }

    fun npubFromHex(hex: String): String? =
        bytesFromHex(hex)
            ?.takeIf { it.size == 32 }
            ?.let { Bech32.encode("npub", it) }

    fun nostrAliasForPubkey(value: String): String? =
        nostrPubkeyHex(value)?.let { "nostr_${it.take(16)}" }
}
