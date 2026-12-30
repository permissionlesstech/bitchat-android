package com.bitchat.android.favorites

import com.bitchat.android.identity.ContactIdentityResolver

data class FavoriteControlMessage(
    val isFavorite: Boolean,
    val npub: String?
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

    companion object {
        private const val FAVORITED = "[FAVORITED]"
        private const val UNFAVORITED = "[UNFAVORITED]"

        /**
         * Verifies a signed multi-field `[FAVORITED]:<npub>:<k>:<s>:<b>[:ed25519=<e>]`
         * payload received over a mesh Noise session. An app that installs none, such as the watch,
         * which has no use for Nostr keys, takes no npub from such a payload.
         */
        @Volatile
        var acceptanceVerifier: ((content: String, senderNoisePublicKey: ByteArray) -> Boolean)? = null

        fun parse(content: String): FavoriteControlMessage? {
            val trimmed = content.trim()
            val isFavorite = when {
                trimmed.startsWith(FAVORITED) -> true
                trimmed.startsWith(UNFAVORITED) -> false
                else -> return null
            }
            val parts = trimmed.split(':')
            val encodedKey = parts.getOrNull(1)?.trim().orEmpty()
            val npub = encodedKey
                .takeIf { it.isNotEmpty() }
                ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
                ?.let { ContactIdentityResolver.npubFromHex(it) }
            return FavoriteControlMessage(isFavorite = isFavorite, npub = npub)
        }

        fun hasSignedIdentityBundle(content: String): Boolean {
            val trimmed = content.trim()
            return trimmed.startsWith("$FAVORITED:") && trimmed.split(':').size >= 5
        }

        fun verifyAcceptanceBundle(content: String, senderNoisePublicKey: ByteArray): Boolean {
            val verifier = acceptanceVerifier ?: return false
            return verifier(content.trim(), senderNoisePublicKey)
        }

        fun encode(isFavorite: Boolean, npub: String?): String {
            val prefix = if (isFavorite) FAVORITED else UNFAVORITED
            return "$prefix:${npub.orEmpty()}"
        }
    }
}
