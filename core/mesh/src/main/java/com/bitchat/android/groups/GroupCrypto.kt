package com.bitchat.android.groups

import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrKeys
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
    val ciphertext: ByteArray,
    /**
     * Set on Crew Mode pins without text and on mini app traffic (field `0x05`), so that a receiver
     * can skip alerting before it decrypts anything. It is a hint only: the decrypted message decides what is shown.
     */
    val isSilentTelemetry: Boolean = false
) {
    fun encode(): ByteArray = GroupTlv.encode(
        buildList {
            add(FIELD_GROUP_ID to groupID)
            add(FIELD_EPOCH to GroupTlv.epochData(epoch))
            add(FIELD_NONCE to nonce)
            add(FIELD_CIPHERTEXT to ciphertext)
            if (isSilentTelemetry) add(FIELD_SILENT_TELEMETRY to byteArrayOf(SILENT_TELEMETRY))
        }
    )

    companion object {
        private const val FIELD_GROUP_ID = 0x01
        private const val FIELD_EPOCH = 0x02
        private const val FIELD_NONCE = 0x03
        private const val FIELD_CIPHERTEXT = 0x04
        private const val FIELD_SILENT_TELEMETRY = 0x05
        private const val SILENT_TELEMETRY: Byte = 0x01

        fun decode(data: ByteArray): GroupMessageEnvelope? {
            val values = GroupTlv.parse(data)?.associate { it.type to it.value } ?: return null
            return GroupMessageEnvelope(
                values[FIELD_GROUP_ID]?.takeIf { it.size == BitchatGroup.GROUP_ID_LENGTH }
                    ?: return null,
                values[FIELD_EPOCH]?.let(GroupTlv::epoch) ?: return null,
                values[FIELD_NONCE]?.takeIf { it.size == 12 } ?: return null,
                values[FIELD_CIPHERTEXT]?.takeIf { it.size > 16 } ?: return null,
                isSilentTelemetry = values[FIELD_SILENT_TELEMETRY]
                    ?.contentEquals(byteArrayOf(SILENT_TELEMETRY)) == true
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
    private const val FIELD_CREW_LOCATION = 0x0a
    private const val FIELD_CREW_CHECK_IN = 0x0b
    private const val FIELD_CREW_TELEMETRY_SIGNATURE = 0x0c
    private const val FIELD_SIGNATURE_V2 = 0x0d
    private const val FIELD_WALKIE_PTT = 0x0e
    private const val FIELD_WALKIE_PTT_SIGNATURE = 0x0f
    private const val FIELD_APP_FRAME = 0x10
    private const val FIELD_APP_SIGNATURE = 0x11

    private const val MAX_MESSAGE_ID_BYTES = 128
    private val MESSAGE_SIGNING_DOMAIN = "bitchat-group-msg-v2".toByteArray()
    private val NOSTR_BINDING_DOMAIN = "bitchat-group-nostr-bind-v1".toByteArray()
    private val CREW_TELEMETRY_DOMAIN = "bitchat-crew-v1".toByteArray()
    private val WALKIE_PTT_DOMAIN = "bitchat-walkie-v1".toByteArray()
    private val APP_FRAME_DOMAIN = "bitchat-app-v1".toByteArray()
    private val random = SecureRandom()

    /**
     * Encrypts a message for everyone holding [key] and signs it as its author. Returns the
     * payload of a [com.bitchat.android.protocol.MessageType.GROUP_MESSAGE] packet.
     *
     * A Crew Mode pin or check-in gets a signature of its own, so that it cannot be moved to
     * another message. A pin without text is marked as silent in the cleartext envelope.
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
        crew: CrewTelemetry? = null,
        walkiePtt: WalkiePttPayload? = null,
        appFrame: ByteArray? = null,
        nonce: ByteArray = ByteArray(12).also(random::nextBytes),
        sign: (ByteArray) -> ByteArray?
    ): ByteArray {
        if (!isValidMessageID(messageID)) throw GroupCryptoException.MalformedPayload()
        val locationBytes = crew?.location?.encode()
        val checkInBytes = crew?.checkIn?.encode()
        val telemetrySignature = if (crew != null) {
            sign(
                crewTelemetrySigningContent(
                    groupID, epoch, messageID, timestampMs, locationBytes, checkInBytes
                )
            )?.takeIf { it.size == 64 } ?: throw GroupCryptoException.SigningFailed()
        } else {
            null
        }
        val walkiePttBytes = walkiePtt?.encode()
        val walkiePttSignature = if (walkiePttBytes != null) {
            sign(
                walkiePttSigningContent(groupID, epoch, messageID, timestampMs, walkiePttBytes)
            )?.takeIf { it.size == 64 } ?: throw GroupCryptoException.SigningFailed()
        } else {
            null
        }
        val appSignature = if (appFrame != null) {
            sign(appFrameSigningContent(groupID, epoch, messageID, timestampMs, appFrame))
                ?.takeIf { it.size == 64 } ?: throw GroupCryptoException.SigningFailed()
        } else {
            null
        }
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
            locationBytes?.let { fields += FIELD_CREW_LOCATION to it }
            checkInBytes?.let { fields += FIELD_CREW_CHECK_IN to it }
            telemetrySignature?.let { fields += FIELD_CREW_TELEMETRY_SIGNATURE to it }
            walkiePttBytes?.let { fields += FIELD_WALKIE_PTT to it }
            walkiePttSignature?.let { fields += FIELD_WALKIE_PTT_SIGNATURE to it }
            appFrame?.let { fields += FIELD_APP_FRAME to it }
            appSignature?.let { fields += FIELD_APP_SIGNATURE to it }
            val ciphertext = crypt(
                encrypt = true, key, nonce, additionalData(groupID, epoch), GroupTlv.encode(fields)
            )
            GroupMessageEnvelope(
                groupID,
                epoch,
                nonce,
                ciphertext,
                isSilentTelemetry = content.isBlank() &&
                    (appFrame != null || (crew?.location != null && crew.checkIn == null))
            ).encode()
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
        val parsed = GroupTlv.parse(inner) ?: throw GroupCryptoException.MalformedPayload()
        val values = parsed.associate { it.type to it.value }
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

        // As on iOS, the last extension field of the right size counts and others are skipped.
        fun lastField(field: Int, size: Int) =
            parsed.lastOrNull { it.type == field && it.value.size == size }?.value
        // Telemetry without a valid signature of its author is dropped. The text still counts.
        val locationBytes = lastField(FIELD_CREW_LOCATION, CrewLocationBeacon.WIRE_SIZE)
        val checkInBytes = lastField(FIELD_CREW_CHECK_IN, CrewCheckInPayload.WIRE_SIZE)
        val telemetryIsSigned = (locationBytes != null || checkInBytes != null) &&
            lastField(FIELD_CREW_TELEMETRY_SIGNATURE, 64)?.let { telemetrySignature ->
                verify(
                    telemetrySignature,
                    crewTelemetrySigningContent(
                        envelope.groupID,
                        envelope.epoch,
                        messageID,
                        timestampMs,
                        locationBytes,
                        checkInBytes
                    ),
                    signingKey
                )
            } == true

        // Walkie PTT metadata without a valid author signature or matching voice burst ID is dropped.
        val hasWalkiePttExtension = parsed.any {
            it.type == FIELD_WALKIE_PTT || it.type == FIELD_WALKIE_PTT_SIGNATURE
        }
        val walkiePttBytes = lastField(FIELD_WALKIE_PTT, WalkiePttPayload.WIRE_SIZE)
        val walkiePttSignature = lastField(FIELD_WALKIE_PTT_SIGNATURE, 64)
        val walkiePtt = if (walkiePttBytes != null && walkiePttSignature != null) {
            WalkiePttPayload.decode(walkiePttBytes)?.takeIf { decoded ->
                verify(
                    walkiePttSignature,
                    walkiePttSigningContent(
                        envelope.groupID,
                        envelope.epoch,
                        messageID,
                        timestampMs,
                        walkiePttBytes
                    ),
                    signingKey
                ) && run {
                    // The local name, without any directories, is what names the burst from here on.
                    val contentBurstID = RemoteMediaReference.parse(content)?.let { ref ->
                        LiveVoiceManager.burstIDFromVoiceFileName(ref.localFileName)
                    }
                    contentBurstID == null || contentBurstID == decoded.burstIDHex
                }
            }
        } else {
            null
        }

        // Holders of the group key can add fields to a message, so what an app says needs its author's
        // signature as well. It is never mixed with text.
        val appFrame = parsed.lastOrNull { it.type == FIELD_APP_FRAME }?.value?.takeIf { frame ->
            content.isEmpty() && lastField(FIELD_APP_SIGNATURE, 64)?.let { appSignature ->
                verify(
                    appSignature,
                    appFrameSigningContent(
                        envelope.groupID, envelope.epoch, messageID, timestampMs, frame
                    ),
                    signingKey
                )
            } == true
        }

        return GroupMessagePlaintext(
            messageID,
            signingKey,
            nickname,
            timestampMs,
            content,
            nostrPubkeyHex,
            crew = if (telemetryIsSigned) {
                CrewTelemetry.of(
                    locationBytes?.let(CrewLocationBeacon::decode),
                    checkInBytes?.let(CrewCheckInPayload::decode)
                )
            } else {
                null
            },
            walkiePtt = walkiePtt,
            hasWalkiePttExtension = hasWalkiePttExtension,
            appFrame = appFrame
        )
    }

    fun makeNostrBinding(
        signingKey: ByteArray,
        identity: NostrKeys,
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

    /**
     * Bytes covered by a Crew Mode telemetry signature. Matches iOS: the message ID has no length
     * prefix, and each telemetry field one length byte, zero when the field is absent.
     */
    internal fun crewTelemetrySigningContent(
        groupID: ByteArray,
        epoch: Long,
        messageID: String,
        timestampMs: Long,
        locationBytes: ByteArray?,
        checkInBytes: ByteArray?
    ): ByteArray {
        val location = locationBytes ?: ByteArray(0)
        val checkIn = checkInBytes ?: ByteArray(0)
        require(location.size <= 0xFF && checkIn.size <= 0xFF)
        return concat(
            CREW_TELEMETRY_DOMAIN,
            groupID,
            GroupTlv.epochData(epoch),
            messageID.toByteArray(),
            GroupTlv.timestampData(timestampMs),
            byteArrayOf(location.size.toByte()),
            location,
            byteArrayOf(checkIn.size.toByte()),
            checkIn
        )
    }

    /** Bytes covered by a Walkie PTT v1 signature, binding the burst metadata to this message. */
    internal fun walkiePttSigningContent(
        groupID: ByteArray,
        epoch: Long,
        messageID: String,
        timestampMs: Long,
        pttBytes: ByteArray
    ): ByteArray {
        require(pttBytes.size <= 0xFF)
        val messageIDBytes = messageID.toByteArray()
        return concat(
            WALKIE_PTT_DOMAIN,
            groupID,
            GroupTlv.epochData(epoch),
            GroupTlv.uint32(messageIDBytes.size),
            messageIDBytes,
            GroupTlv.timestampData(timestampMs),
            byteArrayOf(pttBytes.size.toByte()),
            pttBytes
        )
    }

    /** Bytes covered by the signature of a mini app frame, binding it to this message. */
    internal fun appFrameSigningContent(
        groupID: ByteArray,
        epoch: Long,
        messageID: String,
        timestampMs: Long,
        frame: ByteArray
    ): ByteArray {
        val messageIDBytes = messageID.toByteArray()
        return concat(
            APP_FRAME_DOMAIN,
            groupID,
            GroupTlv.epochData(epoch),
            GroupTlv.uint32(messageIDBytes.size),
            messageIDBytes,
            GroupTlv.timestampData(timestampMs),
            GroupTlv.uint32(frame.size),
            frame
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
