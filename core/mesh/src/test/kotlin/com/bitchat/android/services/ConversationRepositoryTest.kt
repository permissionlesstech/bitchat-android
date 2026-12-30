package com.bitchat.android.services

import java.io.File
import com.bitchat.android.model.BitchatMessageType
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

        assertTrue(runBlocking { repository.replaceMessageContentAndWait("photo", "/photo.jpg") })
        assertFalse(runBlocking { repository.replaceMessageContentAndWait("missing", "/x.jpg") })

        val stored = runBlocking { repository.loadConversationAndWait("peer-alice") }!!
        assertEquals(listOf(message.copy(content = "/photo.jpg")), stored.chats.values.flatten())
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
                "peer-alice", setOf("peer-alice"), "alice", listOf(message), setOf(message.id),
                writtenTo = false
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
    fun `an undone deletion remembers that we wrote there after our messages are gone`() {
        val identity = SecureIdentityStateManager(
            context.getSharedPreferences("identity-${UUID.randomUUID()}", Context.MODE_PRIVATE),
            testOnly = true
        )
        val publicKey = ByteArray(32) { 7 }
        identity.saveStaticKey(ByteArray(32) { 8 }, publicKey)
        val previousProvider = ContactDirectory.identityManagerProvider
        ContactDirectory.identityManagerProvider = { identity }
        ContactDirectory.initialize(context) { null }
        repository = openRepository(InMemoryConversationStorageCipher())
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(repository)
        try {
            val received = BitchatMessage(
                id = "received", sender = "alice", content = "hello", timestamp = Date(100L),
                isPrivate = true
            )
            store(received)
            store(
                received.copy(
                    id = "ours", sender = "me",
                    senderPeerID = ContactIdentityResolver.fingerprintHex(publicKey).take(16)
                )
            )
            repository.deleteMessage("ours")

            runBlocking {
                repeat(2) {
                    val deletion =
                        AppStateStore.deletePrivateConversationAndWait("peer-alice")!!
                    assertEquals(setOf("received"), deletion.messageIDs)
                    assertTrue(deletion.writtenTo)
                    assertTrue(AppStateStore.restoreDeletedConversation(deletion))
                }
            }
        } finally {
            AppStateStore.clear()
            AppStateStore.setConversationRepositoryForTest(null)
            ContactDirectory.identityManagerProvider = previousProvider
        }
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
        assertNotNull(
            runBlocking {
                repository.deleteConversationKeepingMediaAndWait(
                    conversationID, setOf(conversationID), deletionID
                )
            }
        )
        return deletionID
    }
}
