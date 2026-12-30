package com.bitchat.android.nostr.protocol

import android.util.Log
import com.bitchat.android.nostr.protocol.NostrEnvelopeCipher.encryptLayer
import com.bitchat.android.nostr.protocol.NostrProtocol.EnvelopeFormat
import com.bitchat.android.nostr.protocol.NostrProtocol.HEX_64_REGEX
import com.bitchat.android.nostr.protocol.NostrProtocol.Nip17Outgoing
import com.google.gson.GsonBuilder

/** Builds private messages: an unsigned rumor in a signed seal in an anonymous gift wrap. */
internal object NostrPrivateEnvelope {
    private const val TAG = "NostrProtocol"
    private val compactGson = GsonBuilder().disableHtmlEscaping().create()

    /** Create a private message gift-wrap (receiver copy only). */
    fun createPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        format: EnvelopeFormat,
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
     * Creates a BitChat-embedded (`bitchat1:`) private message in [preferredFormat].
     *
     * A NIP-44 v2 layer carries at most [Nip44v2.MAX_PLAINTEXT_SIZE] bytes, which is less than the
     * largest payload BitChat senders accept (e.g. a maximum-length group message). When the
     * content does not fit, this falls back to [EnvelopeFormat.LEGACY_V2], which every BitChat
     * receiver still reads, instead of failing the send on every retry.
     */
    fun createBitchatPrivateMessage(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        preferredFormat: EnvelopeFormat
    ): List<NostrEvent> {
        if (preferredFormat == EnvelopeFormat.NIP44_V2) {
            try {
                return createPrivateMessage(content, recipientPubkey, senderIdentity, EnvelopeFormat.NIP44_V2)
            } catch (_: Nip44v2.Nip44v2Exception.InvalidPlaintextLength) {
                Log.d(TAG, "Payload exceeds NIP-44 v2 bounds; using the legacy envelope")
            }
        }
        return createPrivateMessage(content, recipientPubkey, senderIdentity, EnvelopeFormat.LEGACY_V2)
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
        rumorCreatedAt: Int
    ): NostrEvent {
        val rumor = createNip17Rumor(content, recipientPubkey, senderIdentity, extraRumorTags, rumorCreatedAt)
        return wrapNip17Rumor(rumor, normalizeHexPubkey(wrapRecipientPubkey ?: recipientPubkey), senderIdentity)
    }

    /**
     * Creates a standard NIP-17 DM and, as NIP-17 asks of senders, a copy of the same rumor
     * gift-wrapped to [senderIdentity], so other clients on this account can show it as sent.
     */
    fun createNip17PrivateMessageWithSelfCopy(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        rumorCreatedAt: Int
    ): Nip17Outgoing {
        val rumor = createNip17Rumor(content, recipientPubkey, senderIdentity, emptyList(), rumorCreatedAt)
        return Nip17Outgoing(
            rumorId = rumor.id,
            toRecipient = wrapNip17Rumor(rumor, normalizeHexPubkey(recipientPubkey), senderIdentity),
            selfCopy = wrapNip17Rumor(rumor, normalizeHexPubkey(senderIdentity.publicKeyHex), senderIdentity)
        )
    }

    private fun createNip17Rumor(
        content: String,
        recipientPubkey: String,
        senderIdentity: NostrIdentity,
        extraRumorTags: List<List<String>>,
        rumorCreatedAt: Int
    ): NostrEvent {
        val rumorTags = buildList(1 + extraRumorTags.size) {
            add(listOf("p", normalizeHexPubkey(recipientPubkey)))
            addAll(extraRumorTags)
        }
        val rumorBase = NostrEvent(
            pubkey = normalizeHexPubkey(senderIdentity.publicKeyHex),
            createdAt = rumorCreatedAt,
            kind = NostrKind.DIRECT_MESSAGE,
            tags = rumorTags,
            content = content,
            sig = null
        )
        return rumorBase.copy(id = rumorBase.computeEventIdHex())
    }

    private fun wrapNip17Rumor(
        rumor: NostrEvent,
        wrapTarget: String,
        senderIdentity: NostrIdentity
    ): NostrEvent {
        val seal = createSeal(
            rumor = rumor,
            recipientPubkey = wrapTarget,
            senderPrivateKey = senderIdentity.privateKeyHex,
            senderPublicKey = normalizeHexPubkey(senderIdentity.publicKeyHex),
            format = EnvelopeFormat.NIP44_V2
        )
        return createGiftWrap(
            seal = seal,
            recipientPubkey = wrapTarget,
            format = EnvelopeFormat.NIP44_V2
        )
    }

    private fun normalizeHexPubkey(pubkeyHex: String): String {
        val normalized = pubkeyHex.trim().lowercase()
        require(HEX_64_REGEX.matches(normalized) && NostrCrypto.isValidPublicKey(normalized)) {
            "Invalid 32-byte hex Nostr public key"
        }
        return normalized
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
}
