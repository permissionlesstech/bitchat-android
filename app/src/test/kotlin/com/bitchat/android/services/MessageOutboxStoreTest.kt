package com.bitchat.android.services

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class MessageOutboxStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `default file lives under noBackupFilesDir and not filesDir`() {
        val context = RuntimeEnvironment.getApplication()
        val defaultFile = MessageOutboxStore.defaultFile(context)

        assertTrue(
            "Outbox file must live under noBackupFilesDir",
            defaultFile.absolutePath.startsWith(context.noBackupFilesDir.absolutePath)
        )
        assertFalse(
            "Outbox file must not live under backed-up filesDir",
            defaultFile.absolutePath.startsWith(context.filesDir.absolutePath)
        )
        assertEquals("outbox.sealed", defaultFile.name)
        assertEquals("message_outbox", defaultFile.parentFile?.name)
    }

    @Test
    fun `round trips persisted entries with attempt metadata and domain-separated AAD`() {
        val file = File(tempFolder.root, "message_outbox/outbox.sealed")
        val cipher = InMemoryConversationStorageCipher()
        val store = MessageOutboxStore(file, cipher)

        assertEquals(MessageOutboxStore.LoadResult.Empty, store.load())

        val entries = listOf(
            PersistedOutboxEntry(
                conversationID = "contact:aaaa",
                content = "hello mesh",
                nickname = "peer-a",
                messageID = "msg-1",
                enqueuedAtMs = 10_000L,
                sendAttempts = 2,
                lastAttemptAtMs = 25_000L
            ),
            PersistedOutboxEntry(
                conversationID = "contact:bbbb",
                content = "second dm",
                nickname = "peer-b",
                messageID = "msg-2",
                enqueuedAtMs = 15_000L,
                sendAttempts = 0,
                lastAttemptAtMs = 0L
            )
        )
        assertTrue(store.save(entries))
        assertTrue(file.exists())
        assertFalse(File(file.path + ".tmp").exists())

        // Plaintext must never appear on disk.
        val rawOnDisk = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawOnDisk.contains("hello mesh"))
        assertFalse(rawOnDisk.contains("msg-1"))

        val reopened = MessageOutboxStore(file, cipher)
        assertEquals(MessageOutboxStore.LoadResult.Data(entries), reopened.load())

        // Opening with a different key fails closed to Empty (AEADBadTagException).
        val wrongKeyStore = MessageOutboxStore(file, InMemoryConversationStorageCipher())
        assertEquals(MessageOutboxStore.LoadResult.Empty, wrongKeyStore.load())
    }

    @Test
    fun `corrupt ciphertext or malformed JSON loads as Empty`() {
        val file = File(tempFolder.root, "outbox.sealed")
        val cipher = InMemoryConversationStorageCipher()

        // Truncated envelope -> IllegalArgumentException -> Empty
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(MessageOutboxStore.LoadResult.Empty, MessageOutboxStore(file, cipher).load())

        // Tampered ciphertext -> AEADBadTagException -> Empty
        val validStore = MessageOutboxStore(file, cipher)
        assertTrue(
            validStore.save(
                listOf(PersistedOutboxEntry("peer-a", "hi", "a", "m1", 100L))
            )
        )
        val tampered = file.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte() }
        file.writeBytes(tampered)
        assertEquals(MessageOutboxStore.LoadResult.Empty, MessageOutboxStore(file, cipher).load())

        // Validly encrypted garbage JSON -> Empty
        val corruptJson = cipher.encrypt(
            "{not valid json".toByteArray(Charsets.UTF_8),
            MessageOutboxStore.AAD_LABEL.toByteArray(Charsets.UTF_8)
        )
        file.writeBytes(corruptJson)
        assertEquals(MessageOutboxStore.LoadResult.Empty, MessageOutboxStore(file, cipher).load())
    }

    @Test
    fun `unavailable load defers writes and merges durable plus in-memory with peer-scoped tombstones`() {
        val file = File(tempFolder.root, "outbox.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        var locked = false
        val flakeyCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }

        // Seed durable file with colliding messageID across peerA and peerB plus a third entry.
        val durablePeerA = PersistedOutboxEntry("peer-a", "to A", "A", "shared-id", 1_000L, 1, 1_000L)
        val durablePeerB = PersistedOutboxEntry("peer-b", "to B", "B", "shared-id", 1_100L, 1, 1_100L)
        val durableKeep = PersistedOutboxEntry("peer-c", "to C", "C", "msg-keep", 1_200L, 0, 0L)
        assertTrue(MessageOutboxStore(file, flakeyCipher).save(listOf(durablePeerA, durablePeerB, durableKeep)))
        val durableBytesBeforeLock = file.readBytes()

        // Simulate reboot while Keystore is locked.
        locked = true
        val reopened = MessageOutboxStore(file, flakeyCipher)
        assertEquals(MessageOutboxStore.LoadResult.Unavailable, reopened.load())
        assertTrue(reopened.isLoadDeferred)

        // Attempt to save new in-memory message while still locked -> MUST fail and MUST NOT overwrite disk.
        val inMemoryNew = PersistedOutboxEntry("peer-d", "to D", "D", "msg-new", 2_000L, 0, 0L)
        assertFalse(reopened.save(listOf(inMemoryNew)))
        assertTrue(reopened.isLoadDeferred)
        assertTrue(
            "Durable file must remain untouched while load is deferred",
            durableBytesBeforeLock.contentEquals(file.readBytes())
        )

        // Acknowledge "shared-id" for peer-a ONLY while deferred.
        reopened.recordAcknowledgment("shared-id", setOf("peer-a", "alias-a"))

        // Keystore unlocks: saveAndReconcile must read durable, drop ONLY peer-a's "shared-id",
        // keep peer-b's "shared-id" and peer-c's "msg-keep", and merge in-memory "msg-new".
        locked = false
        val reconcile = reopened.saveAndReconcile(listOf(inMemoryNew))
        assertTrue(reconcile.saved)
        assertFalse(reopened.isLoadDeferred)
        assertEquals(
            listOf(durablePeerB, durableKeep, inMemoryNew),
            reconcile.mergedEntries
        )

        // Re-reading from disk confirms the merged set is durably persisted.
        val verified = MessageOutboxStore(file, flakeyCipher).load()
        assertEquals(
            MessageOutboxStore.LoadResult.Data(listOf(durablePeerB, durableKeep, inMemoryNew)),
            verified
        )
    }

    @Test
    fun `wipe succeeds even without prior load and removes both sealed and tmp files`() {
        val file = File(tempFolder.root, "outbox.sealed")
        val tmp = File(file.path + ".tmp")
        var destroyed = false
        val cipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                throw KeyStoreException("locked")

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                throw AEADBadTagException("corrupt")

            override fun destroyKey() {
                destroyed = true
            }
        }
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        tmp.writeBytes(byteArrayOf(5, 6, 7, 8))

        val store = MessageOutboxStore(file, cipher)
        assertTrue(store.wipe())
        assertTrue(destroyed)
        assertFalse(file.exists())
        assertFalse(tmp.exists())
    }

    @Test
    fun `wipe returns false when key destruction fails`() {
        val file = File(tempFolder.root, "outbox.sealed")
        file.writeBytes(byteArrayOf(1, 2, 3))
        val failingCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = plaintext
            override fun decrypt(envelope: ByteArray, associatedData: ByteArray) = envelope
            override fun destroyKey(): Unit = throw IOException("keystore busy")
        }

        val store = MessageOutboxStore(file, failingCipher)
        assertFalse(store.wipe())
        assertFalse(file.exists())
    }
}
