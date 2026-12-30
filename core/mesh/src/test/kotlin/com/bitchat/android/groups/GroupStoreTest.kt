package com.bitchat.android.groups

import com.bitchat.android.conversations.ConversationStorageCipher
import java.io.File
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val vault = MemoryVault()
    private val founder = TestPerson(1)
    private val member = TestPerson(2)

    @Test
    fun `everything about a group survives a reload`() {
        val store = open()
        val created = store.create(" Trip ", founder.member(withRoute = true))!!
        val id = created.group.peerID
        assertEquals("Trip", created.group.name)
        store.rotate(
            id,
            listOf(founder.member(withRoute = true), member.member()),
            listOf(founder.fingerprint, member.fingerprint),
            founder.fingerprint,
            invited = setOf(member.fingerprint)
        )
        store.recordVerifiedRoute(id, member.member(), member.nostr.publicKeyHex)
        store.update(id) { it.copy(isUnseen = true, isUnsolicited = true) }
        store.remove(GroupIds.peerID(ByteArray(16)), 5)

        val reloaded = open()
        assertEquals(store.record(id), reloaded.record(id))
        assertEquals(PendingState.INVITE, reloaded.record(id)!!.pending[member.fingerprint])
        assertEquals(5L, reloaded.departedEpoch(GroupIds.peerID(ByteArray(16))))
        assertEquals(setOf(id), reloaded.unseenGroupIDs.value)
        assertTrue(store.groupAddedAtMs.value.getValue(id) > 0)
        assertEquals(store.groupAddedAtMs.value, reloaded.groupAddedAtMs.value)
        assertEquals(store.groups.value, reloaded.groups.value)
    }

    @Test
    fun `rotation changes the key and drops what belonged to removed members`() {
        val store = open()
        val id = store.create("Trip", founder.member())!!.group.peerID
        val both = listOf(founder.member(), member.member())
        val joined = store.rotate(
            id, both, listOf(founder.fingerprint, member.fingerprint), founder.fingerprint
        )!!
        store.recordVerifiedRoute(id, member.member(), member.nostr.publicKeyHex)
        val alone = store.rotate(
            id, listOf(founder.member()), joined.group.adminFingerprints, founder.fingerprint
        )!!
        assertNotEquals(joined.key, alone.key)
        assertEquals(3L, alone.group.epoch)
        assertEquals(listOf(founder.fingerprint), alone.group.adminFingerprints)
        assertTrue(alone.pending.isEmpty())
        assertTrue(alone.verifiedRoutes.isEmpty())
    }

    @Test
    fun `at most 64 groups`() {
        val store = open()
        repeat(64) { assertNotNull(store.create("Group $it", founder.member())) }
        assertNull(store.create("One more", founder.member()))
    }

    @Test
    fun `damaged records are skipped without losing the others`() {
        val store = open()
        val first = store.create("First", founder.member())!!
        store.create("Second", founder.member())
        val damaged = String(vault.bytes!!).replace("\"Second\"", "\"\"")
        assertEquals(
            setOf(first.group.peerID),
            GroupStorageCoding.decodeGroups(damaged.toByteArray()).records.keys
        )
        listOf("", "[]", "{", "{\"groups\":[1]}").forEach {
            assertTrue(GroupStorageCoding.decodeGroups(it.toByteArray()).records.isEmpty())
            assertTrue(GroupStorageCoding.decodeOutbox(it.toByteArray()).isEmpty())
        }
    }

    @Test
    fun `an unavailable key store is retried instead of overwritten`() {
        val id = open().create("Trip", founder.member())!!.group.peerID
        vault.isAvailable = false
        val store = GroupStore(vault)
        assertFalse(store.load())
        assertFalse(store.isReady)
        assertNull(store.create("Other", founder.member()))
        vault.isAvailable = true
        assertNull(store.create("Other", founder.member()))
        assertTrue(store.load())
        assertNotNull(store.group(id))
    }

    @Test
    fun `the outbox stays within its limits and reports what it drops`() {
        val outbox = GroupOutbox(vault).also { it.load() }
        repeat(GroupOutbox.MAX_PER_GROUP) { assertTrue(outbox.add(queued("a", it)).isEmpty()) }
        assertEquals(listOf("a-0"), outbox.add(queued("a", 100)).map { it.messageID })
        "bcde".forEach { name -> repeat(100) { outbox.add(queued("$name", it)) } }
        assertEquals(GroupOutbox.MAX_TOTAL, outbox.messages.size)
        assertFalse(outbox.messages.any { it.conversationID == "a" })

        val dropped = (0 until 5).flatMap { outbox.add(queued("large", it, 1024 * 1024)) }
        assertTrue(dropped.any { it.conversationID == "large" })
        assertTrue(
            outbox.messages.sumOf { it.payload.bytes.size } <= GroupOutbox.MAX_TOTAL_BYTES
        )

        val reloaded = GroupOutbox(vault).also { it.load() }
        assertEquals(outbox.messages, reloaded.messages)
    }

    @Test
    fun `sealed files hide their content and are bound to their name`() {
        val cipher = TestCipher()
        val file = File(folder.root, "private/groups")
        val groups = SealedFileVault(file, cipher)
        assertEquals(GroupVault.Contents.Empty, groups.load())
        assertTrue(groups.save("Weekend Trip".toByteArray()))
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("Weekend"))
        assertArrayEquals(
            "Weekend Trip".toByteArray(), (groups.load() as GroupVault.Contents.Data).bytes
        )

        val copy = File(folder.root, "private/outbox")
        file.copyTo(copy)
        assertEquals(GroupVault.Contents.Empty, SealedFileVault(copy, cipher).load())

        cipher.isAvailable = false
        assertEquals(GroupVault.Contents.Unavailable, groups.load())
        assertFalse(groups.save("other".toByteArray()))
        cipher.isAvailable = true
        assertArrayEquals(
            "Weekend Trip".toByteArray(), (groups.load() as GroupVault.Contents.Data).bytes
        )
    }

    @Test
    fun `wiping destroys the key and the file`() {
        val cipher = TestCipher()
        val file = File(folder.root, "groups")
        val groups = SealedFileVault(file, cipher)
        groups.save(byteArrayOf(1))
        val sealed = file.readBytes()
        assertTrue(groups.wipe())
        assertFalse(file.exists())
        file.writeBytes(sealed)
        assertEquals(GroupVault.Contents.Empty, groups.load())
        // Usable again for the next identity.
        assertTrue(groups.save(byteArrayOf(2)))
    }

    private fun open() = GroupStore(vault).also { assertTrue(it.load()) }

    private fun queued(group: String, number: Int, size: Int = 10) = OutboxMessage(
        group, "$group-$number", 1, SealedPayload(ByteArray(size)), mapOf(member.fingerprint to 0),
        sentOverMesh = false, confirmedByRelay = false, createdAtMs = number.toLong()
    )

    @Test
    fun `replaced keys and the wish to be found survive a reload`() {
        val store = open()
        val first = store.create("Trip", founder.member())!!
        val id = first.group.peerID
        store.update(id) { it.copy(isFindable = true) }
        repeat(RetiredGroupKey.MAX_COUNT + 1) {
            store.rotate(id, listOf(founder.member()), listOf(founder.fingerprint), founder.fingerprint)
        }

        val record = open().record(id)!!
        assertEquals(store.record(id), record)
        assertTrue(record.isFindable)
        assertEquals(RetiredGroupKey.MAX_COUNT, record.retiredKeys.size)
        assertEquals(record.group.epoch - 1, record.retiredKeys.first().epoch)
        assertFalse("the oldest key is gone", record.retiredKeys.any { it.key == first.key })
        assertEquals(setOf(id), open().findableGroupIDs.value)
    }

    @Test
    fun `a replaced key is dropped after a week`() {
        val record = open().create("Trip", founder.member())!!
        val group = record.group
        val second = record.withKey(group.copy(epoch = 2), GroupKey(ByteArray(32) { 2 }), 0)
        val third = second.withKey(group.copy(epoch = 3), GroupKey(ByteArray(32) { 3 }), RetiredGroupKey.MAX_AGE_MS + 1)
        assertEquals(listOf(2L), third.retiredKeys.map { it.epoch })
        // The same key again, as when only the name changes, retires nothing.
        assertEquals(third.retiredKeys, third.withKey(third.group, third.key, 0).retiredKeys)
    }
}

/** AES-GCM with a key in memory, with the same failure modes as the Android Keystore. */
private class TestCipher : ConversationStorageCipher {
    private var key = newKey()
    var isAvailable = true

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        if (!isAvailable) throw KeyStoreException()
        return cipher(javax.crypto.Cipher.ENCRYPT_MODE, associatedData).doFinal(plaintext)
    }

    @Throws(AEADBadTagException::class)
    override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
        if (!isAvailable) throw KeyStoreException()
        return cipher(javax.crypto.Cipher.DECRYPT_MODE, associatedData).doFinal(envelope)
    }

    override fun destroyKey() {
        key = newKey()
    }

    private fun cipher(mode: Int, associatedData: ByteArray) =
        javax.crypto.Cipher.getInstance("ChaCha20-Poly1305").apply {
            init(mode, key, javax.crypto.spec.IvParameterSpec(ByteArray(12)))
            updateAAD(associatedData)
        }

    private fun newKey() = javax.crypto.spec.SecretKeySpec(
        ByteArray(32).also(java.security.SecureRandom()::nextBytes), "ChaCha20"
    )
}
