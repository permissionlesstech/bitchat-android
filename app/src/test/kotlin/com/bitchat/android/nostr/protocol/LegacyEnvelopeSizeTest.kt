package com.bitchat.android.nostr.protocol

import com.bitchat.android.groups.GroupMessageDelivery
import com.bitchat.android.nostr.dm.NostrEmbeddedBitChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LegacyEnvelopeSizeTest {
    @Test
    fun `largest legacy group message the sender allows still decrypts`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        // Worst case: every code point takes four UTF-8 bytes, plus generous group sealing overhead.
        val payload = ByteArray(GroupMessageDelivery.MAX_CONTENT_LENGTH * 4 + 1_024) { (it % 251).toByte() }
        val embedded = requireNotNull(
            NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, recipient.publicKeyHex, "0011223344556677")
        )

        val wrap = NostrProtocol.createPrivateMessage(
            content = embedded,
            recipientPubkey = recipient.publicKeyHex,
            senderIdentity = sender,
            format = NostrProtocol.EnvelopeFormat.LEGACY_V2
        ).single()
        val outerBytes = wrap.content.toByteArray(Charsets.UTF_8).size
        // Larger than any NIP-44 v2 payload, so only the legacy bound admits it.
        assertTrue(outerBytes > NostrProtocol.MAXIMUM_PRIVATE_ENVELOPE_CIPHERTEXT_BYTES)
        assertTrue(outerBytes <= NostrProtocol.MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES)

        val opened = NostrProtocol.decryptPrivateMessageDetailed(wrap, recipient)
        assertNotNull(opened)
        assertEquals(embedded, opened!!.content)
    }

    @Test
    fun `maximum-length group message to a NIP-44 v2 peer falls back to the legacy envelope`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        // A maximum-length ASCII group message plus sealing overhead no longer fits one NIP-44 v2 layer.
        val payload = ByteArray(GroupMessageDelivery.MAX_CONTENT_LENGTH + 1_024) { (it % 251).toByte() }
        val embedded = requireNotNull(
            NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, recipient.publicKeyHex, "0011223344556677")
        )

        val wrap = NostrProtocol.createBitchatPrivateMessage(
            content = embedded,
            recipientPubkey = recipient.publicKeyHex,
            senderIdentity = sender,
            preferredFormat = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()

        assertTrue(wrap.content.startsWith("v2:"))
        val opened = requireNotNull(NostrProtocol.decryptPrivateMessageDetailed(wrap, recipient))
        assertEquals(NostrProtocol.EnvelopeFormat.LEGACY_V2, opened.format)
        assertEquals(embedded, opened.content)
    }

    @Test
    fun `group message that fits stays on NIP-44 v2 for a NIP-44 v2 peer`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val embedded = requireNotNull(
            NostrEmbeddedBitChat.encodeGroupMessageForNostr(
                ByteArray(4_096) { (it % 251).toByte() },
                recipient.publicKeyHex,
                "0011223344556677"
            )
        )

        val wrap = NostrProtocol.createBitchatPrivateMessage(
            content = embedded,
            recipientPubkey = recipient.publicKeyHex,
            senderIdentity = sender,
            preferredFormat = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()

        val opened = requireNotNull(NostrProtocol.decryptPrivateMessageDetailed(wrap, recipient))
        assertEquals(NostrProtocol.EnvelopeFormat.NIP44_V2, opened.format)
        assertEquals(embedded, opened.content)
    }

    @Test
    fun `legacy envelope above its bound is rejected before decryption`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val oversized = NostrEvent(
            pubkey = sender.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", recipient.publicKeyHex)),
            content = "v2:" + "A".repeat(NostrProtocol.MAXIMUM_LEGACY_ENVELOPE_CIPHERTEXT_BYTES)
        ).sign(sender.privateKeyHex)

        assertNull(NostrProtocol.decryptPrivateMessageDetailed(oversized, recipient))
    }
}
