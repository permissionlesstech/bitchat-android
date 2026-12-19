package com.bitchat.android.groups

import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.security.SecureRandom
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.signers.Ed25519Signer

/** Cleartext framing of a group message. Only the group ID, epoch and nonce are readable. */
class GroupMessageEnvelope(
    val groupID: ByteArray,
    val epoch: Long,
    val nonce: ByteArray,
    /** ChaCha20-Poly1305 ciphertext followed by its 16-byte tag. */
    val ciphertext: ByteArray
) {
    fun encode(): ByteArray = GroupTlv.encode(
        listOf(
            FIELD_GROUP_ID to groupID,
            FIELD_EPOCH to GroupTlv.epochData(epoch),
            FIELD_NONCE to nonce,
            FIELD_CIPHERTEXT to ciphertext
        )
    )

    companion object {
        private const val FIELD_GROUP_ID = 0x01
        private const val FIELD_EPOCH = 0x02
        private const val FIELD_NONCE = 0x03
        private const val FIELD_CIPHERTEXT = 0x04

        fun decode(data: ByteArray): GroupMessageEnvelope? {
            val values = GroupTlv.parse(data)?.associate { it.type to it.value } ?: return null
            return GroupMessageEnvelope(
                values[FIELD_GROUP_ID]?.takeIf { it.size == BitchatGroup.GROUP_ID_LENGTH }
                    ?: return null,
                values[FIELD_EPOCH]?.let(GroupTlv::epoch) ?: return null,
                values[FIELD_NONCE]?.takeIf { it.size == 12 } ?: return null,
                values[FIELD_CIPHERTEXT]?.takeIf { it.size > 16 } ?: return null
            )
        }
    }
}

sealed class GroupCryptoException(message: String) : Exception(message) {
    class MalformedPayload : GroupCryptoException("malformed group payload")
    class SigningFailed : GroupCryptoException("group message signing failed")
    class SealFailed : GroupCryptoException("group message sealing failed")
    class DecryptionFailed : GroupCryptoException("group message decryption failed")
    class BadSenderSignature : GroupCryptoException("bad group sender signature")
}

object GroupCrypto {
    private const val FIELD_MESSAGE_ID = 0x01
    private const val FIELD_SENDER_SIGNING_KEY = 0x02
    private const val FIELD_SENDER_NICKNAME = 0x03
    private const val FIELD_TIMESTAMP = 0x04
    private const val FIELD_CONTENT = 0x05
    private const val FIELD_IOS_LEGACY_SIGNATURE = 0x06
    private const val FIELD_NOSTR_PUBKEY = 0x07
    private const val FIELD_NOSTR_ED25519_SIGNATURE = 0x08
    private const val FIELD_NOSTR_SCHNORR_SIGNATURE = 0x09
    private const val FIELD_SIGNATURE_V2 = 0x0d

    private const val MAX_MESSAGE_ID_BYTES = 128
    private val MESSAGE_SIGNING_DOMAIN = "bitchat-group-msg-v2".toByteArray()
    private val NOSTR_BINDING_DOMAIN = "bitchat-group-nostr-bind-v1".toByteArray()
    private val random = SecureRandom()

    /**
     * Encrypts a message for everyone holding [key] and signs it as its author. Returns the
     * payload of a [com.bitchat.android.protocol.MessageType.GROUP_MESSAGE] packet.
     */
    @Throws(GroupCryptoException::class)
    fun sealMessage(
        content: String,
        messageID: String,
        senderNickname: String,
        senderSigningKey: ByteArray,
        senderNostrBinding: SignedNostrBinding?,
        timestampMs: Long,
        groupID: ByteArray,
        epoch: Long,
        key: ByteArray,
        nonce: ByteArray = ByteArray(12).also(random::nextBytes),
        sign: (ByteArray) -> ByteArray?
    ): ByteArray {
        if (!isValidMessageID(messageID)) throw GroupCryptoException.MalformedPayload()
        val signature = sign(
            signingContent(groupID, epoch, messageID, senderNickname, timestampMs, content)
        )
        val legacySignature = sign(
            IosLegacySignatures.messageContent(groupID, epoch, messageID, timestampMs, content)
        )
        if (signature?.size != 64 || legacySignature?.size != 64) {
            throw GroupCryptoException.SigningFailed()
        }
        return try {
            val fields = mutableListOf(
                FIELD_MESSAGE_ID to messageID.toByteArray(),
                FIELD_SENDER_SIGNING_KEY to senderSigningKey,
                FIELD_SENDER_NICKNAME to senderNickname.toByteArray(),
                FIELD_TIMESTAMP to GroupTlv.timestampData(timestampMs),
                FIELD_CONTENT to content.toByteArray(),
                FIELD_IOS_LEGACY_SIGNATURE to legacySignature,
                FIELD_SIGNATURE_V2 to signature
            )
            senderNostrBinding?.let {
                fields += FIELD_NOSTR_PUBKEY to it.nostrPubkey
                fields += FIELD_NOSTR_ED25519_SIGNATURE to it.ed25519Signature
                fields += FIELD_NOSTR_SCHNORR_SIGNATURE to it.schnorrSignature
            }
            val ciphertext = crypt(
                encrypt = true, key, nonce, additionalData(groupID, epoch), GroupTlv.encode(fields)
            )
            GroupMessageEnvelope(groupID, epoch, nonce, ciphertext).encode()
        } catch (_: Exception) {
            throw GroupCryptoException.SealFailed()
        }
    }

