package com.bitchat.android.conversations

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * The database alone decides which messages are unread, and [AppStateStore] shows what it holds.
 * The writer is held at its first write where the order of two events matters.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class AppStateStoreUnreadPersistenceTest {
    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var cipher: InMemoryConversationStorageCipher
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "unread-persistence-${UUID.randomUUID()}.db"
        cipher = InMemoryConversationStorageCipher()
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        repository = repository(cipher)
        AppStateStore.setConversationRepositoryForTest(repository)
    }

    @After
    fun tearDown() {
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `a chat that was on screen stays read after its history is released and after a restart`() = runBlocking {
        listOf("m1", "m2", "m3").forEach { assertTrue(AppStateStore.addPrivateMessage(GROUP, incoming(it))) }
        assertEquals(mapOf(GROUP to 3), storedUnreadCounts())

        AppStateStore.showPrivateChat(GROUP, owner = this)
        assertTrue(storedUnreadCounts().isEmpty())
        AppStateStore.releasePrivateConversationHistory(GROUP)
        assertTrue(storedUnreadCounts().isEmpty())

        restart()
        assertTrue(AppStateStore.loadPrivateConversationHistory(GROUP))
        assertTrue(storedUnreadCounts().isEmpty())
    }

    @Test
    fun `unread messages are still unread after a restart`() = runBlocking {
        AppStateStore.addPrivateMessage(GROUP, incoming("m1"))
        AppStateStore.addPrivateMessage(OTHER_GROUP, incoming("m2"))
        AppStateStore.showPrivateChat(OTHER_GROUP, owner = this)

        restart()

        assertEquals(mapOf(GROUP to setOf("m1")), AppStateStore.unreadPrivateMessageIDs.value)
    }

    @Test
    fun `an open chat counts messages only while it is off screen`() = runBlocking {
        val first = Any()
        val second = Any()
        AppStateStore.setSelectedPrivateChatPeer(GROUP)
        AppStateStore.addPrivateMessage(GROUP, incoming("covered"))
        assertEquals(mapOf(GROUP to 1), storedUnreadCounts())

        AppStateStore.showPrivateChat(GROUP, first)
        AppStateStore.addPrivateMessage(GROUP, incoming("on-screen"))
        assertTrue(storedUnreadCounts().isEmpty())

        // An Activity that was replaced leaves after its successor showed the chat.
        AppStateStore.showPrivateChat(GROUP, second)
        assertFalse(AppStateStore.hidePrivateChat(first))
        assertTrue(AppStateStore.isViewingPrivateConversation(GROUP))

        assertTrue(AppStateStore.hidePrivateChat(second))
        AppStateStore.addPrivateMessage(GROUP, incoming("in-background"))
        assertEquals(mapOf(GROUP to setOf("in-background")), unreadIDs())
    }

    @Test
    fun `clearing the chat on screen leaves it on screen`() = runBlocking {
        AppStateStore.showPrivateChat(GROUP, owner = this)
        AppStateStore.addPrivateMessage(GROUP, incoming("before"))

        AppStateStore.deletePrivateConversation(GROUP)
        AppStateStore.addPrivateMessage(GROUP, incoming("after"))

        assertTrue(storedUnreadCounts().isEmpty())
    }

    @Test
    fun `a message still being written is read once its chat comes on screen`() = runBlocking {
        withGatedRepository { firstDispatched, releaseFirst ->
            val admitted = async(start = CoroutineStart.UNDISPATCHED) {
                AppStateStore.addPrivateMessageDurably(GROUP, incoming("in-flight"))
            }
            firstDispatched.await()

            AppStateStore.showPrivateChat(GROUP, owner = this)
            releaseFirst.complete(Unit)

            assertTrue(admitted.await())
            assertTrue(storedUnreadCounts().isEmpty())
        }
    }

    @Test
    fun `a message is unread when its chat is left before it appears`() = runBlocking {
        withGatedRepository(existingDbName = dbName) { _, releaseFirst ->
            AppStateStore.showPrivateChat(GROUP, owner = this)
            val admitted = async(start = CoroutineStart.UNDISPATCHED) {
                AppStateStore.addPrivateMessageDurably(GROUP, incoming("in-flight"))
            }
            AppStateStore.hidePrivateChat()
            releaseFirst.complete(Unit)

            assertTrue(admitted.await())
            assertEquals(mapOf(GROUP to setOf("in-flight")), unreadIDs())
        }

        restart()
        assertEquals(mapOf(GROUP to setOf("in-flight")), unreadIDs())

        AppStateStore.showPrivateChat(GROUP, owner = this)
        assertTrue(storedUnreadCounts().isEmpty())
    }

    @Test
    fun `opening and leaving a chat does not read a message still being written`() = runBlocking {
        withGatedRepository { firstDispatched, releaseFirst ->
            val admitted = async(start = CoroutineStart.UNDISPATCHED) {
                AppStateStore.addPrivateMessageDurably(GROUP, incoming("in-flight"))
            }
            firstDispatched.await()

            AppStateStore.showPrivateChat(GROUP, owner = this)
            AppStateStore.hidePrivateChat()
            releaseFirst.complete(Unit)

            assertTrue(admitted.await())
            assertEquals(mapOf(GROUP to setOf("in-flight")), unreadIDs())
        }
    }

    @Test
    fun `a message that appeared on screen stays read after the chat is left`() = runBlocking {
        AppStateStore.showPrivateChat(GROUP, owner = this)
        assertTrue(AppStateStore.addPrivateMessageDurably(GROUP, incoming("shown")))
        AppStateStore.hidePrivateChat()
        assertTrue(AppStateStore.addPrivateMessageDurably(GROUP, incoming("later")))

        restart()

        assertEquals(mapOf(GROUP to setOf("later")), unreadIDs())
    }

    @Test
    fun `reading one chat is not undone by the history of another read before`() = runBlocking {
        AppStateStore.addPrivateMessage(GROUP, incoming("a1"))
        AppStateStore.addPrivateMessage(OTHER_GROUP, incoming("b1"))
        val before = repository.loadConversationAndWait(OTHER_GROUP)!!

        AppStateStore.showPrivateChat(GROUP, owner = this)
        AppStateStore.restorePrivateConversations(before)

        assertEquals(mapOf(OTHER_GROUP to 1), storedUnreadCounts())
    }

    @Test
    fun `redelivered message racing with restore does not drop stored history or unread state`() =
        runBlocking {
            val groupID = "group_12121212121212121212121212121212"
            val existing = incoming("redelivered-1", time = 1L)
            assertTrue(AppStateStore.addPrivateMessageDurably(groupID, existing))
            AppStateStore.awaitConversationPersistence()

            // Clear memory as on restart, then capture DB snapshot containing the stored message.
            AppStateStore.clear()
            val snapshot = repository.loadConversationAndWait(groupID)!!
            assertEquals(listOf(existing.id), snapshot.chats[groupID]?.map { it.id })

            // Redelivery reserves existing.id while restore runs before upsert returns inserted=false.
            withGatedRepository(existingDbName = dbName) { firstDispatched, releaseFirst ->
                val redelivery = async(start = CoroutineStart.UNDISPATCHED) {
                    AppStateStore.addPrivateMessageDurably(groupID, existing)
                }
                firstDispatched.await()

                AppStateStore.restorePrivateConversations(snapshot)
                releaseFirst.complete(Unit)
                assertFalse(redelivery.await())

                assertEquals(
                    listOf(existing.id),
                    AppStateStore.privateMessages.value[groupID]?.map { it.id }
                )
                assertEquals(mapOf(groupID to 1), storedUnreadCounts())
            }
        }

    @Test
    fun `cancelled durable insert releases reservation and does not hide stored history`() =
        runBlocking {
            val groupID = "group_34343434343434343434343434343434"
            val other = incoming("other-1", time = 2L)
            withGatedRepository { firstDispatched, releaseFirst ->
                val cancelledMsg = incoming("cancelled-1", time = 1L)
                val durableJob = async(start = CoroutineStart.UNDISPATCHED) {
                    AppStateStore.addPrivateMessageDurably(groupID, cancelledMsg)
                }
                firstDispatched.await()

                // Cancel the caller coroutine before the DB write runs.
                durableJob.cancelAndJoin()
                releaseFirst.complete(Unit)
                AppStateStore.awaitConversationPersistence()

                assertTrue(AppStateStore.addPrivateMessageDurably(groupID, other))
                AppStateStore.awaitConversationPersistence()

                // Reloading history must show every row persisted in SQLite, with no leaked reservation.
                AppStateStore.clear()
                assertTrue(AppStateStore.loadPrivateConversationHistory(groupID))
                val restoredIDs = AppStateStore.privateMessages.value[groupID].orEmpty().map { it.id }
                assertEquals(listOf(other.id), restoredIDs)
                // Re-delivering cancelledMsg must succeed (proving reservation was released).
                assertTrue(AppStateStore.addPrivateMessageDurably(groupID, cancelledMsg))
                assertEquals(
                    setOf(other.id, cancelledMsg.id),
                    AppStateStore.unreadPrivateMessageIDs.value[groupID]
                )
            }
        }

    @Test
    fun `fresh durable insert restored by concurrent snapshot still admits once without double counting`() =
        runBlocking {
            val groupID = "group_56565656565656565656565656565656"
            val executor = Executors.newSingleThreadExecutor()
            val baseDispatcher = executor.asCoroutineDispatcher()
            val commitDone = CompletableDeferred<Unit>()
            val allowAdmission = CompletableDeferred<Unit>()
            val gatedOnce = AtomicBoolean(false)
            val postCommitGate = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (gatedOnce.compareAndSet(false, true)) {
                        baseDispatcher.dispatch(context, Runnable {
                            block.run()
                            // SQLite upsert committed; pause before caller resumes admission.
                            commitDone.complete(Unit)
                            runBlocking { allowAdmission.await() }
                        })
                    } else {
                        baseDispatcher.dispatch(context, block)
                    }
                }
            }
            val raceDbName = "unread-restored-while-reserved-${UUID.randomUUID()}.db"
            val raceRepo = ConversationRepository(
                context = context,
                dispatcher = postCommitGate,
                databaseName = raceDbName,
                storageCipher = cipher
            )
            // Separate reader against the same DB file so we can read the committed row while
            // the writer thread is paused before returning to addPrivateMessageDurably.
            val readerRepo = ConversationRepository(
                context = context,
                databaseName = raceDbName,
                storageCipher = cipher
            )
            try {
                AppStateStore.setConversationRepositoryForTest(raceRepo)
                val fresh = incoming("fresh-concurrent-1", time = 1L)
                val durableJob = async(start = CoroutineStart.UNDISPATCHED) {
                    AppStateStore.addPrivateMessageDurably(groupID, fresh)
                }
                commitDone.await()

                // Snapshot restores the newly committed row while fresh.id is still reserved.
                val snapshot = readerRepo.loadConversationAndWait(groupID)!!
                assertEquals(listOf(fresh.id), snapshot.chats[groupID]?.map { it.id })
                AppStateStore.restorePrivateConversations(snapshot)

                allowAdmission.complete(Unit)
                assertTrue(
                    "Admission must still return true so notifications and ACKs run",
                    durableJob.await()
                )
                assertEquals(
                    listOf(fresh.id),
                    AppStateStore.privateMessages.value[groupID]?.map { it.id }
                )
                assertEquals(mapOf(groupID to 1), storedUnreadCounts())
            } finally {
                allowAdmission.complete(Unit)
                AppStateStore.setConversationRepositoryForTest(repository)
                executor.shutdownNow()
                context.deleteDatabase(raceDbName)
            }
        }

    @Test
    fun `the same message over two transports is admitted once`() = runBlocking {
        withGatedRepository { firstDispatched, releaseFirst ->
            val message = incoming("both")
            val durable = async(start = CoroutineStart.UNDISPATCHED) {
                AppStateStore.addPrivateMessageDurably(GROUP, message)
            }
            firstDispatched.await()

            assertTrue(AppStateStore.addPrivateMessage(GROUP, message))
            releaseFirst.complete(Unit)

            assertFalse(durable.await())
            assertEquals(1, AppStateStore.privateMessages.value.getValue(GROUP).size)
            assertEquals(mapOf(GROUP to 1), storedUnreadCounts())
        }
    }

    @Test
    fun `a message that could not be stored has no badge`() = runBlocking {
        val broken = repository(object : ConversationStorageCipher by cipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                error("synthetic failure")
        })
        AppStateStore.setConversationRepositoryForTest(broken)

        assertFalse(AppStateStore.addPrivateMessageDurably(GROUP, incoming("lost")))

        assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())
    }

    @Test
    fun `a write that finishes during a panic wipe brings no badge back`() = runBlocking {
        withGatedRepository { firstDispatched, releaseFirst ->
            AppStateStore.addPrivateMessage(GROUP, incoming("erased"))
            firstDispatched.await()

            val wiped = async(start = CoroutineStart.UNDISPATCHED) {
                AppStateStore.panicClearPrivateConversations()
            }
            releaseFirst.complete(Unit)

            assertTrue(wiped.await())
            assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())
            AppStateStore.resumePrivateConversationsAfterPanic()
            AppStateStore.addPrivateMessage(GROUP, incoming("new"))
            assertEquals(mapOf(GROUP to setOf("new")), unreadIDs())
        }
    }

    @Test
    fun `an unread message that is replaced or removed takes its badge along`() = runBlocking {
        val live = incoming("live-1")
        AppStateStore.addPrivateMessage(GROUP, live)
        AppStateStore.replacePrivateMessage(GROUP, live.id, live.copy(id = "final-1"))
        assertEquals(mapOf(GROUP to setOf("final-1")), unreadIDs())

        AppStateStore.upsertPrivateMessage(GROUP, live.copy(id = "final-1"), forceRead = true)
        assertTrue(storedUnreadCounts().isEmpty())

        // Read before it learned its shared ID, and still read after.
        AppStateStore.replacePrivateMessage(GROUP, "final-1", live.copy(id = "shared-1"))
        assertTrue(storedUnreadCounts().isEmpty())

        AppStateStore.addPrivateMessage(GROUP, incoming("removed"))
        assertEquals(mapOf(GROUP to 1), storedUnreadCounts())
        AppStateStore.removePrivateMessage("removed")
        assertTrue(storedUnreadCounts().isEmpty())
    }

    @Test
    fun `messages dropped by the retention limit are not counted`() = runBlocking {
        repeat(ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION + 2) {
            AppStateStore.addPrivateMessage(GROUP, incoming("m$it"))
        }

        assertEquals(mapOf(GROUP to ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION), storedUnreadCounts())
    }

    @Test
    fun `mark unread takes the latest incoming message and only else one of ours`() = runBlocking {
        AppStateStore.addPrivateMessage(CONTACT, outgoing("mine-1"))
        assertTrue(storedUnreadCounts().isEmpty())
        assertTrue(AppStateStore.setPrivateConversationRead(CONTACT, isRead = false))
        assertEquals(mapOf(CONTACT to setOf("mine-1")), AppStateStore.unreadPrivateMessageIDs.value)
        assertTrue(AppStateStore.setPrivateConversationRead(CONTACT, isRead = true))
        assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())

        AppStateStore.addPrivateMessage(CONTACT, incoming("theirs"), forceRead = true)
        AppStateStore.addPrivateMessage(CONTACT, incoming("reaction").copy(content = "[react:abcd1234:👍]"))
        AppStateStore.addPrivateMessage(CONTACT, outgoing("mine-2"))
        assertTrue(AppStateStore.setPrivateConversationRead(CONTACT, isRead = false))
        assertEquals(mapOf(CONTACT to setOf("theirs")), AppStateStore.unreadPrivateMessageIDs.value)
    }

    @Test
    fun `undoing a deletion brings back what was unread`() = runBlocking {
        AppStateStore.addPrivateMessage(CONTACT, incoming("read"), forceRead = true)
        AppStateStore.addPrivateMessage(CONTACT, incoming("unread"))

        val deletion = AppStateStore.deletePrivateConversationAndWait(CONTACT)!!
        assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())

        assertTrue(AppStateStore.restoreDeletedConversation(deletion))
        assertEquals(mapOf(CONTACT to setOf("unread")), AppStateStore.unreadPrivateMessageIDs.value)
    }

    /** The unread messages once every queued write is done, which must match what is stored. */
    private suspend fun unreadIDs(): Map<String, Set<String>> {
        AppStateStore.awaitConversationPersistence()
        return AppStateStore.unreadPrivateMessageIDs.value
    }

    private suspend fun storedUnreadCounts(): Map<String, Int> = unreadIDs().mapValues { it.value.size }

    private suspend fun restart() {
        AppStateStore.awaitConversationPersistence()
        AppStateStore.clear()
        repository = repository(cipher)
        AppStateStore.setConversationRepositoryForTest(repository)
        repository.initialize(AppStateStore::restorePrivateConversations)
        repository.awaitPendingWrites()
    }

    private fun repository(cipher: ConversationStorageCipher) = ConversationRepository(
        context = context,
        databaseName = dbName,
        storageCipher = cipher
    )

    private suspend fun withGatedRepository(
        existingDbName: String? = null,
        block: suspend (
            firstDispatched: CompletableDeferred<Unit>,
            releaseFirst: CompletableDeferred<Unit>
        ) -> Unit
    ) {
        val executor = Executors.newSingleThreadExecutor()
        val baseDispatcher = executor.asCoroutineDispatcher()
        val firstDispatched = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val gatedOnce = AtomicBoolean(false)
        val gatedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (gatedOnce.compareAndSet(false, true)) {
                    firstDispatched.complete(Unit)
                    baseDispatcher.dispatch(context, Runnable {
                        runBlocking { releaseFirst.await() }
                        block.run()
                    })
                } else {
                    baseDispatcher.dispatch(context, block)
                }
            }
        }
        val raceDbName = existingDbName ?: "unread-race-${UUID.randomUUID()}.db"
        val raceRepo = ConversationRepository(
            context = context,
            dispatcher = gatedDispatcher,
            databaseName = raceDbName,
            storageCipher = cipher
        )
        try {
            AppStateStore.setConversationRepositoryForTest(raceRepo)
            block(firstDispatched, releaseFirst)
        } finally {
            releaseFirst.complete(Unit)
            AppStateStore.setConversationRepositoryForTest(repository)
            executor.shutdownNow()
            if (existingDbName == null) context.deleteDatabase(raceDbName)
        }
    }

    private fun incoming(id: String, time: Long = 1L) = BitchatMessage(
        id = id,
        sender = "alice",
        content = "msg-$id",
        timestamp = Date(time),
        isPrivate = true,
        senderPeerID = "1122334455667788",
        author = MessageAuthor.Other
    )

    private fun outgoing(id: String) = incoming(id).copy(sender = "me", author = MessageAuthor.Me)

    private companion object {
        const val GROUP = "group_0123456789abcdef0123456789abcdef"
        const val OTHER_GROUP = "group_fedcba9876543210fedcba9876543210"
        const val CONTACT = "contact_0123456789abcdef0123456789abcdef"
    }
}
