package com.bitchat.android.groups

import com.bitchat.android.mesh.GroupMessagePacketPolicy
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ios-*.hex` were produced by the iOS implementation, with the same synthetic people. The digests
 * pin payloads made here that the iOS implementation was seen to decode and verify.
 */
class GroupProtocolTest {
    private val groupID = ByteArray(16) { it.toByte() }
    private val key = ByteArray(32) { 0x61 }
    private val founder = TestPerson(1)
    private val author = TestPerson(2)
    private val third = TestPerson(3)

    private val plainGroup = BitchatGroup(
        groupID, "Trail crew 🏔️", 7, listOf(founder.member(), author.member()), founder.fingerprint
    )
    private val adminGroup = BitchatGroup(
        groupID,
        "Trail crew 🏔️",
        8,
        listOf(founder.member(withRoute = true), author.member(withRoute = true), third.member()),
        founder.fingerprint,
        listOf(founder.fingerprint, author.fingerprint),
        crewModeEnabled = true
    )
    private val fullGroup = BitchatGroup(
        groupID, "Everyone", 2, (1..64).map { TestPerson(it).member() }, founder.fingerprint
    )

    // States

    @Test
    fun `states from iOS decode and verify`() {
        val plain = GroupStatePayload.decode(iosVector("state-plain"))!!
        assertEquals(plainGroup, plain.group)
        assertArrayEquals(key, plain.key)
        assertEquals(founder.fingerprint, plain.signerFingerprint)
        assertTrue(plain.verify(existing = null))

        val admin = GroupStatePayload.decode(iosVector("state-admin"))!!
        assertEquals(adminGroup, admin.group)
        assertEquals(author.fingerprint, admin.signerFingerprint)
        assertTrue(admin.verify(existing = null))
        assertTrue(admin.verify(existing = adminGroup))

        val full = GroupStatePayload.decode(iosVector("state-64"))!!
        assertEquals(fullGroup, full.group)
        assertTrue(full.verify(existing = null))
    }

    @Test
    fun `states keep the bytes that iOS verified`() {
        assertDigest(
            "9ef896308f69e2a46b944f41277bdcefe8e45a738a4d4555c89672fee8e5640a",
            state(plainGroup, founder)
        )
        assertDigest(
            "a5089e40dca9f99acc0a37b660e93bdc98d20f0bafe12c98920b3f283bf32d2f",
            state(adminGroup, author)
        )
        assertDigest(
            "e2d412449168cf54f0eb138d48e4756cac170720e9ea0b08e209d408194860d6",
            state(fullGroup, founder)
        )
    }

    @Test
    fun `minimal removal notices decode, verify, and keep stable wire bytes`() {
        val removalGroup = plainGroup.copy(
            epoch = 8,
            members = listOf(founder.member()),
            adminFingerprints = listOf(founder.fingerprint),
            crewModeEnabled = false
        )
        val payload = GroupStatePayload.makeSigned(
            removalGroup,
            GroupKeyDelivery.REMOVAL_NOTICE_KEY.bytes,
            founder.fingerprint,
            founder::sign
        )!!.encode()!!
        val decoded = GroupStatePayload.decode(payload)!!
        assertEquals(removalGroup, decoded.group)
        assertArrayEquals(GroupKeyDelivery.REMOVAL_NOTICE_KEY.bytes, decoded.key)
        assertTrue(decoded.verify(existing = plainGroup))
        assertFalse(decoded.group.isMember(author.fingerprint))
        assertDigest("00e6843dffac44bf31533627774634c5803b21e0ba3a47300546b7639b81aa3a", payload)
    }

    @Test
    fun `a state signed with anything but the current signature is rejected`() {
        val valid = state(adminGroup, author)
        assertNotNull(GroupStatePayload.decode(valid))
        // Only the field of the older iOS signature is left.
        assertNull(GroupStatePayload.decode(withoutField(valid, 0x0c)))
        // The older signature itself carries no weight.
        val onlyCurrent = GroupStatePayload.decode(withoutField(valid, 0x07))!!
        assertTrue(onlyCurrent.verify(existing = null))
    }

    @Test
    fun `every part of a state is covered by its signature`() {
        val fields = GroupTlv.parse(state(adminGroup, author))!!
        val covered = fields.filter { it.type != 0x07 }
        assertEquals(11, covered.size)
        covered.forEach { field ->
            field.value.indices.forEach { index ->
                val changed = fields.map {
                    if (it !== field) it.type to it.value
                    else it.type to it.value.copyOf().also { bytes ->
                        bytes[index] = (bytes[index].toInt() xor 1).toByte()
                    }
                }
                val decoded = GroupStatePayload.decode(GroupTlv.encode(changed))
                assertFalse(
                    "field ${field.type} byte $index",
                    decoded != null && decoded.verify(existing = null)
                )
            }
        }
    }

    @Test
    fun `signer must already be an admin with the stored key`() {
        val stored = adminGroup.copy(adminFingerprints = listOf(founder.fingerprint))
        val byAuthor = GroupStatePayload.decode(state(adminGroup, author))!!
        assertTrue(byAuthor.verify(existing = null))
        assertFalse(byAuthor.verify(existing = stored))

        // Same fingerprint, but the roster names the signer's own new key.
        val impostor = TestPerson(9)
        val swapped = adminGroup.copy(
            members = listOf(
                founder.member().copy(signingKey = impostor.signingKey),
                author.member(),
                third.member()
            )
        )
        val forged = GroupStatePayload.decode(
            GroupStatePayload.makeSigned(
                swapped, key, founder.fingerprint, impostor::sign
            )!!.encode()!!
        )!!
        assertTrue(forged.verify(existing = null))
        assertFalse(forged.verify(existing = adminGroup))
    }

    @Test
    fun `malformed states are rejected`() {
        val valid = state(adminGroup, author)
        for (length in 0 until valid.size) {
            assertNull("length $length", GroupStatePayload.decode(valid.copyOf(length)))
        }
        val fields = GroupTlv.parse(valid)!!.map { it.type to it.value }
        fields.forEach { repeated ->
            assertNull(GroupStatePayload.decode(GroupTlv.encode(fields + repeated)))
        }
        // Unknown fields are left for future versions.
        assertNotNull(
            GroupStatePayload.decode(GroupTlv.encode(fields + (0x7f to byteArrayOf(1))))
        )

        val tooMany = fields.map { (type, value) ->
            if (type == 0x05) type to value.copyOf().also { it[0] = 65 } else type to value
        }
        assertNull(GroupStatePayload.decode(GroupTlv.encode(tooMany)))
        assertNull(GroupStatePayload.decode(state(plainGroup.copy(epoch = 0), founder)))
        assertNull(GroupStatePayload.decode(state(plainGroup.copy(epoch = 0xffff_ffff), founder)))
        assertNull(GroupStatePayload.decode(state(plainGroup.copy(name = "x".repeat(41)), founder)))
        assertNull(
            GroupStatePayload.decode(
                state(plainGroup.copy(members = listOf(founder.member(), founder.member())), founder)
            )
        )
        // Nobody to pin as the founder.
        assertNull(
            GroupStatePayload.decode(state(plainGroup.copy(members = listOf(author.member())), founder))
        )
        // An all-zero group key is rejected.
        val zeroKeyPayload = GroupStatePayload.makeSigned(
            plainGroup, ByteArray(BitchatGroup.KEY_LENGTH), founder.fingerprint, founder::sign
        )!!.encode()!!
        assertNull(GroupStatePayload.decode(zeroKeyPayload))
    }

    @Test
    fun `group names count what people see as one character`() {
        assertTrue(BitchatGroup.isValidName("x".repeat(40)))
        assertFalse(BitchatGroup.isValidName("x".repeat(41)))
        assertTrue(BitchatGroup.isValidName("🏔️".repeat(20)))
        assertFalse(BitchatGroup.isValidName("🏔️".repeat(30)))
        assertFalse(BitchatGroup.isValidName("  "))
    }

    // Messages

    @Test
    fun `messages from iOS open and verify`() {
        val message = open(iosVector("message"))
        assertEquals("Hello from iOS 👋", message.content)
        assertEquals("11111111-2222-4333-8444-555555555555", message.messageID)
        assertEquals(author.nickname, message.senderNickname)
        assertArrayEquals(author.signingKey, message.senderSigningKey)
        assertEquals(TIMESTAMP_MS, message.timestampMs)
        assertEquals(author.nostr.publicKeyHex, message.senderNostrPubkeyHex)
    }

    @Test
    fun `iOS Crew Mode messages open without their extra fields`() {
        assertEquals("✅ Safe", open(iosVector("message-checkin")).content)
        assertEquals("", open(iosVector("message-beacon")).content)
    }

    @Test
    fun `relays without groups accept the envelopes of both clients`() {
        // Wear and other relays check the framing without the groups package.
        listOf(
            iosVector("message"), iosVector("message-checkin"), iosVector("message-beacon"), message()
        ).forEach { payload ->
            assertNotNull(GroupMessageEnvelope.decode(payload))
            assertTrue(GroupMessagePacketPolicy.hasEnvelopeShape(payload))
        }
    }

    @Test
    fun `messages keep the bytes that iOS verified`() {
        // Proofs of a Nostr key are randomized, so the pinned message has none.
        assertDigest("83d97dd8f62f5cdf7895070cad066b5fcb33d40776c83a17fb3b0739168e410c", message(binding = null))
        val opened = open(message())
        assertEquals("Hello from Android 👋", opened.content)
        assertEquals(author.nostr.publicKeyHex, opened.senderNostrPubkeyHex)
    }

    @Test
    fun `a message without the current signature is rejected`() {
        val withoutCurrent = reseal { fields -> fields.filterNot { it.first == 0x0d } }
        assertThrows(GroupCryptoException.MalformedPayload::class.java) { open(withoutCurrent) }
        // The older iOS signature is never needed or checked.
        assertEquals(
            "Hello from Android 👋",
            open(reseal { fields -> fields.filterNot { it.first == 0x06 } }).content
        )
    }

    @Test
    fun `a member cannot change another member's message or nickname`() {
        listOf(0x01, 0x03, 0x05).forEach { field ->
            val changed = reseal { fields ->
                fields.map { (type, value) ->
                    if (type == field) type to "changed".toByteArray() else type to value
                }
            }
            assertThrows(GroupCryptoException.BadSenderSignature::class.java) { open(changed) }
        }
    }

    @Test
    fun `a message opens only in its own group and epoch`() {
        val envelope = GroupMessageEnvelope.decode(message())!!
        val otherEpoch =
            GroupMessageEnvelope(envelope.groupID, 8, envelope.nonce, envelope.ciphertext)
        val otherGroup =
            GroupMessageEnvelope(ByteArray(16), 7, envelope.nonce, envelope.ciphertext)
        listOf(otherEpoch, otherGroup).forEach {
            assertThrows(GroupCryptoException.DecryptionFailed::class.java) {
                GroupCrypto.openMessage(it, key)
            }
        }
        assertThrows(GroupCryptoException.DecryptionFailed::class.java) {
            GroupCrypto.openMessage(envelope, ByteArray(32))
        }
    }

    @Test
    fun `a Nostr key counts only with proof from both keys`() {
        fun routeWith(binding: SignedNostrBinding) = open(
            reseal { fields ->
                fields.filterNot { it.first in 0x07..0x09 } + listOf(
                    0x07 to binding.nostrPubkey,
                    0x08 to binding.ed25519Signature,
                    0x09 to binding.schnorrSignature
                )
            }
        ).senderNostrPubkeyHex

        val mine = binding(author)
        val theirs = binding(third)
        assertEquals(author.nostr.publicKeyHex, routeWith(mine))
        assertNull(routeWith(theirs))
        assertNull(
            routeWith(
                SignedNostrBinding(
                    theirs.nostrPubkey, mine.ed25519Signature, theirs.schnorrSignature
                )
            )
        )
        assertNull(
            routeWith(
                SignedNostrBinding(
                    mine.nostrPubkey, mine.ed25519Signature, theirs.schnorrSignature
                )
            )
        )
    }

    @Test
    fun `message IDs are bounded and printable`() {
        listOf("", "line\nbreak", "x".repeat(129)).forEach { id ->
            assertThrows(GroupCryptoException.MalformedPayload::class.java) { message(id = id) }
        }
    }

    @Test
    fun `a signing failure is reported`() {
        assertThrows(GroupCryptoException.SigningFailed::class.java) {
            GroupCrypto.sealMessage(
                "hi", "id", "me", author.signingKey, null, 1, groupID, 1, key
            ) { null }
        }
    }

    // Key requests

    @Test
    fun `key requests work in both directions`() {
        val fromIos = GroupKeySyncRequest.decode(iosVector("keysync"))!!
        assertArrayEquals(groupID, fromIos.groupID)
        assertEquals(7L, fromIos.currentEpoch)
        assertEquals(9L, fromIos.observedEpoch)
        assertEquals(author.fingerprint, fromIos.requesterFingerprint)
        assertTrue(fromIos.verify(author.signingKey))
        assertFalse(fromIos.verify(third.signingKey))
        assertNull(GroupStatePayload.decode(iosVector("keysync")))

        assertDigest("0214f116b135c3a4b8e119189e1f01f9af691f006b78beb156af3dc3e653f05b", keySync())
        assertNull(GroupKeySyncRequest.decode(state(plainGroup, founder)))
        keySync().let { valid ->
            for (length in 0 until valid.size) {
                assertNull(GroupKeySyncRequest.decode(valid.copyOf(length)))
            }
        }
    }

    private fun state(group: BitchatGroup, signer: TestPerson) =
        GroupStatePayload.makeSigned(group, key, signer.fingerprint, signer::sign)!!.encode()!!

    private fun keySync() = GroupKeySyncRequest.makeSigned(
        groupID, 7, 9, author.fingerprint, TIMESTAMP_MS, author::sign
    )!!.encode()

    private fun binding(person: TestPerson) =
        GroupCrypto.makeNostrBinding(person.signingKey, person.nostr, person::sign)!!

    private fun message(
        id: String = "android-message",
        binding: SignedNostrBinding? = binding(author)
    ) = GroupCrypto.sealMessage(
        content = "Hello from Android 👋",
        messageID = id,
        senderNickname = author.nickname,
        senderSigningKey = author.signingKey,
        senderNostrBinding = binding,
        timestampMs = TIMESTAMP_MS,
        groupID = groupID,
        epoch = 7,
        key = key,
        nonce = ByteArray(12) { it.toByte() },
        sign = author::sign
    )

    private fun open(payload: ByteArray) =
        GroupCrypto.openMessage(GroupMessageEnvelope.decode(payload)!!, key)

    /** What another holder of the group key could make out of [message]. */
    private fun reseal(
        change: (List<Pair<Int, ByteArray>>) -> List<Pair<Int, ByteArray>>
    ): ByteArray {
        val envelope = GroupMessageEnvelope.decode(message())!!
        val aad = groupID + GroupTlv.epochData(7)
        val inner = crypt(false, envelope.nonce, aad, envelope.ciphertext)
        val fields = GroupTlv.parse(inner)!!.map { it.type to it.value }
        val ciphertext = crypt(true, envelope.nonce, aad, GroupTlv.encode(change(fields)))
        return GroupMessageEnvelope(groupID, 7, envelope.nonce, ciphertext).encode()
    }

    private fun crypt(encrypt: Boolean, nonce: ByteArray, aad: ByteArray, input: ByteArray) =
        javax.crypto.Cipher.getInstance("ChaCha20-Poly1305").run {
            init(
                if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
                javax.crypto.spec.IvParameterSpec(nonce)
            )
            updateAAD(aad)
            doFinal(input)
        }

    private fun withoutField(payload: ByteArray, field: Int) = GroupTlv.encode(
        GroupTlv.parse(payload)!!.filterNot { it.type == field }.map { it.type to it.value }
    )

    private fun assertDigest(expected: String, payload: ByteArray) {
        assertEquals(expected, sha256(payload).hexEncodedString())
    }

    private companion object {
        const val TIMESTAMP_MS = 1_700_000_000_123L
    }
}