    /**
     * Decrypts a message and verifies its author's signature. The caller must still check that the
     * author is in the roster: any holder of the group key can encrypt under a key of their own.
     */
    @Throws(GroupCryptoException::class)
    fun openMessage(envelope: GroupMessageEnvelope, key: ByteArray): GroupMessagePlaintext {
        val inner = try {
            crypt(
                encrypt = false,
                key,
                envelope.nonce,
                additionalData(envelope.groupID, envelope.epoch),
                envelope.ciphertext
            )
        } catch (_: Exception) {
            throw GroupCryptoException.DecryptionFailed()
        }
        val values = GroupTlv.parse(inner)?.associate { it.type to it.value }
            ?: throw GroupCryptoException.MalformedPayload()
        fun text(field: Int) = values[field]?.let(GroupTlv::strictUtf8)
            ?: throw GroupCryptoException.MalformedPayload()
        fun bytes(field: Int, size: Int) = values[field]?.takeIf { it.size == size }

        val messageID = text(FIELD_MESSAGE_ID)
        if (!isValidMessageID(messageID)) throw GroupCryptoException.MalformedPayload()
        val nickname = text(FIELD_SENDER_NICKNAME)
        val content = text(FIELD_CONTENT)
        val signingKey = bytes(FIELD_SENDER_SIGNING_KEY, 32)
            ?: throw GroupCryptoException.MalformedPayload()
        val timestampMs = values[FIELD_TIMESTAMP]?.let(GroupTlv::timestamp)
            ?: throw GroupCryptoException.MalformedPayload()
        val signature = bytes(FIELD_SIGNATURE_V2, 64)
            ?: throw GroupCryptoException.MalformedPayload()

        val signed = signingContent(
            envelope.groupID, envelope.epoch, messageID, nickname, timestampMs, content
        )
        if (!verify(signature, signed, signingKey)) throw GroupCryptoException.BadSenderSignature()

        // An unproven Nostr key is ignored, not fatal: it only offers an additional route.
        val nostrPubkeyHex = bytes(FIELD_NOSTR_PUBKEY, 32)?.let { pubkey ->
            SignedNostrBinding(
                pubkey,
                bytes(FIELD_NOSTR_ED25519_SIGNATURE, 64) ?: return@let null,
                bytes(FIELD_NOSTR_SCHNORR_SIGNATURE, 64) ?: return@let null
            )
        }?.takeIf { verifyNostrBinding(it, signingKey) }?.nostrPubkeyHex

        return GroupMessagePlaintext(
            messageID, signingKey, nickname, timestampMs, content, nostrPubkeyHex
        )
    }

    fun makeNostrBinding(
        signingKey: ByteArray,
        identity: NostrIdentity,
        sign: (ByteArray) -> ByteArray?
    ): SignedNostrBinding? {
        val pubkey = fixedHex(identity.publicKeyHex) ?: return null
        val content = concat(NOSTR_BINDING_DOMAIN, signingKey, pubkey)
        val ed25519 = sign(content)?.takeIf { it.size == 64 } ?: return null
        val schnorr = NostrCrypto.schnorrSign(sha256(content), identity.privateKeyHex)
            .dataFromHexString()?.takeIf { it.size == 64 } ?: return null
        return SignedNostrBinding(pubkey, ed25519, schnorr)
    }

    /** Both keys must sign, so neither a member nor a relay can claim someone else's key. */
    fun verifyNostrBinding(binding: SignedNostrBinding, signingKey: ByteArray): Boolean {
        val content = concat(NOSTR_BINDING_DOMAIN, signingKey, binding.nostrPubkey)
        return verify(binding.ed25519Signature, content, signingKey) &&
            NostrCrypto.schnorrVerify(
                sha256(content),
                binding.schnorrSignature.hexEncodedString(),
                binding.nostrPubkeyHex
            )
    }

    fun verify(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != 64 || publicKey.size != 32) return false
        return try {
            Ed25519Signer().run {
                init(false, Ed25519PublicKeyParameters(publicKey, 0))
                update(data, 0, data.size)
                verifySignature(signature)
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Bytes covered by message signature v2. Length prefixes and the nickname are what v1 lacked:
     * without them another member could rename the author or shift text between fields.
     */
    internal fun signingContent(
        groupID: ByteArray,
        epoch: Long,
        messageID: String,
        senderNickname: String,
        timestampMs: Long,
        content: String
    ): ByteArray {
        fun prefixed(text: String) = text.toByteArray().let { GroupTlv.uint32(it.size) + it }
        return concat(
            MESSAGE_SIGNING_DOMAIN,
            groupID,
            GroupTlv.epochData(epoch),
            prefixed(messageID),
            prefixed(senderNickname),
            GroupTlv.timestampData(timestampMs),
            prefixed(content)
        )
    }

    private fun isValidMessageID(messageID: String): Boolean =
        messageID.isNotEmpty() &&
            messageID.toByteArray().size <= MAX_MESSAGE_ID_BYTES &&
            messageID.none { it.code < 0x20 || it.code == 0x7f }

    /** Binds the readable header, so ciphertext cannot be replayed in another group or epoch. */
    private fun additionalData(groupID: ByteArray, epoch: Long): ByteArray =
        concat(groupID, GroupTlv.epochData(epoch))

    private fun crypt(
        encrypt: Boolean,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        input: ByteArray
    ): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val output = ByteArray(cipher.getOutputSize(input.size))
        var length = cipher.processBytes(input, 0, input.size, output, 0)
        length += cipher.doFinal(output, length)
        return output.copyOf(length)
    }
}
