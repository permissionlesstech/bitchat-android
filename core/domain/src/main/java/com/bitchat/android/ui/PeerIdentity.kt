package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import java.security.MessageDigest
import java.util.Locale

/**
 * Canonical, presentation-neutral identity used to derive a peer hue.
 *
 * Callers cannot construct arbitrary color seeds. Every identity is normalized and namespaced
 * here so the same mesh or Nostr user resolves to the same color on every surface.
 */
@JvmInline
value class PeerIdentity private constructor(val stableKey: String) {
    companion object {
        private const val CONTACT_PREFIX = "contact_"
        private const val SHORT_ID_LENGTH = 16
        private val key64 = Regex("^[0-9a-f]{64}$")
        private val geohashDmId = Regex("^nostr_geo_[0-9b-hjkmnp-z]{1,12}_([0-9a-f]{64})$")

        /**
         * A mesh user, by any ID the app holds for them: the 16-character peer ID, a saved
         * contact's conversation ID (`contact_<fingerprint>`) or their Noise public key. All of
         * them lead to the peer ID, which is what chat messages carry.
         */
        fun mesh(peerID: String): PeerIdentity {
            val id = normalize(peerID)
            return when {
                isContact(id) -> fingerprint(id.removePrefix(CONTACT_PREFIX))
                key64.matches(id) -> fingerprint(sha256Hex(id))
                else -> PeerIdentity("noise:$id")
            }
        }

        /** A mesh user known by the fingerprint of their Noise key, whose start is the peer ID. */
        fun fingerprint(fingerprint: String): PeerIdentity =
            PeerIdentity("noise:${normalize(fingerprint).take(SHORT_ID_LENGTH)}")

        /** True for the conversation ID of a saved mesh contact. */
        internal fun isContact(id: String): Boolean =
            id.startsWith(CONTACT_PREFIX, ignoreCase = true) &&
                key64.matches(normalize(id).removePrefix(CONTACT_PREFIX))

        /**
         * Preserve the established geohash-chat color mapping while accepting a full public key.
         *
         * Older chat rendering hashed `nostr:nostr:<first 8 hex characters>`. Keeping that visual
         * key here avoids recoloring existing conversations; the important change is that every
         * surface now derives it from the same canonical Nostr identity.
         */
        fun nostr(pubkeyHex: String): PeerIdentity {
            val normalized = normalizeNostrIdentifier(pubkeyHex)
            return PeerIdentity("nostr:nostr:${normalized.take(8)}")
        }

        /**
         * Last-resort identity for legacy messages and mentions that carry no stable peer ID.
         */
        fun nickname(nickname: String): PeerIdentity =
            PeerIdentity(normalize(nickname))

        private fun sha256Hex(keyHex: String): String {
            val key = keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return MessageDigest.getInstance("SHA-256").digest(key)
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
        }

        private fun normalize(value: String): String =
            value.trim().lowercase(Locale.ROOT)

        private fun normalizeNostrIdentifier(value: String): String {
            var normalized = normalize(value)
            geohashDmId.matchEntire(normalized)?.let { return it.groupValues[1] }
            while (normalized.startsWith("nostr:") || normalized.startsWith("nostr_")) {
                normalized = normalized.removePrefix("nostr:").removePrefix("nostr_")
            }
            return normalized
        }
    }
}

/**
 * Resolve the canonical identity attached to a rendered message.
 *
 * A saved mesh contact stays the same person when their message came over Nostr. Otherwise full
 * Nostr keys take precedence over routing aliases such as `nostr_abcd…`; aliases remain a
 * compatibility fallback for messages saved by older app versions.
 */
fun peerIdentityForMessage(message: BitchatMessage): PeerIdentity {
    message.senderPeerID?.takeIf(PeerIdentity::isContact)?.let { return PeerIdentity.mesh(it) }
    message.senderNostrPubkey?.takeIf { it.isNotBlank() }?.let {
        return PeerIdentity.nostr(it)
    }

    val senderPeerID = message.senderPeerID
    return when {
        senderPeerID?.startsWith("nostr:", ignoreCase = true) == true ||
            senderPeerID?.startsWith("nostr_", ignoreCase = true) == true -> {
            PeerIdentity.nostr(senderPeerID)
        }
        senderPeerID?.length == 16 || senderPeerID?.length == 64 -> {
            PeerIdentity.mesh(senderPeerID)
        }
        else -> PeerIdentity.nickname(message.sender)
    }
}

/** Resolve the identity of the other person in a private conversation, the same as their messages. */
fun peerIdentityForConversation(conversationID: String, nostrPubkey: String?): PeerIdentity {
    val trimmed = conversationID.trim()
    return when {
        PeerIdentity.isContact(conversationID) -> PeerIdentity.mesh(conversationID)
        !nostrPubkey.isNullOrBlank() -> PeerIdentity.nostr(nostrPubkey)
        trimmed.startsWith("nostr_", ignoreCase = true) ||
            trimmed.startsWith("nostr:", ignoreCase = true) -> PeerIdentity.nostr(trimmed)
        else -> PeerIdentity.mesh(conversationID)
    }
}
