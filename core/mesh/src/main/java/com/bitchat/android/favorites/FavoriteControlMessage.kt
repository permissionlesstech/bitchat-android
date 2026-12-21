package com.bitchat.android.favorites

import com.bitchat.android.nostr.Bip340Schnorr
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.util.dataFromHexString
import java.security.MessageDigest
import java.util.Base64

/**
 * Cryptographic binding proof carried in mesh `[FAVORITED]:<npub>:<k>:<s>:<b>` controls,
 * wire-compatible with iOS `FriendInvite.favoriteAcceptancePayload()`.
 */
data class FavoriteIdentityProof(
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
    val signature: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FavoriteIdentityProof) return false
        return noisePublicKey.contentEquals(other.noisePublicKey) &&
            signingPublicKey.contentEquals(other.signingPublicKey) &&
            signature.contentEquals(other.signature)
    }

    override fun hashCode(): Int {
        var result = noisePublicKey.contentHashCode()
        result = 31 * result + signingPublicKey.contentHashCode()
        result = 31 * result + signature.contentHashCode()
        return result
    }
}

data class FavoriteControlMessage(
    val isFavorite: Boolean,
    val npub: String?,
    val bindingProof: FavoriteIdentityProof? = null
) {
    /** Chat notice shown when [peerName] sends us this control. */
    fun notice(peerName: String, weFavoriteThem: Boolean): String {
        val action = if (isFavorite) "favorited" else "unfavorited"
        val guidance = when {
            !isFavorite -> ". DMs over Nostr will pause unless you both favorite again."
            weFavoriteThem -> " — mutual! You can continue DMs via Nostr when out of mesh."
            else -> " — favorite back to continue DMs later."
        }
        return "$peerName $action you$guidance"
    }

    /**
     * Verifies that this `[FAVORITED]` control carries a valid BIP-340 Schnorr signature
     * from [npub] over `SHA256("bitchat-invite-v1" || noisePublicKey || signingPublicKey)`
     * matching [expectedNoisePublicKey] (and [expectedSigningPublicKey] when known).
     */
    fun verifyMeshBinding(
        expectedNoisePublicKey: ByteArray,
        expectedSigningPublicKey: ByteArray? = null
    ): Boolean {
        if (!isFavorite) return false
        val proof = bindingProof ?: return false
        val claimedNpub = npub ?: return false
        if (expectedNoisePublicKey.size != KEY_BYTES) return false
        if (!proof.noisePublicKey.contentEquals(expectedNoisePublicKey)) return false
        if (expectedSigningPublicKey != null &&
            !proof.signingPublicKey.contentEquals(expectedSigningPublicKey)
        ) {
            return false
        }
        val nostrPubkeyBytes = ContactIdentityResolver.nostrPubkeyHex(claimedNpub)
            ?.dataFromHexString()
            ?.takeIf { it.size == KEY_BYTES }
            ?: return false
        val digest = bindingDigest(proof.noisePublicKey, proof.signingPublicKey)
        return Bip340Schnorr.verify(digest, proof.signature, nostrPubkeyBytes)
    }

    companion object {
        private const val FAVORITED = "[FAVORITED]"
        private const val UNFAVORITED = "[UNFAVORITED]"
        private const val KEY_BYTES = 32
        private const val SIGNATURE_BYTES = 64
        private const val MAX_BASE64_PART_LENGTH = 128
        private val BINDING_DOMAIN = "bitchat-invite-v1".toByteArray(Charsets.UTF_8)

        /** SHA-256 digest signed by the Nostr secp256k1 key to bind Noise + Ed25519 keys. */
        fun bindingDigest(noisePublicKey: ByteArray, signingPublicKey: ByteArray): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(BINDING_DOMAIN)
            md.update(noisePublicKey)
            md.update(signingPublicKey)
            return md.digest()
        }

        fun parse(content: String): FavoriteControlMessage? {
            val trimmed = content.trim()
            val isFavorite = when {
                trimmed == FAVORITED || trimmed.startsWith("$FAVORITED:") -> true
                trimmed == UNFAVORITED || trimmed.startsWith("$UNFAVORITED:") -> false
                else -> return null
            }
            val parts = trimmed.split(":", limit = 6)
            val encodedKey = parts.getOrNull(1)?.trim().orEmpty()
            val npub = encodedKey
                .takeIf { it.isNotEmpty() }
                ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
                ?.let { ContactIdentityResolver.npubFromHex(it) }
            val proof = if (isFavorite && npub != null && parts.size >= 5) {
                parseProof(parts[2], parts[3], parts[4])
            } else {
                null
            }
            return FavoriteControlMessage(isFavorite = isFavorite, npub = npub, bindingProof = proof)
        }

        fun encode(isFavorite: Boolean, npub: String?): String {
            val prefix = if (isFavorite) FAVORITED else UNFAVORITED
            return "$prefix:${npub.orEmpty()}"
        }

        /**
         * Encodes a mesh favorite control. When [isFavorite] is true and all identity keys are
         * available, appends the signed `k:s:b` ownership proof so receivers can cryptographically
         * verify the `npub` binding.
         */
        fun encodeSigned(
            isFavorite: Boolean,
            npub: String?,
            privateKeyHex: String?,
            noisePublicKey: ByteArray?,
            signingPublicKey: ByteArray?
        ): String {
            val normalizedNpub = npub
                ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
                ?.let { ContactIdentityResolver.npubFromHex(it) }
            if (isFavorite &&
                normalizedNpub != null &&
                !privateKeyHex.isNullOrBlank() &&
                noisePublicKey != null && noisePublicKey.size == KEY_BYTES &&
                signingPublicKey != null && signingPublicKey.size == KEY_BYTES
            ) {
                val signature = runCatching {
                    Bip340Schnorr.sign(bindingDigest(noisePublicKey, signingPublicKey), privateKeyHex)
                        .dataFromHexString()
                }.getOrNull()
                if (signature != null && signature.size == SIGNATURE_BYTES) {
                    val encoder = Base64.getUrlEncoder().withoutPadding()
                    val k = encoder.encodeToString(noisePublicKey)
                    val s = encoder.encodeToString(signingPublicKey)
                    val b = encoder.encodeToString(signature)
                    return "$FAVORITED:$normalizedNpub:$k:$s:$b"
                }
            }
            return encode(isFavorite, normalizedNpub ?: npub)
        }

        private fun parseProof(kPart: String, sPart: String, bPart: String): FavoriteIdentityProof? {
            val noiseKey = decodeBase64Url(kPart, KEY_BYTES) ?: return null
            val signingKey = decodeBase64Url(sPart, KEY_BYTES) ?: return null
            val signature = decodeBase64Url(bPart, SIGNATURE_BYTES) ?: return null
            return FavoriteIdentityProof(noiseKey, signingKey, signature)
        }

        private fun decodeBase64Url(value: String, expectedLength: Int): ByteArray? {
            val trimmed = value.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_BASE64_PART_LENGTH) return null
            return try {
                val normalized = trimmed.replace('+', '-').replace('/', '_')
                Base64.getUrlDecoder().decode(normalized).takeIf { it.size == expectedLength }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
