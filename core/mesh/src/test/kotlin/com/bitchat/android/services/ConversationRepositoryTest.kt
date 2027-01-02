package com.bitchat.android.services

import java.io.File
import com.bitchat.android.model.BitchatMessageType
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.GeohashConversationRegistry
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class ConversationRepositoryTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var repository: ConversationRepository
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "conversation-repository-test-${UUID.randomUUID()}.db"
    }

    @After
    fun tearDown() {
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        GeohashConversationRegistry.resetForTesting()
        context.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE).edit().clear().commit()
        ContactDirectory.initialize(context) { null }
        if (::repository.isInitialized) repository.closeForTest()
        dispatcher.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun `reload restores persisted history after initial process restore`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        val message = BitchatMessage(
            id = "persisted-message",
            sender = "alice",
            content = "survives restart",
            timestamp = Date(100L),
            isPrivate = true
        )
        repository.upsertMessage(
            conversationID = "peer-alice",
            aliases = setOf("peer-alice"),
            displayName = "alice",
            message = message,
            isRead = true
        )
        runBlocking { repository.awaitPendingWrites() }

        val initialSnapshot = AtomicReference<PersistedConversationSnapshot>()
        repository.initialize(initialSnapshot::set)
        runBlocking { repository.awaitPendingWrites() }
        assertEquals(
            listOf(message),
            initialSnapshot.get().chats.getValue("peer-alice")
        )

        val reloadedSnapshot = AtomicReference<PersistedConversationSnapshot>()
        repository.reload(reloadedSnapshot::set)
        runBlocking { repository.awaitPendingWrites() }
        assertEquals(
            listOf(message),
            reloadedSnapshot.get().chats.getValue("peer-alice")
        )
    }

    @Test
    fun `photos, videos and files are read without the rest of the conversation`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        fun store(conversationID: String, id: String, type: BitchatMessageType) = repository.upsertMessage(
            conversationID = conversationID,
            aliases = setOf(conversationID),
            displayName = conversationID,
            message = BitchatMessage(
                id = id,
                sender = "alice",
                content = "/media/$id",
                type = type,
                timestamp = Date(100L),
                isPrivate = true
            ),
            isRead = true
        )
        store("peer-alice", "photo", BitchatMessageType.Image)
        store("peer-alice", "text", BitchatMessageType.Message)
        store("peer-alice", "voice", BitchatMessageType.Audio)
        store("peer-alice", "video", BitchatMessageType.Video)
        store("peer-alice", "file", BitchatMessageType.File)
        store("peer-bob", "other photo", BitchatMessageType.Image)

        val media = runBlocking { repository.loadPhotosAndFiles("PEER-alice") }

        assertEquals(listOf("photo", "video", "file"), media.map { it.id })
        assertEquals("/media/photo", media.first().content)
    }

    @Test
    fun `panic clear drains queued writes and leaves database empty`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        repository.upsertMessage(
            conversationID = "peer-alice",
            aliases = setOf("peer-alice"),
            displayName = "alice",
            message = BitchatMessage(
                id = "queued-before-panic",
                sender = "alice",
                content = "must be erased",
                timestamp = Date(100L),
                isPrivate = true
            ),
            isRead = true
        )

        assertTrue(runBlocking { repository.clearAllAndWait() })

        val snapshot = AtomicReference<PersistedConversationSnapshot>()
        repository.reload(snapshot::set)
        runBlocking { repository.awaitPendingWrites() }
        assertTrue(snapshot.get().chats.isEmpty())
        assertTrue(snapshot.get().deletedMessageIDs.isEmpty())
    }

    @Test
    fun `sends interrupted by the end of the process are failed on the next start`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        val sending = BitchatMessage(
            id = "uploading",
            sender = "me",
            content = "/images/photo.jpg",
            timestamp = Date(100L),
            isPrivate = true,
            deliveryStatus = DeliveryStatus.PartiallyDelivered(40, 100)
        )
        val sent = sending.copy(id = "sent", deliveryStatus = DeliveryStatus.Sent)
        listOf(sending, sent).forEach {
            repository.upsertMessage("peer-alice", setOf("peer-alice"), "alice", it, isRead = true)
        }

        val snapshot = AtomicReference<PersistedConversationSnapshot>()
        repository.initialize(snapshot::set)
        runBlocking { repository.awaitPendingWrites() }

        val stored = runBlocking { repository.loadConversationAndWait("peer-alice") }!!
            .chats.values.flatten().associateBy { it.id }
        assertTrue(stored.getValue("uploading").deliveryStatus is DeliveryStatus.Failed)
        assertEquals(DeliveryStatus.Sent, stored.getValue("sent").deliveryStatus)
    }

    @Test
    fun `replaced content survives a restart`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        val message = BitchatMessage(
            id = "photo",
            sender = "alice",
            content = "[bitchat-media:v1:reference]",
            timestamp = Date(100L),
            isPrivate = true,
            // Must outlive the reference, or reactions lose the message.
            wireMessageID = "photo"
        )
        repository.upsertMessage("peer-alice", setOf("peer-alice"), "alice", message, isRead = true)

        assertTrue(runBlocking { repository.replaceMessageContentAndWait(message, "/photo.jpg") })
        assertFalse(runBlocking { repository.replaceMessageContentAndWait(message.copy(id = "missing"), "/x.jpg") })

        val stored = runBlocking { repository.loadConversationAndWait("peer-alice") }!!
        assertEquals(listOf(message.copy(content = "/photo.jpg")), stored.chats.values.flatten())
    }

    @Test
    fun `cold start addPrivateMessage rejects an older stored message ID before updating memory`() {
        repository = ConversationRepository(
            context = context,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        val older = BitchatMessage(
            id = "older-victim-msg",
            sender = "alice",
            content = "older message",
            timestamp = Date(100L),
            isPrivate = true
        )
        val latest = older.copy(id = "latest-victim-msg", content = "latest message", timestamp = Date(200L))
        repository.upsertMessage("group_victim", setOf("group_victim"), "Team", older, isRead = true)
        repository.upsertMessage("group_victim", setOf("group_victim"), "Team", latest, isRead = true)
        runBlocking { repository.awaitPendingWrites() }

        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(repository)
        try {
            repository.reload(AppStateStore::restorePrivateConversations)
            runBlocking { repository.awaitPendingWrites() }

            val admitted = AppStateStore.addPrivateMessage(
                "group_attacker",
                older.copy(sender = "mallory", content = "colliding")
            )
            assertFalse(admitted)
            assertFalse("group_attacker" in AppStateStore.privateMessages.value)
            assertFalse("group_attacker" in AppStateStore.unreadPrivateMessageIDs.value)
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
            AppStateStore.clear()
        }
    }

    @Test
    fun `an undone deletion keeps its photos and a finished one removes them`() {
        val cipher = InMemoryConversationStorageCipher()
        repository = openRepository(cipher)
        val photo = storedPhoto()
        val message = photoMessage("photo", photo)
        store(message)

        val undone = deleteKeepingMedia()
        assertTrue(photo.exists())
        assertTrue(runBlocking {
            repository.restoreConversationAndWait(
                "peer-alice", setOf("peer-alice"), "alice", listOf(message), setOf(message.id)
            )
        })
        repository.deletePendingMedia(undone)
        runBlocking { repository.awaitPendingWrites() }
        assertTrue("used again after the undo", photo.exists())

        repository.deletePendingMedia(deleteKeepingMedia())
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(photo.exists())
    }

    @Test
    fun `photos of a deleted chat go on the next start if the app ended before the undo did`() {
        val cipher = InMemoryConversationStorageCipher()
        repository = openRepository(cipher)
        val photo = storedPhoto()
        store(photoMessage("photo", photo))
        deleteKeepingMedia()
        repository.closeForTest()

        repository = openRepository(cipher)
        repository.initialize {}
        runBlocking { repository.awaitPendingWrites() }

        assertFalse(photo.exists())
    }

    @Test
    fun `a photo shared with another chat outlives both of its deletions until the undo ends`() {
        repository = openRepository(InMemoryConversationStorageCipher())
        val photo = storedPhoto()
        store(photoMessage("photo-alice", photo))
        store(photoMessage("photo-bob", photo), conversationID = "peer-bob")

        repository.deletePendingMedia(deleteKeepingMedia())
        runBlocking { repository.awaitPendingWrites() }
        assertTrue("still in the other chat", photo.exists())

        val bob = deleteKeepingMedia("peer-bob")
        store(photoMessage("photo-carol", photo), conversationID = "peer-carol")
        repository.deleteConversation("peer-carol", setOf("peer-carol"))
        runBlocking { repository.awaitPendingWrites() }
        assertTrue("an undo may still need it", photo.exists())

        repository.deletePendingMedia(bob)
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(photo.exists())
    }

    @Test
    fun `ending one deletion leaves the files of another that can still be undone`() {
        repository = openRepository(InMemoryConversationStorageCipher())
        val alicePhoto = storedPhoto()
        val bobPhoto = storedPhoto()
        val sharedPhoto = storedPhoto()
        store(photoMessage("photo-alice", alicePhoto))
        store(photoMessage("shared-alice", sharedPhoto))
        store(photoMessage("photo-bob", bobPhoto), conversationID = "peer-bob")
        store(photoMessage("shared-bob", sharedPhoto), conversationID = "peer-bob")

        val alice = deleteKeepingMedia()
        val bob = deleteKeepingMedia("peer-bob")
        repository.deletePendingMedia(alice)
        runBlocking { repository.awaitPendingWrites() }

        assertFalse(alicePhoto.exists())
        assertTrue("bob's chat can still come back", bobPhoto.exists())
        assertTrue("bob's chat can still come back", sharedPhoto.exists())

        repository.deletePendingMedia(bob)
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(bobPhoto.exists())
        assertFalse(sharedPhoto.exists())
    }

    @Test
    fun `preference-only legacy geohash retains mapping on upgrade, retires notification immediately, then prunes on next start`() {
        val cipher = InMemoryConversationStorageCipher()
        val prefPubkey = "11".repeat(32)
        val prefAlias = "nostr_${prefPubkey.take(16)}"
        val stalePubkey = "22".repeat(32)
        val staleAlias = "nostr_${stalePubkey.take(16)}"
        val accountPubkey = "33".repeat(32)
        val accountAlias = "nostr_${accountPubkey.take(16)}"
        val sqlitePubkey = "44".repeat(32)
        val sqliteAlias = "nostr_${sqlitePubkey.take(16)}"
        val sqliteCanonical = requireNotNull(ContactIdentityResolver.geohashDmConversationId("u4pruy", sqlitePubkey))

        repository = openRepository(cipher)
        store(privateMessage("legacy-sqlite-msg", "hello"), conversationID = sqliteAlias)
        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.set(prefAlias, "u4pruy", prefPubkey)
        GeohashConversationRegistry.set(staleAlias, "zzzzzz", stalePubkey)
        GeohashConversationRegistry.set(accountAlias, "u4pruy", accountPubkey)
        GeohashConversationRegistry.set(sqliteAlias, "u4pruy", sqlitePubkey)

        val retiredLaunch1 = coldStart(cipher, accountOwned = { it == accountAlias }) { setOf(prefAlias, accountAlias) }

        assertEquals("u4pruy", GeohashConversationRegistry.get(prefAlias))
        assertEquals(prefPubkey, GeohashConversationRegistry.pubkey(prefAlias))
        assertEquals("u4pruy", GeohashConversationRegistry.get(sqliteAlias))
        assertNull(GeohashConversationRegistry.get(staleAlias))
        assertNull(GeohashConversationRegistry.get(accountAlias))
        assertEquals(setOf(prefAlias, staleAlias, sqliteAlias), retiredLaunch1.toSet())
        assertEquals(3, retiredLaunch1.size)
        assertTrue(sqliteCanonical in AppStateStore.privateMessages.value)

        // Simulate next cold start after preference migration has persisted canonical IDs.
        val retiredLaunch2 = coldStart(cipher, accountOwned = { it == accountAlias }, verifyBeforeInit = {
            assertEquals("u4pruy", GeohashConversationRegistry.get(prefAlias))
        }) { emptySet() }

        assertEquals(listOf(prefAlias), retiredLaunch2)
        assertNull(GeohashConversationRegistry.get(prefAlias))
        assertNull(GeohashConversationRegistry.pubkey(prefAlias))
        assertEquals("u4pruy", GeohashConversationRegistry.get(sqliteAlias))
    }

    @Test
    fun `SQLite-rekeyed preference alias retires once and canonical history extends retention after immediate retirement`() {
        val cipher = InMemoryConversationStorageCipher()
        val bothPubkey = "55".repeat(32)
        val bothAlias = "nostr_${bothPubkey.take(16)}"
        val prefThenMsgPubkey = "66".repeat(32)
        val prefThenMsgAlias = "nostr_${prefThenMsgPubkey.take(16)}"
        val prefThenMsgCanonical =
            requireNotNull(ContactIdentityResolver.geohashDmConversationId("u4pruy", prefThenMsgPubkey))

        repository = openRepository(cipher)
        store(privateMessage("both-msg", "hi"), conversationID = bothAlias)
        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.set(bothAlias, "u4pruy", bothPubkey)
        GeohashConversationRegistry.set(prefThenMsgAlias, "u4pruy", prefThenMsgPubkey)

        val retiredLaunch1 = coldStart(cipher) { setOf(bothAlias.uppercase(), prefThenMsgAlias) }
        assertEquals(listOf(bothAlias, prefThenMsgAlias), retiredLaunch1)

        // A canonical SQLite message arrives during launch 1 before the next cold start.
        store(privateMessage("canonical-msg-1", "follow-up", 200L), conversationID = prefThenMsgCanonical)
        val retiredLaunch2 = coldStart(cipher) { emptySet() }

        assertTrue(retiredLaunch2.isEmpty())
        assertEquals("u4pruy", GeohashConversationRegistry.get(prefThenMsgAlias))
        assertEquals("u4pruy", GeohashConversationRegistry.get(bothAlias))
    }

    @Test
    fun `preference load failure preserves legacy mappings while still restoring SQLite history`() {
        val cipher = InMemoryConversationStorageCipher()
        val prefPubkey = "77".repeat(32)
        val prefAlias = "nostr_${prefPubkey.take(16)}"
        val sqlitePubkey = "88".repeat(32)
        val sqliteAlias = "nostr_${sqlitePubkey.take(16)}"
        val sqliteCanonical =
            requireNotNull(ContactIdentityResolver.geohashDmConversationId("u4pruy", sqlitePubkey))

        repository = openRepository(cipher)
        store(privateMessage("sql-msg", "stored"), conversationID = sqliteAlias)
        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.set(prefAlias, "u4pruy", prefPubkey)
        GeohashConversationRegistry.set(sqliteAlias, "u4pruy", sqlitePubkey)

        listOf<() -> Set<String>?>(
            { null },
            { throw SecurityException("keystore locked") }
        ).forEach { provider ->
            val retired = coldStart(cipher, legacyAliases = provider)
            assertEquals("u4pruy", GeohashConversationRegistry.get(prefAlias))
            assertFalse(prefAlias in retired)
            assertTrue(sqliteCanonical in AppStateStore.privateMessages.value)
        }

        // When interop ownership failed to load, SQLite also skips legacy re-keying and alias retirement.
        val unmigratedPubkey = "aa".repeat(32)
        val unmigratedAlias = "nostr_${unmigratedPubkey.take(16)}"
        val contactID = "contact_${"bb".repeat(32)}"
        val contactShortAlias = "nostr_${"cc".repeat(8)}"
        repository = openRepository(cipher)
        store(privateMessage("unmigrated-msg", "hold"), conversationID = unmigratedAlias)
        runBlocking {
            assertTrue(
                repository.upsertMessage(
                    contactID, setOf(contactID, contactShortAlias), null,
                    privateMessage("contact-msg", "keep alias"), isRead = true
                ).await()
            )
        }
        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.set(unmigratedAlias, "u4pruy", unmigratedPubkey)

        val retiredWhenOwnershipFailed = coldStart(
            cipher = cipher,
            verifyBeforeInit = { GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { false } },
            legacyAliases = { null }
        )
        assertTrue(retiredWhenOwnershipFailed.isEmpty())
        assertTrue(unmigratedAlias in AppStateStore.privateMessages.value)
        assertTrue(contactID in AppStateStore.privateMessages.value)
        assertEquals(
            setOf(contactID),
            runBlocking { repository.loadConversationAndWait(contactShortAlias) }?.chats?.keys
        )
        GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { true }
        assertEquals("u4pruy", GeohashConversationRegistry.get(unmigratedAlias))
        // Mid-process recovery followed by reload re-keys deferred SQLite history and fires shortcut retirement.
        val retiredOnReload = mutableListOf<String>()
        repository.reload(onLegacyGeohashRekeyed = retiredOnReload::add, onLoaded = AppStateStore::restorePrivateConversations)
        runBlocking { repository.awaitPendingWrites() }
        assertEquals(listOf(unmigratedAlias), retiredOnReload)
    }

    @Test
    fun `panic suspension skips preference callback, retainStored, and notification retirement`() {
        val cipher = InMemoryConversationStorageCipher()
        val prefPubkey = "99".repeat(32)
        val prefAlias = "nostr_${prefPubkey.take(16)}"

        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.set(prefAlias, "u4pruy", prefPubkey)

        var preferenceCallbackCalled = false
        val retired = coldStart(
            cipher = cipher,
            verifyBeforeInit = { runBlocking { AppStateStore.panicClearPrivateConversations() } },
            legacyAliases = {
                preferenceCallbackCalled = true
                setOf(prefAlias)
            }
        )

        assertFalse(preferenceCallbackCalled)
        assertTrue(retired.isEmpty())
        assertEquals("u4pruy", GeohashConversationRegistry.get(prefAlias))
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
    }

    private fun privateMessage(id: String, content: String, timestampMs: Long = 100L) = BitchatMessage(
        id = id,
        sender = "peer",
        content = content,
        timestamp = Date(timestampMs),
        isPrivate = true
    )

    private fun coldStart(
        cipher: ConversationStorageCipher,
        accountOwned: (String) -> Boolean = { false },
        verifyBeforeInit: () -> Unit = {},
        legacyAliases: () -> Set<String>?
    ): List<String> {
        if (::repository.isInitialized) repository.closeForTest()
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.clear()
        GeohashConversationRegistry.resetForTesting()
        GeohashConversationRegistry.initialize(context)
        GeohashConversationRegistry.isAccountOwnedLegacyAliasProvider = accountOwned
        verifyBeforeInit()
        val retired = mutableListOf<String>()
        repository = openRepository(cipher)
        AppStateStore.initializeConversationPersistence(
            repository = repository,
            legacyGeohashPreferenceAliases = legacyAliases,
            onLegacyGeohashRetired = { retired.add(it) }
        )
        runBlocking { repository.awaitPendingWrites() }
        return retired
    }

    private fun openRepository(cipher: ConversationStorageCipher) = ConversationRepository(
        context = context,
        dispatcher = dispatcher,
        databaseName = databaseName,
        storageCipher = cipher
    )

    private fun storedPhoto() = File(context.filesDir, "photo-${UUID.randomUUID()}.jpg")
        .apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }

    private fun photoMessage(id: String, photo: File) = BitchatMessage(
        id = id,
        sender = "alice",
        content = photo.path,
        type = BitchatMessageType.Image,
        timestamp = Date(100L),
        isPrivate = true
    )

    private fun store(message: BitchatMessage, conversationID: String = "peer-alice") = runBlocking {
        assertTrue(
            repository.upsertMessage(
                conversationID, setOf(conversationID), null, message, isRead = true
            ).await()
        )
    }

    /** Returns the deletion's ID. */
    private fun deleteKeepingMedia(conversationID: String = "peer-alice"): String {
        val deletionID = UUID.randomUUID().toString()
        assertTrue(
            runBlocking {
                repository.deleteConversationKeepingMediaAndWait(
                    conversationID, setOf(conversationID), deletionID
                )
            }
        )
        return deletionID
    }
}
