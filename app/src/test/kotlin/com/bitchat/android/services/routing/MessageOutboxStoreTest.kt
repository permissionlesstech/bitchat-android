package com.bitchat.android.services.routing

import android.os.Build
import com.bitchat.android.conversations.ConversationStorageCipher
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.identity.ContactIdentityResolver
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
        // keep peer-b's "shared-id" and peer-c's "msg-keep", return ONLY recovered durable entries
        // (never echoing the caller's pre-I/O in-memory snapshot), and persist the merged set.
        locked = false
        val reconcile = reopened.saveAndReconcile(listOf(inMemoryNew))
        assertTrue(reconcile.saved)
        assertFalse(reopened.isLoadDeferred)
        assertEquals(
            listOf(durablePeerB, durableKeep),
            reconcile.recoveredDurableEntries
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

    @Test
    fun `peer cancellation tombstone while deferred drops durable peer entries without resurrecting or losing post-clear sends`() {
        val file = File(tempFolder.root, "outbox-cancel.sealed")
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

        val durablePeerA1 = PersistedOutboxEntry("peer-a", "old 1", "A", "msg-a1", 1_000L, 1, 1_000L)
        val durablePeerA2 = PersistedOutboxEntry("peer-a", "old 2", "A", "msg-a2", 1_100L, 0, 0L)
        val durablePeerB = PersistedOutboxEntry("peer-b", "keep B", "B", "msg-b1", 1_200L, 0, 0L)
        assertTrue(
            MessageOutboxStore(file, flakeyCipher)
                .save(listOf(durablePeerA1, durablePeerA2, durablePeerB))
        )

        // Reboot while Keystore is locked.
        locked = true
        val reopened = MessageOutboxStore(file, flakeyCipher)
        assertEquals(MessageOutboxStore.LoadResult.Unavailable, reopened.load())
        assertTrue(reopened.isLoadDeferred)

        // Cancel peer-a while deferred (e.g. /clear or delete or block), then enqueue a brand-new post-clear send.
        reopened.recordPeerCancellation(setOf("peer-a", "alias-a"))
        val postClearNew = PersistedOutboxEntry("peer-a", "new after clear", "A", "msg-a-new", 2_000L, 0, 0L)

        // Keystore unlocks: old durable peer-a entries are dropped, only surviving durable entries
        // are returned in recoveredDurableEntries, and disk persists both durable and post-clear new.
        locked = false
        val reconcile = reopened.saveAndReconcile(listOf(postClearNew))
        assertTrue(reconcile.saved)
        assertFalse(reopened.isLoadDeferred)
        assertEquals(listOf(durablePeerB), reconcile.recoveredDurableEntries)

        val verified = MessageOutboxStore(file, flakeyCipher).load()
        assertEquals(MessageOutboxStore.LoadResult.Data(listOf(durablePeerB, postClearNew)), verified)
    }

    @Test
    fun `round trips lastSentViaNostr flag and defaults legacy v1 entries to false`() {
        val file = File(tempFolder.root, "outbox-nostr-flag.sealed")
        val cipher = InMemoryConversationStorageCipher()
        val store = MessageOutboxStore(file, cipher)

        val entries = listOf(
            PersistedOutboxEntry(
                conversationID = "contact:aaaa",
                content = "over nostr",
                nickname = "peer-a",
                messageID = "msg-nostr",
                enqueuedAtMs = 5_000L,
                sendAttempts = 2,
                lastAttemptAtMs = 125_000L,
                lastSentViaNostr = true
            ),
            PersistedOutboxEntry(
                conversationID = "contact:bbbb",
                content = "over mesh",
                nickname = "peer-b",
                messageID = "msg-mesh",
                enqueuedAtMs = 6_000L,
                sendAttempts = 1,
                lastAttemptAtMs = 6_000L,
                lastSentViaNostr = false
            )
        )
        assertTrue(store.save(entries))
        assertEquals(MessageOutboxStore.LoadResult.Data(entries), MessageOutboxStore(file, cipher).load())

        // Legacy v1 JSON payload without lastSentViaNostr field decodes cleanly with false default.
        val legacyJson = """{"version":1,"entries":[{"conversationID":"peer-x","content":"hi","nickname":"x","messageID":"m1","enqueuedAtMs":100,"sendAttempts":1,"lastAttemptAtMs":100}]}"""
        file.writeBytes(
            cipher.encrypt(
                legacyJson.toByteArray(Charsets.UTF_8),
                MessageOutboxStore.AAD_LABEL.toByteArray(Charsets.UTF_8)
            )
        )
        val decoded = MessageOutboxStore(file, cipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(1, decoded.entries.size)
        assertFalse(decoded.entries.single().lastSentViaNostr)
    }

    @Test
    fun `deferred tombstones match contact conversation IDs and deterministic 16-hex peer IDs symmetrically`() {
        val file = File(tempFolder.root, "outbox-contact-scope.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        var locked = false
        val lockableCipher = object : ConversationStorageCipher {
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

        val keyA = ByteArray(32) { 0x41 }
        val keyB = ByteArray(32) { 0x42 }
        val contactA = ContactIdentityResolver.contactConversationIdForNoiseKey(keyA)
        val meshA = ContactIdentityResolver.peerIdForNoiseKey(keyA)
        val contactB = ContactIdentityResolver.contactConversationIdForNoiseKey(keyB)

        val durableContactA = PersistedOutboxEntry(contactA, "cancel via 16-hex", "A", "msg-a", 1_000L)
        val durableContactB = PersistedOutboxEntry(contactB, "keep B", "B", "msg-b", 1_100L)
        assertTrue(MessageOutboxStore(file, lockableCipher).save(listOf(durableContactA, durableContactB)))

        locked = true
        val reopened = MessageOutboxStore(file, lockableCipher)
        assertEquals(MessageOutboxStore.LoadResult.Unavailable, reopened.load())
        assertTrue(reopened.isLoadDeferred)

        // Cancel using only the deterministic 16-hex mesh peer ID while offline/deferred.
        reopened.recordPeerCancellation(setOf(meshA))

        locked = false
        val reconcile = reopened.saveAndReconcile(emptyList())
        assertTrue(reconcile.saved)
        assertFalse(reopened.isLoadDeferred)
        assertEquals(listOf(durableContactB), reconcile.recoveredDurableEntries)
    }

    @Test
    fun `recordAcknowledgment and recordPeerCancellation do not block on slow IO and apply mid-save tombstones`() {
        val file = File(tempFolder.root, "outbox-concurrent-tombstones.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        val locked = AtomicBoolean(false)
        val encryptCalls = AtomicInteger(0)
        val firstEncryptEntered = CountDownLatch(1)
        val releaseFirstEncrypt = CountDownLatch(1)
        val slowCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                if (encryptCalls.incrementAndGet() == 2) {
                    // Pause during the first saveAndReconcile encrypt pass while ioLock is held.
                    firstEncryptEntered.countDown()
                    assertTrue(releaseFirstEncrypt.await(5, TimeUnit.SECONDS))
                }
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }

        val durableCancel = PersistedOutboxEntry("peer-a", "old A", "A", "msg-a1", 1_000L)
        val durableAck = PersistedOutboxEntry("peer-b", "old B", "B", "msg-b1", 1_100L)
        val durableKeep = PersistedOutboxEntry("peer-c", "keep C", "C", "msg-c1", 1_200L)
        assertTrue(
            MessageOutboxStore(file, slowCipher).save(listOf(durableCancel, durableAck, durableKeep))
        )

        locked.set(true)
        val reopened = MessageOutboxStore(file, slowCipher)
        assertEquals(MessageOutboxStore.LoadResult.Unavailable, reopened.load())
        assertTrue(reopened.isLoadDeferred)

        locked.set(false)
        val inMemoryNew = PersistedOutboxEntry("peer-d", "new D", "D", "msg-d1", 2_000L)
        val reconcileResult = AtomicReference<MessageOutboxStore.SaveResult>()
        val worker = Thread {
            reconcileResult.set(reopened.saveAndReconcile(listOf(inMemoryNew)))
        }
        worker.start()

        assertTrue(
            "Expected saveAndReconcile to enter encrypt",
            firstEncryptEntered.await(5, TimeUnit.SECONDS)
        )

        // While ioLock is held inside encrypt/IO, both tombstone calls MUST return immediately!
        val tombstonesRecorded = CountDownLatch(1)
        val caller = Thread {
            reopened.recordPeerCancellation(setOf("peer-a"))
            reopened.recordAcknowledgment("msg-b1", setOf("peer-b"))
            tombstonesRecorded.countDown()
        }
        caller.start()
        assertTrue(
            "Tombstone recording must not block on Keystore/file I/O",
            tombstonesRecorded.await(2, TimeUnit.SECONDS)
        )

        releaseFirstEncrypt.countDown()
        worker.join(5_000L)
        assertFalse("Worker thread must finish cleanly", worker.isAlive)

        val result = requireNotNull(reconcileResult.get())
        assertTrue(result.saved)
        assertFalse(reopened.isLoadDeferred)
        assertEquals(listOf(durableKeep), result.recoveredDurableEntries)

        // Verify disk reflects the mid-save tombstones as well.
        val verified = MessageOutboxStore(file, backingCipher).load()
        assertEquals(MessageOutboxStore.LoadResult.Data(listOf(durableKeep, inMemoryNew)), verified)
    }

    @Test
    fun `saveAndReconcile returns empty recoveredDurableEntries when durable file is empty or absent`() {
        val file = File(tempFolder.root, "outbox-empty-reconcile.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        var locked = true
        val lockableCipher = object : ConversationStorageCipher {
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

        // Write valid ciphertext with a different key so after unlock decrypt fails closed to Empty.
        val otherCipher = InMemoryConversationStorageCipher()
        assertTrue(
            MessageOutboxStore(file, otherCipher)
                .save(listOf(PersistedOutboxEntry("peer-old", "old", "O", "m-old", 500L)))
        )

        val store = MessageOutboxStore(file, lockableCipher)
        assertEquals(MessageOutboxStore.LoadResult.Unavailable, store.load())
        assertTrue(store.isLoadDeferred)

        locked = false
        val inMemory = PersistedOutboxEntry("peer-live", "live", "L", "m-live", 2_000L)
        val result = store.saveAndReconcile(listOf(inMemory))
        assertTrue(result.saved)
        assertFalse(store.isLoadDeferred)
        assertTrue(
            "LoadResult.Empty must never echo caller's pre-I/O entries snapshot",
            result.recoveredDurableEntries.isEmpty()
        )
        assertEquals(
            MessageOutboxStore.LoadResult.Data(listOf(inMemory)),
            MessageOutboxStore(file, backingCipher).load()
        )
    }
}
