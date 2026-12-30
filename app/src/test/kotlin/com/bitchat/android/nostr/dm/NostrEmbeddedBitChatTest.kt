package com.bitchat.android.nostr.dm

import android.os.Build
import com.bitchat.android.features.media.remote.RemoteMediaFixture
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Geohash (recipient-less) envelopes must never carry the mesh peer ID: it is the
 * stable Noise fingerprint prefix, so it would link a geohash persona to the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class NostrEmbeddedBitChatTest {

    @Test
    fun `geohash private message carries a fresh random sender ID`() {
        val first = decode(NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hi", "m1"))
        val second = decode(NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hi", "m1"))

        assertEquals(8, first.senderID.size)
        assertFalse(
            "Each envelope must use its own sender ID",
            first.senderID.contentEquals(second.senderID)
        )
        assertNull(first.recipientID)

        val payload = NoisePayload.decode(first.payload)!!
        assertEquals(NoisePayloadType.PRIVATE_MESSAGE, payload.type)
        val pm = PrivateMessagePacket.decode(payload.data)!!
        assertEquals("m1", pm.messageID)
        assertEquals("hi", pm.content)
    }

    @Test
    fun `geohash acks carry a fresh random sender ID`() {
        for (type in listOf(NoisePayloadType.DELIVERED, NoisePayloadType.READ_RECEIPT)) {
            val first = decode(NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(type, "m1"))
            val second = decode(NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(type, "m1"))

            assertEquals(8, first.senderID.size)
            assertFalse(first.senderID.contentEquals(second.senderID))
            assertNull(first.recipientID)
            val payload = NoisePayload.decode(first.payload)!!
            assertEquals(type, payload.type)
            assertEquals("m1", String(payload.data, Charsets.UTF_8))
        }
    }

    @Test
    fun `group payloads are wrapped like on iOS`() {
        val recipient = "8899aabbccddeeff" + "00".repeat(24)
        val sender = "0011223344556677"
        val message = decode(
            NostrEmbeddedBitChat.encodeGroupMessageForNostr(byteArrayOf(1, 2), recipient, sender)
        )
        assertEquals(MessageType.GROUP_MESSAGE.value, message.type)
        assertEquals(listOf<Byte>(1, 2), message.payload.toList())

        for (type in listOf(NoisePayloadType.GROUP_INVITE, NoisePayloadType.GROUP_KEY_UPDATE)) {
            val state = decode(
                NostrEmbeddedBitChat.encodeGroupStateForNostr(
                    type, byteArrayOf(3), recipient, sender
                )
            )
            assertEquals(MessageType.NOISE_ENCRYPTED.value, state.type)
            val payload = NoisePayload.decode(state.payload)!!
            assertEquals(type, payload.type)
            assertEquals(listOf<Byte>(3), payload.data.toList())
        }
        assertNull(
            NostrEmbeddedBitChat.encodeGroupStateForNostr(
                NoisePayloadType.PRIVATE_MESSAGE, byteArrayOf(3), recipient, sender
            )
        )
        // The longest message must fit too.
        val long = ByteArray(0x10000 + 1)
        assertEquals(
            long.size,
            decode(NostrEmbeddedBitChat.encodeGroupMessageForNostr(long, recipient, sender))
                .payload.size
        )
    }

    @Test
    fun `favorites envelope still carries the given sender ID`() {
        val senderPeerID = "0011223344556677"
        val packet = decode(
            NostrEmbeddedBitChat.encodePMForNostr(
                content = "hi",
                messageID = "m1",
                recipientPeerID = "8899aabbccddeeff",
                senderPeerID = senderPeerID
            )
        )

        assertEquals(senderPeerID, packet.senderID.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `only media references may be longer than a short message`() {
        val marker = RemoteMediaFixture.MARKER
        val packet = decode(
            NostrEmbeddedBitChat.encodePMForNostr(
                content = marker,
                messageID = "m1",
                recipientPeerID = "8899aabbccddeeff",
                senderPeerID = "0011223344556677"
            )
        )
        val payload = NoisePayload.decode(packet.payload)!!
        assertEquals(marker, PrivateMessagePacket.decode(payload.data)!!.content)

        assertNull(NostrEmbeddedBitChat.encodePMForNostrNoRecipient("x".repeat(256), "m1"))
        assertNull(NostrEmbeddedBitChat.encodePMForNostrNoRecipient("$marker hi", "m1"))
    }

    @Test
    fun `verified Ed25519 co-signed favorite acceptance bundle encodes via extended TLV while forged bundle fails`() {
        val noiseKey = ByteArray(32) { (it + 5).toByte() }
        val edPriv = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(
            ByteArray(32) { (it + 0x22).toByte() },
            0
        )
        val edPub = edPriv.generatePublicKey().encoded
        val nostr = NostrIdentity.generate()
        val invite = requireNotNull(
            com.bitchat.android.invite.FriendInvite.makeSigned(
                nickname = "alice",
                noisePublicKey = noiseKey,
                signingPublicKey = edPub,
                nostrIdentity = nostr,
                signWithEd25519 = { msg ->
                    org.bouncycastle.crypto.signers.Ed25519Signer().run {
                        init(true, edPriv)
                        update(msg, 0, msg.size)
                        generateSignature()
                    }
                }
            )
        )
        val signedPayload = invite.favoriteAcceptancePayload(includeEd25519Binding = true)
        val packet = decode(
            NostrEmbeddedBitChat.encodePMForNostr(
                content = signedPayload,
                messageID = "fav-1",
                recipientPeerID = "8899aabbccddeeff",
                senderPeerID = "0011223344556677"
            )
        )
        val payload = NoisePayload.decode(packet.payload)!!
        assertEquals(signedPayload, PrivateMessagePacket.decode(payload.data)!!.content)

        val signature = signedPayload.substringAfter(":ed25519=").substringBefore(':')
        val forged = signedPayload.replace(signature, signature.dropLast(4) + "AAAA")
        assertNull(
            NostrEmbeddedBitChat.encodePMForNostr(
                content = forged,
                messageID = "fav-2",
                recipientPeerID = "8899aabbccddeeff",
                senderPeerID = "0011223344556677"
            )
        )
    }

    private fun decode(embedded: String?): BitchatPacket {
        val content = requireNotNull(embedded).removePrefix("bitchat1:")
        return requireNotNull(BitchatPacket.fromBinaryData(Base64.getUrlDecoder().decode(content)))
    }
}
