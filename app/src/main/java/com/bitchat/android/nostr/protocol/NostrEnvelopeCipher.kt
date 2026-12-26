package com.bitchat.android.nostr.protocol

import com.bitchat.android.nostr.protocol.NostrProtocol.EnvelopeFormat
import com.bitchat.android.nostr.protocol.NostrProtocol.MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES
import com.bitchat.android.nostr.protocol.NostrProtocol.MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES

/** Encrypts and decrypts one layer (seal or gift wrap) of a private envelope in either format. */
internal object NostrEnvelopeCipher {
    fun maximumCiphertextBytes(format: EnvelopeFormat): Int = when (format) {
        EnvelopeFormat.LEGACY_V2 -> MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES
        EnvelopeFormat.NIP44_V2 -> MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES
    }

    fun encryptLayer(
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

    fun decryptLayer(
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
}
