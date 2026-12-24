package com.bitchat.android.mesh.incoming

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMessagePacketPolicyTest {
    @Test
    fun `a well-formed recent broadcast is accepted`() {
        assertTrue(GroupMessagePacketPolicy.isAcceptable(packet(), NOW_MS))
        assertTrue(GroupMessagePacketPolicy.isAcceptable(packet(recipient = null), NOW_MS))
    }

    @Test
    fun `only broadcasts are accepted`() {
        assertFalse(
            GroupMessagePacketPolicy.isAcceptable(packet(recipient = ByteArray(8) { 1 }), NOW_MS)
        )
    }

    @Test
    fun `packets dated too far ahead or back are refused`() {
        val skew = GroupMessagePacketPolicy.MAX_FUTURE_SKEW_MS
        val age = GroupMessagePacketPolicy.MAX_AGE_MS
        assertTrue(GroupMessagePacketPolicy.isAcceptable(packet(NOW_MS + skew), NOW_MS))
        assertFalse(GroupMessagePacketPolicy.isAcceptable(packet(NOW_MS + skew + 1), NOW_MS))
        assertTrue(GroupMessagePacketPolicy.isAcceptable(packet(NOW_MS - age), NOW_MS))
        assertFalse(GroupMessagePacketPolicy.isAcceptable(packet(NOW_MS - age - 1), NOW_MS))
        val farFuture = packet().copy(timestamp = ULong.MAX_VALUE)
        assertFalse(GroupMessagePacketPolicy.isAcceptable(farFuture, NOW_MS))
    }

    @Test
    fun `malformed envelopes are refused`() {
        listOf(
            ByteArray(0),
            envelope().copyOf(envelope().size - 1),
            envelope(ciphertextLength = 16),
            envelope(groupIDLength = 15),
            envelope(nonceLength = 11),
            envelope(epochLength = 3),
            envelope(withNonce = false),
            byteArrayOf(0x01, 0x00)
        ).forEach { payload ->
            assertFalse(GroupMessagePacketPolicy.isAcceptable(packet(payload = payload), NOW_MS))
        }
    }

    @Test
    fun `silent telemetry envelopes are recognized without rejecting them`() {
        val silent = envelope() + byteArrayOf(0x05, 0x00, 0x01, 0x01)
        assertTrue(GroupMessagePacketPolicy.isAcceptable(packet(payload = silent), NOW_MS))
        assertTrue(GroupMessagePacketPolicy.isSilentTelemetry(silent))

        assertFalse(GroupMessagePacketPolicy.isSilentTelemetry(envelope()))
        assertFalse(GroupMessagePacketPolicy.isSilentTelemetry(envelope() + byteArrayOf(0x05, 0x00, 0x01, 0x02)))
        assertFalse(GroupMessagePacketPolicy.isSilentTelemetry(envelope() + byteArrayOf(0x05, 0x00, 0x02, 0x01, 0x01)))
        assertFalse(GroupMessagePacketPolicy.isSilentTelemetry(ByteArray(0)))
        assertFalse(GroupMessagePacketPolicy.isSilentTelemetry(byteArrayOf(0x05, 0x00, 0x01)))
    }

    private fun packet(
        timestampMs: Long = NOW_MS,
        recipient: ByteArray? = SpecialRecipients.BROADCAST,
        payload: ByteArray = envelope()
    ) = BitchatPacket(
        type = MessageType.GROUP_MESSAGE.value,
        senderID = ByteArray(8) { 0x11 },
        recipientID = recipient,
        timestamp = timestampMs.toULong(),
        payload = payload,
        ttl = 7u
    )

    private fun envelope(
        groupIDLength: Int = 16,
        epochLength: Int = 4,
        nonceLength: Int = 12,
        ciphertextLength: Int = 17,
        withNonce: Boolean = true
    ): ByteArray {
        val fields = mutableListOf(1 to groupIDLength, 2 to epochLength)
        if (withNonce) fields += 3 to nonceLength
        fields += 4 to ciphertextLength
        return fields.flatMap { (type, length) ->
            listOf(type.toByte(), (length ushr 8).toByte(), length.toByte()) +
                List(length) { 0x2A.toByte() }
        }.toByteArray()
    }

    private companion object {
        const val NOW_MS = 1_700_000_000_000L
    }
}
