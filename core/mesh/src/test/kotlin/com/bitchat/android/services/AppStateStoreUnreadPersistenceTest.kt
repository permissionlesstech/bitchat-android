package com.bitchat.android.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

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
        repository = ConversationRepository(
            context = context,
            databaseName = dbName,
            storageCipher = cipher
        )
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
    fun `private group unread clears on view and stays zero after history release and db reload`() =
        runBlocking {
            val groupID = "group_0123456789abcdef0123456789abcdef"
            listOf("m1", "m2", "m3").forEachIndexed { idx, id ->
                assertTrue(
                    AppStateStore.addPrivateMessage(
                        groupID,
                        incoming(id, senderPeerID = "aaaa1111bbbb2222", time = idx + 1L)
                    )
                )
            }
            AppStateStore.awaitConversationPersistence()
            assertEquals(mapOf(groupID to 3), AppStateStore.unreadPrivateMessageCounts.value)

            AppStateStore.setVisiblePrivateChatPeer(groupID, owner = Any(), markRead = true)
            AppStateStore.awaitConversationPersistence()
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())

            AppStateStore.releasePrivateConversationHistory(groupID)
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())

            // Simulate process restart against the same SQLite database.
            AppStateStore.clear()
            val reloadedRepo = ConversationRepository(
                context = context,
                databaseName = dbName,
                storageCipher = cipher
            )
            AppStateStore.setConversationRepositoryForTest(reloadedRepo)
            val loaded = CompletableDeferred<Unit>()
            reloadedRepo.initialize { snapshot ->
                AppStateStore.restorePrivateConversations(snapshot)
                loaded.complete(Unit)
            }
            loaded.await()

            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())
            assertTrue(AppStateStore.loadPrivateConversationHistory(groupID))
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())
        }

    @Test
    fun `stale history load for another chat does not resurrect read group unread count`() =
        runBlocking {
            val groupA = "group_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            val groupB = "group_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
            AppStateStore.addPrivateMessage(groupA, incoming("a1", time = 1L))
            AppStateStore.addPrivateMessage(groupA, incoming("a2", time = 2L))
            AppStateStore.addPrivateMessage(groupB, incoming("b1", time = 3L))
            AppStateStore.awaitConversationPersistence()

            // Snapshot for B read BEFORE A is marked read.
            val staleB = repository.loadConversationAndWait(groupB)!!
            assertEquals(setOf("a1", "a2"), staleB.unreadMessageIDsByConversation[groupA])

            AppStateStore.setVisiblePrivateChatPeer(groupA, owner = Any(), markRead = true)
            assertEquals(mapOf(groupB to 1), AppStateStore.unreadPrivateMessageCounts.value)

            // Applying B's stale snapshot must not restore A's unread count.
            AppStateStore.restorePrivateConversations(staleB)
            assertEquals(mapOf(groupB to 1), AppStateStore.unreadPrivateMessageCounts.value)
        }

    @Test
    fun `durable insert committed unread before open but admitted after open updates sqlite read state`() =
        runBlocking {
            val groupID = "group_dddddddddddddddddddddddddddddddd"
            withGatedRepository { raceRepo, firstDispatched, releaseFirst ->
                val msg = incoming("in-flight-durable-read", time = 1L)
                val durableJob = async(Dispatchers.Default) {
                    AppStateStore.addPrivateMessageDurably(groupID, msg)
                }
                // Deterministic barrier: addPrivateMessageDurably has reserved msg.id with isRead=false.
                firstDispatched.await()

                // User opens the group while the unread insert is in flight.
                AppStateStore.setVisiblePrivateChatPeer(groupID, owner = Any(), markRead = true)
                releaseFirst.complete(Unit)
                assertTrue(durableJob.await())
                raceRepo.awaitPendingWrites()

                assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())
                assertTrue(AppStateStore.isPrivateMessageRead(msg.id))
                val snapshot = raceRepo.loadConversationAndWait(groupID)!!
                assertTrue(
                    "SQLite must also mark the race-admitted message as read",
                    snapshot.unreadMessageIDsByConversation[groupID].isNullOrEmpty()
                )
            }
        }

    @Test
    fun `durable insert queued while visible but admitted after leaving reconciles sqlite to unread`() =
        runBlocking {
            val groupID = "group_eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
            val owner = Any()
            withGatedRepository { raceRepo, firstDispatched, releaseFirst ->
                AppStateStore.setVisiblePrivateChatPeer(groupID, owner = owner, markRead = true)
                val msg = incoming("in-flight-durable-unread", time = 1L)
                val durableJob = async(Dispatchers.Default) {
                    AppStateStore.addPrivateMessageDurably(groupID, msg)
                }
                // Deterministic barrier: addPrivateMessageDurably queued upsert with isRead=true.
                firstDispatched.await()

                // User leaves the chat before admission runs.
                AppStateStore.clearVisiblePrivateChatPeer(owner = owner)
                releaseFirst.complete(Unit)
                assertTrue(durableJob.await())
                raceRepo.awaitPendingWrites()

                assertEquals(mapOf(groupID to 1), AppStateStore.unreadPrivateMessageCounts.value)
                assertFalse(AppStateStore.isPrivateMessageRead(msg.id))
                val snapshot = raceRepo.loadConversationAndWait(groupID)!!
                assertEquals(
                    setOf(msg.id),
                    snapshot.unreadMessageIDsByConversation[groupID]
                )
            }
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
            withGatedRepository(existingDbName = dbName) { _, firstDispatched, releaseFirst ->
                val redelivery = async(Dispatchers.Default) {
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
                assertEquals(mapOf(groupID to 1), AppStateStore.unreadPrivateMessageCounts.value)
            }
        }

    @Test
    fun `cancelled durable insert releases reservation and does not hide stored history`() =
        runBlocking {
            val groupID = "group_34343434343434343434343434343434"
            val other = incoming("other-1", time = 2L)
            withGatedRepository { raceRepo, firstDispatched, releaseFirst ->
                val cancelledMsg = incoming("cancelled-1", time = 1L)
                val durableJob = async(Dispatchers.Default) {
                    AppStateStore.addPrivateMessageDurably(groupID, cancelledMsg)
                }
                firstDispatched.await()

                // Cancel the caller coroutine before the DB write runs.
                durableJob.cancel()
                releaseFirst.complete(Unit)
                runCatching { durableJob.await() }
                raceRepo.awaitPendingWrites()

                assertTrue(AppStateStore.addPrivateMessageDurably(groupID, other))
                raceRepo.awaitPendingWrites()

                // Reloading history must show every row persisted in SQLite, with no leaked reservation.
                AppStateStore.clear()
                assertTrue(AppStateStore.loadPrivateConversationHistory(groupID))
                val restoredIDs = AppStateStore.privateMessages.value[groupID].orEmpty().map { it.id }
                assertEquals(listOf(other.id), restoredIDs)
                // Re-delivering cancelledMsg must succeed (proving reservation was released).
                assertTrue(AppStateStore.addPrivateMessageDurably(groupID, cancelledMsg))
                assertEquals(
                    setOf(other.id, cancelledMsg.id),
                    AppStateStore.unreadPrivateMessageIDsByConversation.value[groupID]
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
                val durableJob = async(Dispatchers.Default) {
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
                assertEquals(mapOf(groupID to 1), AppStateStore.unreadPrivateMessageCounts.value)
            } finally {
                allowAdmission.complete(Unit)
                AppStateStore.setConversationRepositoryForTest(repository)
                executor.shutdownNow()
                context.deleteDatabase(raceDbName)
            }
        }

    @Test
    fun `mark unread on thread with outgoing latest message clears cleanly on open and delete`() =
        runBlocking {
            val dmID = "contact_0123456789abcdef0123456789abcdef"
            // Only outgoing messages in this conversation.
            val outgoing = BitchatMessage(
                id = "out-1",
                sender = "me",
                content = "hello there",
                timestamp = Date(1L),
                isPrivate = true,
                senderPeerID = "my-peer",
                author = MessageAuthor.Me
            )
            assertTrue(AppStateStore.addPrivateMessageDurably(dmID, outgoing, forceRead = true))
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())

            // Swipe "Mark unread" falls back to the outgoing row.
            assertTrue(AppStateStore.setPrivateConversationRead(dmID, isRead = false))
            assertEquals(mapOf(dmID to 1), AppStateStore.unreadPrivateMessageCounts.value)

            // Opening the thread clears the badge completely.
            AppStateStore.setVisiblePrivateChatPeer(dmID, owner = Any(), markRead = true)
            AppStateStore.awaitConversationPersistence()
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())

            // Mark unread again, then delete -> no phantom unread count remains.
            AppStateStore.clearVisiblePrivateChatPeer()
            assertTrue(AppStateStore.setPrivateConversationRead(dmID, isRead = false))
            assertEquals(mapOf(dmID to 1), AppStateStore.unreadPrivateMessageCounts.value)
            val deletion = AppStateStore.deletePrivateConversationAndWait(dmID)
            assertNotNull(deletion)
            assertTrue(AppStateStore.unreadPrivateMessageCounts.value.isEmpty())

            // Restoring the deleted conversation brings its unread state back cleanly.
            assertTrue(AppStateStore.restoreDeletedConversation(deletion!!))
            assertEquals(mapOf(dmID to 1), AppStateStore.unreadPrivateMessageCounts.value)
        }

    @Test
    fun `mark unread prefers latest incoming non-reaction message over newer outgoing message`() =
        runBlocking {
            val dmID = "contact_fedcba9876543210fedcba9876543210"
            val incomingMsg = incoming("in-1", time = 1L)
            val outgoingMsg = BitchatMessage(
                id = "out-2",
                sender = "me",
                content = "my reply",
                timestamp = Date(2L),
                isPrivate = true,
                senderPeerID = "my-peer",
                author = MessageAuthor.Me
            )
            assertTrue(AppStateStore.addPrivateMessageDurably(dmID, incomingMsg, forceRead = true))
            assertTrue(AppStateStore.addPrivateMessageDurably(dmID, outgoingMsg, forceRead = true))

            assertTrue(AppStateStore.setPrivateConversationRead(dmID, isRead = false))
            assertEquals(
                mapOf(dmID to setOf("in-1")),
                AppStateStore.unreadPrivateMessageIDsByConversation.value
            )
            assertFalse(AppStateStore.isPrivateMessageRead("in-1"))
            assertTrue(AppStateStore.isPrivateMessageRead("out-2"))
        }

    private suspend fun withGatedRepository(
        existingDbName: String? = null,
        block: suspend (
            repo: ConversationRepository,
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
            block(raceRepo, firstDispatched, releaseFirst)
        } finally {
            releaseFirst.complete(Unit)
            AppStateStore.setConversationRepositoryForTest(repository)
            executor.shutdownNow()
            if (existingDbName == null) context.deleteDatabase(raceDbName)
        }
    }

    private fun incoming(
        id: String,
        senderPeerID: String = "1122334455667788",
        time: Long
    ) = BitchatMessage(
        id = id,
        sender = "alice",
        content = "msg-$id",
        timestamp = Date(time),
        isPrivate = true,
        senderPeerID = senderPeerID,
        author = MessageAuthor.Other
    )
}
