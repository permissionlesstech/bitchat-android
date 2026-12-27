package com.bitchat.android.groups

import com.bitchat.android.services.ConversationStorageCipher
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
    fun `legacy departed entries and active unsolicited groups stay protected on upgrade`() {
        val network = TestNetwork()
        val victim = network.phone(10)
        val legacyFounder = TestPerson(11)
        val churnFounder = TestPerson(12)
        val legacyDepartedId = GroupIds.peerID(ByteArray(16) { 0x11 })
        val key = GroupKey(ByteArray(32) { 0x01 })
        val legacyGroup = BitchatGroup(
            ByteArray(16) { 0x35 }, "Legacy", 1,
            listOf(legacyFounder.member(), victim.person.member()), legacyFounder.fingerprint
        )
        fun deliver(group: BitchatGroup, kind: PendingState) {
            val payload = GroupStatePayload.makeSigned(
                group, key.bytes, legacyFounder.fingerprint, legacyFounder::sign
            )!!.encode()!!
            victim.coordinator.onState(GroupStateSender(legacyFounder.fingerprint), kind, payload)
        }

        // Persist a fresh unsolicited invite and confirm explicit false serialization.
        deliver(legacyGroup, PendingState.INVITE)
        val encoded = String(victim.groupVault.bytes!!)
        assertTrue(encoded.contains(""""wasProtectedAtJoin":false"""))
        victim.restart()
        assertFalse(victim.store.record(legacyGroup.peerID)!!.wasProtectedAtJoin)

        // Rewrite as a legacy vault with no wasProtectedAtJoin field and a legacy departed entry.
        val legacyJson = encoded
            .replace(""","wasProtectedAtJoin":false""", "")
            .replace(""""departed":{}""", """"departed":{"$legacyDepartedId":5}""")
        assertFalse(legacyJson.contains("wasProtectedAtJoin"))
        victim.groupVault.bytes = legacyJson.toByteArray()
        victim.restart()

        assertEquals(5L, victim.store.departedEpoch(legacyDepartedId))
        val upgraded = requireNotNull(victim.store.record(legacyGroup.peerID))
        assertTrue(upgraded.isUnsolicited)
        assertTrue(upgraded.wasProtectedAtJoin)

        // Remote removal enters protected history and survives 129 unsolicited churn cycles.
        val removed = legacyGroup.copy(epoch = 2, members = listOf(legacyFounder.member()))
        deliver(removed, PendingState.KEY_UPDATE)
        assertNull(victim.store.group(legacyGroup.peerID))
        repeat(GroupStore.MAX_DEPARTED + 1) { idx ->
            val churn = BitchatGroup(
                ByteArray(16).also { it[0] = 0x55; it[1] = (idx shr 8).toByte(); it[2] = idx.toByte() },
                "Churn $idx", 1, listOf(churnFounder.member(), victim.person.member()),
                churnFounder.fingerprint
            )
            assertNotNull(victim.store.accept(churn, key))
            assertTrue(victim.store.remove(churn.peerID, 2, isRemoteRemoval = true))
        }
        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertEquals(2L, snapshot.departedEpochs[legacyGroup.peerID])
        assertFalse(legacyGroup.peerID in snapshot.unsolicitedDepartedEpochs)

        // Stale pre-departure states remain blocked.
        deliver(legacyGroup, PendingState.INVITE)
        deliver(legacyGroup, PendingState.KEY_UPDATE)
        deliver(legacyGroup.copy(epoch = 2), PendingState.INVITE)
        assertNull(victim.store.group(legacyGroup.peerID))

        // A newly persisted unsolicited group still decodes with wasProtectedAtJoin = false.
        val fresh = BitchatGroup(
            ByteArray(16) { 0x36 }, "Fresh", 1,
            listOf(churnFounder.member(), victim.person.member()), churnFounder.fingerprint
        )
        assertNotNull(victim.store.accept(fresh, key))
        assertTrue(String(victim.groupVault.bytes!!).contains(""""wasProtectedAtJoin":false"""))
        victim.restart()
        assertFalse(victim.store.record(fresh.peerID)!!.wasProtectedAtJoin)
    }

    @Test
    fun `rejoining frees a protected history slot at full 128 capacity across leave restart and removal`() {
        val store = open()
        val key = GroupKey(ByteArray(32) { 0x05 })
        fun testGroup(index: Int, epoch: Long) = BitchatGroup(
            ByteArray(16).also { it[0] = (index shr 8).toByte(); it[1] = index.toByte() },
            "G$index", epoch, listOf(founder.member(), member.member()), founder.fingerprint
        )

        repeat(GroupStore.MAX_DEPARTED) { idx ->
            val g = testGroup(idx, 1)
            assertNotNull(store.accept(g, key))
            assertTrue(store.remove(g.peerID, 1, isRemoteRemoval = false))
        }
        val first = testGroup(0, 1).peerID
        val second = testGroup(1, 1).peerID
        val extra = testGroup(GroupStore.MAX_DEPARTED, 1)

        assertNotNull(store.accept(testGroup(0, 2), key))
        assertTrue(store.record(first)!!.wasProtectedAtJoin)
        var snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertEquals(GroupStore.MAX_DEPARTED - 1, snapshot.departedEpochs.size)
        assertFalse(first in snapshot.departedEpochs)

        assertNotNull(store.accept(extra, key))
        assertTrue(store.remove(extra.peerID, 1, isRemoteRemoval = false))
        snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertEquals(GroupStore.MAX_DEPARTED, snapshot.departedEpochs.size)
        assertTrue(second in snapshot.departedEpochs)

        val reloaded = open()
        assertTrue(reloaded.record(first)!!.wasProtectedAtJoin)
        assertTrue(reloaded.remove(first, 3, isRemoteRemoval = true))
        snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertEquals(GroupStore.MAX_DEPARTED, snapshot.departedEpochs.size)
        assertEquals(3L, snapshot.departedEpochs[first])
        assertFalse(first in snapshot.unsolicitedDepartedEpochs)
        assertFalse(second in snapshot.departedEpochs)
        assertEquals(1L, snapshot.departedEpochs[extra.peerID])
    }

    @Test
    fun `departure classification and promotion persist across reload`() {
        val store = open()
        val key = GroupKey(ByteArray(32) { 0x06 })
        val group = BitchatGroup(
            ByteArray(16) { 0x77 }, "Unsol", 1,
            listOf(founder.member(), member.member()), founder.fingerprint
        )

        assertNotNull(store.accept(group, key))
        assertTrue(String(vault.bytes!!).contains(""""wasProtectedAtJoin":false"""))
        assertTrue(store.remove(group.peerID, 2, isRemoteRemoval = true))
        assertNotNull(store.accept(group.copy(epoch = 3), key))
        assertFalse(open().record(group.peerID)!!.wasProtectedAtJoin)
        assertTrue(store.remove(group.peerID, 4, isRemoteRemoval = true))
        var snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertFalse(group.peerID in snapshot.departedEpochs)
        assertEquals(4L, snapshot.unsolicitedDepartedEpochs[group.peerID])

        // Explicit promotion with a lower throughEpoch preserves the higher unsolicited epoch.
        assertTrue(store.remove(group.peerID, 2, isRemoteRemoval = false))
        snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertEquals(4L, snapshot.departedEpochs[group.peerID])
        assertFalse(group.peerID in snapshot.unsolicitedDepartedEpochs)

        assertNotNull(store.accept(group.copy(epoch = 5), key))
        assertTrue(String(vault.bytes!!).contains("\"wasProtectedAtJoin\":true"))
        assertTrue(open().record(group.peerID)!!.wasProtectedAtJoin)
        assertTrue(GroupStorageCoding.decodeGroups(vault.bytes!!).departedEpochs.isEmpty())
    }

    @Test
    fun `failed vault writes preserve previous records and departure histories`() {
        val store = open()
        val key = GroupKey(ByteArray(32) { 0x07 })
        fun g(b: Int, name: String, epoch: Long) = BitchatGroup(
            ByteArray(16) { b.toByte() }, name, epoch,
            listOf(founder.member(), member.member()), founder.fingerprint
        )
        val active = g(0x81, "Active", 1)
        val protectedGroup = g(0x82, "Protected", 2)
        val unsolicitedGroup = g(0x83, "Unsolicited", 2)
        assertNotNull(store.accept(active, key))
        assertNotNull(store.accept(protectedGroup, key))
        assertTrue(store.remove(protectedGroup.peerID, 2, isRemoteRemoval = false))
        assertNotNull(store.accept(unsolicitedGroup, key))
        assertTrue(store.remove(unsolicitedGroup.peerID, 2, isRemoteRemoval = true))
        val before = GroupStorageCoding.decodeGroups(vault.bytes!!)

        vault.failsWrites = true
        assertNull(store.accept(protectedGroup.copy(epoch = 3), key))
        assertFalse(store.remove(active.peerID, 1, isRemoteRemoval = false))
        assertFalse(store.remove(active.peerID, 2, isRemoteRemoval = true))
        assertFalse(store.remove(unsolicitedGroup.peerID, 3, isRemoteRemoval = false))

        assertEquals(active, store.group(active.peerID))
        assertEquals(2L, store.departedEpoch(protectedGroup.peerID))
        assertEquals(2L, store.departedEpoch(unsolicitedGroup.peerID))
        assertEquals(before, GroupStorageCoding.decodeGroups(vault.bytes!!))
        vault.failsWrites = false
        assertEquals(active, open().group(active.peerID))
    }

    @Test
    fun `wipe and removal clear pending protection without leaking into later membership`() {
        val store = open()
        val key = GroupKey(ByteArray(32) { 0x08 })
        val group = BitchatGroup(
            ByteArray(16) { 0x79 }, "Pending", 1,
            listOf(founder.member(), member.member()), founder.fingerprint
        )

        // Wipe clears pending protection before the same group is joined again.
        assertNotNull(store.accept(group, key))
        store.markPendingProtection(group.peerID)
        assertTrue(store.wipe())
        assertNotNull(store.accept(group, key))
        assertTrue(store.remove(group.peerID, 2, isRemoteRemoval = true))
        var snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertFalse(group.peerID in snapshot.departedEpochs)
        assertEquals(2L, snapshot.unsolicitedDepartedEpochs[group.peerID])

        // Removal clears pending protection so a later membership after protected eviction stays evictable.
        assertNotNull(store.accept(group.copy(epoch = 3), key))
        store.markPendingProtection(group.peerID)
        assertTrue(store.remove(group.peerID, 4, isRemoteRemoval = true))
        snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertEquals(4L, snapshot.departedEpochs[group.peerID])

        repeat(GroupStore.MAX_DEPARTED) { idx ->
            val other = BitchatGroup(
                ByteArray(16).also { it[0] = 0x66; it[1] = (idx shr 8).toByte(); it[2] = idx.toByte() },
                "Other $idx", 1, listOf(founder.member(), member.member()), founder.fingerprint
            )
            assertNotNull(store.accept(other, key))
            assertTrue(store.remove(other.peerID, 1, isRemoteRemoval = false))
        }
        assertNull(store.departedEpoch(group.peerID))

        assertNotNull(store.accept(group.copy(epoch = 5), key))
        assertFalse(store.record(group.peerID)!!.wasProtectedAtJoin)
        assertTrue(store.remove(group.peerID, 6, isRemoteRemoval = true))
        snapshot = GroupStorageCoding.decodeGroups(vault.bytes!!)
        assertFalse(group.peerID in snapshot.departedEpochs)
        assertEquals(6L, snapshot.unsolicitedDepartedEpochs[group.peerID])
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
