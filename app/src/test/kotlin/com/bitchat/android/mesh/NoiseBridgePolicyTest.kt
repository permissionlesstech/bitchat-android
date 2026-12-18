package com.bitchat.android.mesh

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseBridgePolicyTest {
    private val localPeerID = "1111222233334444"
    private val remotePeerID = "5555666677778888"
    private val thirdPartyPeerID = "9999aaaabbbbcccc"

    @Test
    fun `drops locally originated Noise packets addressed to a direct recipient on target transport`() {
        val handshake = packet(MessageType.NOISE_HANDSHAKE, senderID = localPeerID, recipientID = remotePeerID)
        val encrypted = packet(MessageType.NOISE_ENCRYPTED, senderID = localPeerID, recipientID = remotePeerID)

        assertTrue(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = handshake,
                localPeerID = localPeerID,
                isDirectRecipient = { it == remotePeerID }
            )
        )
        assertTrue(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = encrypted,
                localPeerID = localPeerID,
                isDirectRecipient = { it == remotePeerID }
            )
        )
    }

    @Test
    fun `allows locally originated Noise packets when recipient is not directly connected on target transport`() {
        val handshake = packet(MessageType.NOISE_HANDSHAKE, senderID = localPeerID, recipientID = remotePeerID)
        val encrypted = packet(MessageType.NOISE_ENCRYPTED, senderID = localPeerID, recipientID = remotePeerID)

        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = handshake,
                localPeerID = localPeerID,
                isDirectRecipient = { false }
            )
        )
        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = encrypted,
                localPeerID = localPeerID,
                isDirectRecipient = { false }
            )
        )
    }

    @Test
    fun `allows relayed third-party Noise packets even when recipient is direct on target transport`() {
        val relayedHandshake = packet(
            MessageType.NOISE_HANDSHAKE,
            senderID = thirdPartyPeerID,
            recipientID = remotePeerID
        )
        val relayedEncrypted = packet(
            MessageType.NOISE_ENCRYPTED,
            senderID = thirdPartyPeerID,
            recipientID = remotePeerID
        )

        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = relayedHandshake,
                localPeerID = localPeerID,
                isDirectRecipient = { it == remotePeerID }
            )
        )
        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
                packet = relayedEncrypted,
                localPeerID = localPeerID,
                isDirectRecipient = { it == remotePeerID }
            )
        )
    }

    @Test
    fun `never drops non-Noise or broadcast packets`() {
        val announce = packet(MessageType.ANNOUNCE, senderID = localPeerID, recipientID = null)
        val publicMessage = packet(
            MessageType.MESSAGE,
            senderID = localPeerID,
            recipientID = SpecialRecipients.BROADCAST.toHexStringForTest()
        )
        val addressedMessage = packet(
            MessageType.MESSAGE,
            senderID = localPeerID,
            recipientID = remotePeerID
        )

        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(announce, localPeerID) { true }
        )
        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(publicMessage, localPeerID) { true }
        )
        assertFalse(
            NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(addressedMessage, localPeerID) { true }
        )
    }

    private fun packet(
        type: MessageType,
        senderID: String,
        recipientID: String?
    ): BitchatPacket = BitchatPacket(
        version = 1u,
        type = type.value,
        senderID = senderID.hexToBytes(),
        recipientID = recipientID?.hexToBytes(),
        timestamp = 1_700_000_000_000uL,
        payload = byteArrayOf(0x01, 0x02, 0x03),
        ttl = 6u
    )

    private fun String.hexToBytes(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.toHexStringForTest(): String =
        joinToString("") { "%02x".format(it) }
}
