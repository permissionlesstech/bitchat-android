package com.bitchat.android.conversations

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Date
import java.util.UUID

/** The public mesh chat across the end of the process, which [restart] stands in for. */
@RunWith(RobolectricTestRunner::class)
class NearbyHistoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "nearby-test-${UUID.randomUUID()}.db"
    private val storageCipher = object : ConversationStorageCipher {
        private val cipher = InMemoryConversationStorageCipher()
        var isLocked = false
        var uses = 0

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
            use { cipher.encrypt(plaintext, associatedData) }

        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
            use { cipher.decrypt(envelope, associatedData) }

        override fun destroyKey() = cipher.destroyKey()

        private fun <T> use(block: () -> T): T {
            check(!isLocked) { "The key is locked" }
            uses++
            return block()
        }
    }
    private val incoming = File(context.cacheDir, "files/incoming").apply { mkdirs() }
    private val outgoing = File(context.filesDir, "images/outgoing").apply { mkdirs() }
    private lateinit var repository: ConversationRepository
    private var now = 1_700_000_000_000L
    private var blockedPeerIDs = emptySet<String>()

    @Before
    fun setUp() {
        AppStateStore.resumePrivateConversationsAfterPanic()
        start()
    }

    @After
    fun tearDown() {
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        repository.closeForTest()
        context.deleteDatabase(databaseName)
        incoming.deleteRecursively()
        outgoing.deleteRecursively()
    }

    // MARK: - Every type, both directions

    @Test
    fun `every type of message comes back as it was, from others and from me`() {
        val messages = MessageAuthor.entries.filter { it != MessageAuthor.App }.flatMap { author ->
            BitchatMessageType.entries.map { type ->
                now += 1_000
                message(
                    type = type,
                    author = author,
                    status = if (author == MessageAuthor.Me && type != BitchatMessageType.Message) {
                        DeliveryStatus.Delivered("mesh", Date(now))
                    } else {
                        null
                    }
                )
            }
        }
        messages.forEach { assertTrue(AppStateStore.addPublicMessage(it)) }

        restart()

        assertEquals(messages, shown())
        messages.filter { it.type != BitchatMessageType.Message }.forEach {
            assertTrue("${it.type} opens", File(it.content).isFile)
        }
    }

    @Test
    fun `all that a text message carries comes back`() {
        val message = message(content = "a @bob").copy(
            isRelay = true,
            originalSender = "carol",
            mentions = listOf("bob"),
            powDifficulty = 8,
            senderNostrPubkey = "a".repeat(64),
            wireMessageID = "wire",
            isBridged = true,
            bridgeRadioMessageIdHint = "hint"
        )
        AppStateStore.addPublicMessage(message)

        restart()

        assertEquals(listOf(message), shown())
    }

    @Test
    fun `messages keep the order they arrived in, not the one of their clocks`() {
        val first = message(content = "first", sentAt = now)
        val second = message(content = "second", sentAt = now - 60_000)
        AppStateStore.addPublicMessage(first)
        AppStateStore.addPublicMessage(second)

        restart()
        val third = message(content = "third")
        AppStateStore.addPublicMessage(third)
        restart()

        assertEquals(listOf(first, second, third), shown())
    }

    @Test
    fun `notices of the app end with it`() {
        AppStateStore.addPublicMessage(BitchatMessage.appNotice("notice", timestamp = Date(now)))
        val message = message()
        AppStateStore.addPublicMessage(message)

        restart()

        assertEquals(listOf(message), shown())
    }

    @Test
    fun `nothing of a message can be read in the database`() {
        AppStateStore.addPublicMessage(message(content = "SECRET_CONTENT").copy(sender = "SECRET_NAME"))
        AppStateStore.addPublicMessage(message(type = BitchatMessageType.Image, fileName = "SECRET_FILE.jpg"))
        AppStateStore.clearPublicMessages()
        AppStateStore.addPublicMessage(message(content = "SECRET_OTHER"))
        repository.closeForTest()

        val database = context.getDatabasePath(databaseName)
        database.parentFile!!.listFiles { file -> file.name.startsWith(databaseName) }!!.forEach {
            assertFalse(it.name, it.readBytes().toString(Charsets.ISO_8859_1).contains("SECRET"))
        }
        start()
    }

    // MARK: - Retention

    @Test
    fun `every type is kept for the same six hours, and its file with it`() {
        val old = BitchatMessageType.entries.map { message(type = it) }
        old.forEach { AppStateStore.addPublicMessage(it) }
        now += NearbyHistory.RETENTION_MS - 1_000
        restart()
        assertEquals(old, shown())

        now += 2_000
        val recent = message(content = "recent")
        AppStateStore.addPublicMessage(recent)
        restart()

        assertEquals(listOf(recent), shown())
        assertEquals(emptyList<File>(), files())
    }

    @Test
    fun `a message that expires on screen keeps its file until it leaves the screen`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)
        now += NearbyHistory.RETENTION_MS + 1_000
        openDatabase().closing { it.nearby.expire(now) }

        assertEquals(0, storedRows())
        assertEquals(listOf(photo), shown())
        assertTrue(File(photo.content).isFile)

        AppStateStore.clearPublicMessages()
        assertFalse(File(photo.content).exists())
    }

    @Test
    fun `the file of an expired message is gone after the next start`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)
        now += NearbyHistory.RETENTION_MS + 1_000
        openDatabase().closing { it.nearby.expire(now) }

        restart()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertFalse(File(photo.content).exists())
    }

    @Test
    fun `what leaves the full timeline leaves the history with its file and stays away`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)
        repeat(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES) {
            AppStateStore.addPublicMessage(message(content = "text $it"))
        }
        assertFalse(File(photo.content).exists())

        restart()

        assertEquals(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES, shown().size)
        assertFalse(AppStateStore.addPublicMessage(photo))
    }

    @Test
    fun `what need not be remembered any longer is deleted while the app runs`() {
        repeat(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES + 3) {
            AppStateStore.addPublicMessage(message(content = "text $it"))
        }
        assertEquals(3, storedRows("nearby_forgotten"))

        now += 2 * NearbyHistory.RETENTION_MS
        openDatabase().closing { it.nearby.expire(now) }

        assertEquals(0, storedRows("nearby_forgotten"))
    }

    @Test
    fun `a history that cannot be read is kept for the next start, but no longer than any other`() {
        val messages = listOf(message(content = "text"), message(type = BitchatMessageType.Image))
        messages.forEach { AppStateStore.addPublicMessage(it) }

        storageCipher.isLocked = true
        restart()
        assertEquals(emptyList<BitchatMessage>(), shown())
        // The archive is better than nothing.
        AppStateStore.restorePublicMessages(messages.take(1))
        assertEquals(messages.take(1), shown())
        storageCipher.isLocked = false
        restart()
        assertEquals(messages, shown())

        storageCipher.destroyKey()
        now += NearbyHistory.RETENTION_MS + 1_000
        restart()
        assertEquals(0, storedRows())
        assertEquals(emptyList<File>(), files())
        val later = message(content = "later")
        AppStateStore.addPublicMessage(later)
        restart()
        assertEquals(listOf(later), shown())
    }

    @Test
    fun `the start unlocks one key, however long the history is`() {
        repeat(50) { AppStateStore.addPublicMessage(message(content = "text $it")) }
        end()
        storageCipher.uses = 0

        start()

        assertEquals(50, shown().size)
        assertEquals(1, storageCipher.uses)
    }

    @Test
    fun `too many files push out the oldest, never the newest and never private messages`() {
        val private = message(type = BitchatMessageType.Image).copy(isPrivate = true)
        val photos = List(3) { message(type = BitchatMessageType.Image, bytes = 60) }
        val limited = "limited-$databaseName"
        ConversationDatabase(context, limited, maxMediaBytes = 100, storageCipher = storageCipher).closing {
            it.upsertMessage("contact", setOf("contact"), "alice", private, true)
            assertEquals(emptySet<String>(), it.nearby.record(photos[0], now).evictedMessageIDs)
            val change = it.nearby.record(photos[1], now)
            assertEquals(setOf(photos[0].id), change.evictedMessageIDs)
            assertEquals(setOf(File(photos[0].content).canonicalPath), change.orphanedMediaPaths)
            it.nearby.record(photos[2], now)
            val (snapshot, _) = it.nearby.load(now)
            assertEquals(listOf(photos[2]), snapshot.messages)
            assertTrue(photos[0].id in snapshot.forgottenKeys)
            assertEquals(1, it.loadSnapshot().chats.getValue("contact").size)
        }
        context.deleteDatabase(limited)
    }

    // MARK: - Repetitions

    @Test
    fun `a restored message is recognised when a peer or the archive repeats it`() {
        val text = message(content = "hello")
        val mine = message(content = "mine", author = MessageAuthor.Me)
        val photo = message(type = BitchatMessageType.Image)
        listOf(text, mine, photo).forEach { AppStateStore.addPublicMessage(it) }
        restart()

        assertFalse(AppStateStore.addPublicMessage(text))
        // The packet of an own message has another ID than the row that was shown at once.
        assertFalse(AppStateStore.addPublicMessage(mine.copy(id = "packet", author = MessageAuthor.Other)))
        val again = photo.copy(content = file("photo (1).jpg").path)
        assertFalse(AppStateStore.addPublicMessage(again))
        AppStateStore.discardRefusedMedia(again)
        AppStateStore.restorePublicMessages(listOf(text, mine.copy(id = "packet")))

        assertEquals(listOf(text, mine, photo), shown())
        assertFalse(File(again.content).exists())
        assertTrue(File(photo.content).exists())
    }

    @Test
    fun `the file of a refused message stays if a shown one uses it`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)

        AppStateStore.discardRefusedMedia(photo.copy(id = "other"))

        assertTrue(File(photo.content).exists())
    }

    @Test
    fun `the radio copy still replaces a restored bridged message`() {
        val radio = message(content = "both ways")
        val stableID = MeshMessageIdentity.stableID(PEER, radio.timestamp.time, radio.content)
        val bridged = radio.copy(
            id = "event", senderPeerID = "bridge:abc", senderNostrPubkey = "b".repeat(64),
            isBridged = true, bridgeRadioMessageIdHint = stableID
        )
        AppStateStore.addPublicMessage(bridged)
        restart()
        assertEquals(listOf(bridged), shown())

        AppStateStore.addPublicMessage(radio)
        restart()

        assertEquals(listOf(radio), shown())
    }

    // MARK: - Status

    @Test
    fun `a transfer that the end of the app interrupted has failed and can be retried`() {
        val photo = message(
            type = BitchatMessageType.Image, author = MessageAuthor.Me,
            status = DeliveryStatus.PartiallyDelivered(0, 100)
        )
        AppStateStore.addPublicMessage(photo)
        AppStateStore.setTimelineMessageStatus(photo.id, DeliveryStatus.PartiallyDelivered(40, 100))

        restart()

        val failed = shown().single()
        assertEquals(DeliveryStatus.Failed("interrupted"), failed.deliveryStatus)

        // Retrying shows the same file in a new message before the failed one goes.
        val retried = failed.copy(id = "retry", deliveryStatus = DeliveryStatus.Sent)
            .copy(timestamp = Date(now + 1))
        AppStateStore.addPublicMessage(retried)
        AppStateStore.removePublicMessage(failed.id)
        restart()
        assertEquals(listOf(retried), shown())
        assertTrue(File(retried.content).isFile)
    }

    @Test
    fun `how far a message got comes back`() {
        val photo = message(
            type = BitchatMessageType.Image, author = MessageAuthor.Me,
            status = DeliveryStatus.PartiallyDelivered(0, 100)
        )
        AppStateStore.addPublicMessage(photo)
        val delivered = DeliveryStatus.Delivered("mesh", Date(now))
        AppStateStore.setTimelineMessageStatus(photo.id, delivered)

        restart()

        assertEquals(delivered, shown().single().deliveryStatus)
    }

    // MARK: - Live voice and video

    @Test
    fun `a stream is kept once it ended, and its recording survives the final file`() {
        listOf(BitchatMessageType.Audio to "voice", BitchatMessageType.Video to "video").forEach { (type, kind) ->
            val live = message(type = type, fileName = "${kind}_live_${STREAM}_${PEER}_mesh.bin")
            AppStateStore.addPublicMessage(live, isLive = true)
            assertEquals("$kind while live", 0, storedRows())

            val ended = live.copy(content = file("${kind}_${STREAM}_${PEER}_mesh.bin").path)
            assertTrue(AppStateStore.upsertPublicMessage(ended))
            restart()
            assertEquals(listOf(ended), shown())

            // The final file reaches this process, which knows nothing of the stream any more.
            val final = message(type = type, fileName = "${kind}_$STREAM.bin")
            assertFalse(AppStateStore.addPublicMessage(final))
            AppStateStore.discardRefusedMedia(final)
            assertEquals(listOf(ended.copy(content = final.content)), shown())
            assertFalse(File(ended.content).exists())
            restart()
            assertEquals(listOf(ended.copy(content = final.content)), shown())
            assertTrue(File(final.content).isFile)

            // A peer repeats it.
            val again = final.copy(content = file("${kind}_$STREAM (1).bin").path)
            assertFalse(AppStateStore.addPublicMessage(again))
            AppStateStore.discardRefusedMedia(again)
            assertEquals(1, shown().size)
            AppStateStore.clearPublicMessages()
        }
    }

    @Test
    fun `late packets of a stream do not show it again next to its finished recording`() {
        listOf(BitchatMessageType.Audio to "voice", BitchatMessageType.Video to "video").forEach { (type, kind) ->
            fun live() = message(type = type, fileName = "${kind}_live_${STREAM}_${PEER}_mesh.bin")
            val final = message(type = type, fileName = "${kind}_$STREAM.bin")
            val first = live()
            AppStateStore.addPublicMessage(first, isLive = true)
            assertFalse(AppStateStore.refusesPublicStream(PEER, type, STREAM))

            assertTrue(AppStateStore.absorbPublicRecording(first.id, final))

            repeat(2) {
                assertTrue(AppStateStore.refusesPublicStream(PEER, type, STREAM))
                assertFalse(AppStateStore.addPublicMessage(live(), isLive = true))
                assertEquals(1, shown().size)
                restart()
            }
            AppStateStore.clearPublicMessages()
        }
    }

    @Test
    fun `a stream keeps the place where it began`() {
        val before = message(content = "before")
        val live = message(type = BitchatMessageType.Audio, fileName = "voice_live_${STREAM}_${PEER}_mesh.aac")
        val during = message(content = "during")
        AppStateStore.addPublicMessage(before)
        AppStateStore.addPublicMessage(live, isLive = true)
        AppStateStore.addPublicMessage(during)
        val ended = live.copy(content = file("voice_${STREAM}_${PEER}_mesh.aac").path)
        AppStateStore.upsertPublicMessage(ended)
        assertEquals(listOf(before, ended, during), shown())

        restart()

        assertEquals(listOf(before, ended, during), shown())
    }

    @Test
    fun `an absorbed recording is recognised after a restart`() {
        val live = message(type = BitchatMessageType.Audio, fileName = "voice_live_${STREAM}_${PEER}_mesh.aac")
        AppStateStore.addPublicMessage(live, isLive = true)
        val final = message(type = BitchatMessageType.Audio, fileName = "voice_$STREAM.m4a")
        assertTrue(AppStateStore.absorbPublicRecording(live.id, final))

        restart()

        assertEquals(listOf(final.copy(id = live.id)), shown())
        assertFalse(AppStateStore.addPublicMessage(final.copy(content = file("voice_$STREAM (1).m4a").path)))
    }

    @Test
    fun `clearing the chat during a stream also keeps its recording away`() {
        val live = message(type = BitchatMessageType.Video, fileName = "video_live_${STREAM}_${PEER}_mesh.mp4")
        AppStateStore.addPublicMessage(live, isLive = true)

        AppStateStore.clearPublicMessages()

        assertFalse(AppStateStore.upsertPublicMessage(live.copy(content = file("video_${STREAM}_${PEER}_mesh.mp4").path)))
        assertTrue(AppStateStore.refusesPublicStream(PEER, BitchatMessageType.Video, STREAM))
        restart()
        assertTrue(AppStateStore.refusesPublicStream(PEER, BitchatMessageType.Video, STREAM))
        listOf("video_$STREAM.mp4", "video_$STREAM (1).mp4").forEach {
            assertFalse(it, AppStateStore.addPublicMessage(message(type = BitchatMessageType.Video, fileName = it)))
        }
        assertEquals(emptyList<BitchatMessage>(), shown())
    }

    // MARK: - Clearing, removing, blocking, panic

    @Test
    fun `clearing the chat deletes history and files for good, but only its own`() {
        val messages = BitchatMessageType.entries.map { message(type = it) }
        val shared = messages.first { it.type == BitchatMessageType.Image }
        messages.forEach { AppStateStore.addPublicMessage(it) }
        AppStateStore.addPrivateMessage(PEER, shared.copy(id = "private", isPrivate = true))

        AppStateStore.clearPublicMessages()

        assertEquals(listOf(File(shared.content)), files())
        restart()
        assertEquals(emptyList<BitchatMessage>(), shown())
        messages.forEach { assertFalse("${it.type} stays away", AppStateStore.addPublicMessage(it)) }
        AppStateStore.restorePublicMessages(messages.take(1))
        assertEquals(emptyList<BitchatMessage>(), shown())
    }

    @Test
    fun `clearing the chat before its history is back clears that too`() {
        val message = message()
        AppStateStore.addPublicMessage(message)
        end()

        val steps = mutableListOf<Runnable>()
        start(object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                steps += block
            }
        })
        AppStateStore.clearPublicMessages()
        while (steps.isNotEmpty()) steps.removeAt(0).run()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertFalse(AppStateStore.addPublicMessage(message))
        restart()
        assertEquals(emptyList<BitchatMessage>(), shown())
    }

    @Test
    fun `what could not be deleted when the chat was cleared is deleted at the next start`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)
        sql("CREATE TRIGGER fail BEFORE DELETE ON nearby_messages BEGIN SELECT RAISE(ABORT, 'full'); END")
        AppStateStore.clearPublicMessages()
        assertEquals(1, storedRows())
        sql("DROP TRIGGER fail")

        restart()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertEquals(0, storedRows())
        assertFalse(File(photo.content).exists())
        val later = message(content = "later")
        AppStateStore.addPublicMessage(later)
        restart()
        assertEquals(listOf(later), shown())
    }

    @Test
    fun `a cleared message that arrives before the history is back goes again`() {
        val bridged = message(content = "bridged").copy(isBridged = true, senderPeerID = "bridge:abc")
        AppStateStore.addPublicMessage(bridged)
        AppStateStore.clearPublicMessages()
        end()
        val steps = mutableListOf<Runnable>()
        start(object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                steps += block
            }
        })
        AppStateStore.addPublicMessage(bridged)

        while (steps.isNotEmpty()) steps.removeAt(0).run()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertEquals(0, storedRows())
    }

    @Test
    fun `waiting for the history works while another thread reads it`() {
        val photo = message(type = BitchatMessageType.Image)
        AppStateStore.addPublicMessage(photo)
        end()
        val mayRead = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        executor.execute { mayRead.await() }
        start(executor.asCoroutineDispatcher())
        val again = java.util.concurrent.CompletableFuture.supplyAsync {
            AppStateStore.awaitNearbyHistory()
            AppStateStore.addPublicMessage(photo)
        }

        mayRead.countDown()

        assertFalse(again.get(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf(photo), shown())
        runBlocking { AppStateStore.awaitConversationPersistence() }
        executor.shutdown()
    }

    @Test
    fun `a removed message does not come back and its file is deleted`() {
        val photo = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        AppStateStore.addPublicMessage(photo)

        AppStateStore.removePublicMessage(photo.id)
        restart()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertFalse(File(photo.content).exists())
    }

    @Test
    fun `blocking somebody removes what they sent and lets nothing new in`() {
        val theirs = BitchatMessageType.entries.map { message(type = it) }
        val others = message(content = "other").copy(senderPeerID = "ffffffffffffffff")
        (theirs + others).forEach { AppStateStore.addPublicMessage(it) }

        blockedPeerIDs = setOf(PEER)
        AppStateStore.forgetBlockedPublicMessages()

        assertEquals(listOf(others), shown())
        assertEquals(emptyList<File>(), files())
        assertFalse(AppStateStore.addPublicMessage(message(content = "new")))
        restart()
        assertEquals(listOf(others), shown())
    }

    @Test
    fun `unblocking somebody does not bring back what blocking deleted`() {
        val theirs = BitchatMessageType.entries.map { message(type = it) }
        theirs.forEach { AppStateStore.addPublicMessage(it) }
        blockedPeerIDs = setOf(PEER)
        AppStateStore.forgetBlockedPublicMessages()
        blockedPeerIDs = emptySet()

        theirs.forEach { assertFalse(AppStateStore.addPublicMessage(it)) }
        restart()
        theirs.forEach { assertFalse(AppStateStore.addPublicMessage(it)) }

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertTrue(AppStateStore.addPublicMessage(message(content = "new")))
    }

    @Test
    fun `history of somebody blocked in the meantime is deleted instead of shown`() {
        AppStateStore.addPublicMessage(message(type = BitchatMessageType.Image))
        blockedPeerIDs = setOf(PEER)

        restart()

        assertEquals(emptyList<BitchatMessage>(), shown())
        assertEquals(0, storedRows())
        assertEquals(emptyList<File>(), files())
    }

    @Test
    fun `a panic wipe leaves no history and nothing is written after it`() {
        AppStateStore.addPublicMessage(message())
        AppStateStore.clearPublicMessages()
        AppStateStore.addPublicMessage(message(type = BitchatMessageType.Image))

        runBlocking { AppStateStore.panicClearPrivateConversations() }
        AppStateStore.addPublicMessage(message(content = "too late"))

        listOf("nearby_messages", "nearby_forgotten", "nearby_upgrade", "nearby_key").forEach {
            assertEquals(it, 0, storedRows(it))
        }
        AppStateStore.resumePrivateConversationsAfterPanic()
        restart()
        assertEquals(emptyList<BitchatMessage>(), shown())
    }

    // MARK: - Update from a version without a history

    @Test
    fun `the first start after an update takes the text of the archive over, once`() {
        val private = message(content = "private").copy(isPrivate = true)
        end()
        context.deleteDatabase(databaseName)
        openDatabase().closing { database ->
            database.upsertMessage(PEER, setOf(PEER), "alice", private, true)
            database.writableDatabase.run {
                listOf("nearby_messages", "nearby_forgotten", "nearby_upgrade", "nearby_key").forEach { execSQL("DROP TABLE $it") }
                version = 5
            }
        }
        // The update notes the time of the device, not the one of this test.
        now = System.currentTimeMillis()
        val archived = listOf(message(content = "older", sentAt = now - 2_000), message(content = "newer", sentAt = now - 1_000))
        start()
        val live = message(content = "live", sentAt = now + 1_000)
        AppStateStore.addPublicMessage(live)

        AppStateStore.restorePublicMessages(archived.reversed())

        assertEquals(archived + live, shown())
        restart()
        assertEquals(archived + live, shown())
        assertEquals(1, AppStateStore.privateMessages.value.values.sumOf { it.size })

        // From now on the archive only serves peers.
        AppStateStore.restorePublicMessages(archived + message(content = "later", sentAt = now + 60_000))
        assertEquals(archived + live, shown())

        now += NearbyHistory.RETENTION_MS + 60_000
        restart()
        AppStateStore.restorePublicMessages(archived)
        assertEquals(emptyList<BitchatMessage>(), shown())
        assertEquals("the update is over", 0, storedRows("nearby_upgrade"))
    }

    // MARK: - Named channel media cleanup

    @Test
    fun `clearing a named channel deletes its outgoing media and keeps shared and non-me files`() {
        val channelOnly = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        val sharedWithChannel = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        val sharedWithMesh = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        val sharedWithPrivate = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        val nonMe = message(type = BitchatMessageType.Image, author = MessageAuthor.Other)
        AppStateStore.addPublicMessage(sharedWithMesh.copy(id = "MESH-COPY"))
        AppStateStore.addPrivateMessage(PEER, sharedWithPrivate.copy(id = "PRIVATE-COPY", isPrivate = true))
        AppStateStore.addChannelMessage("#other", sharedWithChannel.copy(id = "OTHER-COPY"))
        listOf(channelOnly, sharedWithChannel, sharedWithMesh, sharedWithPrivate, nonMe).forEach {
            AppStateStore.addChannelMessage("#team", it)
        }

        AppStateStore.clearChannelMessages("#team")
        runBlocking { repository.awaitPendingWrites() }

        assertFalse(File(channelOnly.content).exists())
        assertTrue(File(sharedWithChannel.content).exists() && File(sharedWithMesh.content).exists())
        assertTrue(File(sharedWithPrivate.content).exists() && File(nonMe.content).exists())
    }

    @Test
    fun `leaving, overflowing, and evicting named channels delete unreferenced outgoing media`() {
        val leftPhoto = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        val stayPhoto = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        AppStateStore.addChannelMessage("#leave", leftPhoto)
        AppStateStore.addChannelMessage("#stay", stayPhoto)
        AppStateStore.clearChannelMessages("#leave", remove = true)
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(File(leftPhoto.content).exists())
        assertTrue(File(stayPhoto.content).exists())

        val overflowed = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        AppStateStore.addChannelMessage("#cap", overflowed)
        repeat(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES) { AppStateStore.addChannelMessage("#cap", message(content = "m-$it")) }
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(File(overflowed.content).exists())

        val evictedChannel = message(type = BitchatMessageType.Image, author = MessageAuthor.Me)
        AppStateStore.addChannelMessage("#oldest", evictedChannel)
        repeat(AppStateStore.MAX_RETAINED_CHANNEL_TIMELINES) { AppStateStore.addChannelMessage("#ch-$it", message(content = "k-$it")) }
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(File(evictedChannel.content).exists())
    }

    @Test
    fun `replacing a failed channel media message preserves capacity, moves to tail, and refreshes recency`() {
        val failed = message(type = BitchatMessageType.Image, author = MessageAuthor.Me, status = DeliveryStatus.Failed("err"))
        repeat(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES - 2) { AppStateStore.addChannelMessage("#retry", message(content = "m-$it")) }
        AppStateStore.addChannelMessage("#retry", failed)
        AppStateStore.addChannelMessage("#retry", message(content = "after-failed"))
        AppStateStore.addChannelMessage("#newer", message(content = "newer"))
        val oldestBefore = AppStateStore.channelMessages.value.getValue("#retry").first().id

        assertFalse(AppStateStore.replaceFailedChannelMessage("#retry", failed.id, failed.copy(id = oldestBefore, deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100))))
        assertTrue(AppStateStore.replaceFailedChannelMessage("#retry", failed.id, failed.copy(id = "RETRY-OK", deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100))))
        val after = AppStateStore.channelMessages.value.getValue("#retry")
        assertEquals(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES, after.size)
        assertEquals(oldestBefore, after.first().id)
        assertFalse(after.any { it.id == failed.id })
        assertEquals("RETRY-OK", after.last().id)
        assertEquals("#retry", AppStateStore.channelMessages.value.keys.last())
        assertTrue(File(failed.content).exists())
        assertTrue(AppStateStore.addChannelMessage("#retry", message(content = "notice-ok"), requiredMessageID = "RETRY-OK"))
        assertFalse(AppStateStore.addChannelMessage("#retry", message(content = "stale-after-replace"), requiredMessageID = failed.id))

        AppStateStore.clearChannelMessages("#retry")
        runBlocking { repository.awaitPendingWrites() }
        assertFalse(File(failed.content).exists())
        assertFalse(AppStateStore.addChannelMessage("#retry", message(content = "stale-after-clear"), requiredMessageID = "RETRY-OK"))
        assertTrue(AppStateStore.channelMessages.value.getValue("#retry").isEmpty())

        AppStateStore.clearChannelMessages("#retry", remove = true)
        assertFalse(AppStateStore.addChannelMessage("#retry", message(content = "stale-after-remove"), requiredMessageID = "RETRY-OK"))
        assertFalse("#retry" in AppStateStore.channelMessages.value)
    }

    // MARK: - Helpers

    private fun sql(statement: String) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(databaseName).path, null, SQLiteDatabase.OPEN_READWRITE
    ).use { it.execSQL(statement) }

    private fun message(
        type: BitchatMessageType = BitchatMessageType.Message,
        author: MessageAuthor = MessageAuthor.Other,
        content: String = "text",
        sentAt: Long = now,
        status: DeliveryStatus? = null,
        fileName: String? = null,
        bytes: Int = 10
    ): BitchatMessage {
        val id = UUID.randomUUID().toString().uppercase()
        val isMine = author == MessageAuthor.Me
        return BitchatMessage(
            id = id,
            sender = if (isMine) "me" else "alice",
            content = if (type == BitchatMessageType.Message) content
            else file(fileName ?: "$id.bin", if (isMine) outgoing else incoming, bytes).path,
            type = type,
            timestamp = Date(sentAt),
            senderPeerID = if (isMine) MY_PEER else PEER,
            deliveryStatus = status,
            author = author
        )
    }

    private fun file(name: String, directory: File = incoming, bytes: Int = 10): File =
        File(directory, name).apply { writeBytes(ByteArray(bytes)) }

    private fun files(): List<File> = listOf(incoming, outgoing).flatMap { it.listFiles().orEmpty().toList() }

    private fun shown() = AppStateStore.publicMessages.value

    private fun <T> ConversationDatabase.closing(block: (ConversationDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun openDatabase() = ConversationDatabase(context, databaseName, storageCipher = storageCipher)

    private fun storedRows(table: String = "nearby_messages"): Int =
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).path, null, SQLiteDatabase.OPEN_READONLY
        ).use { database ->
            database.rawQuery("SELECT COUNT(*) FROM $table", null).use {
                it.moveToFirst()
                it.getInt(0)
            }
        }

    private fun restart() {
        end()
        start()
    }

    private fun end() {
        AppStateStore.clear()
        repository.closeForTest()
    }

    private fun start(dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined) {
        repository = ConversationRepository(context, dispatcher, databaseName, storageCipher, now = { now })
        AppStateStore.setConversationRepositoryForTest(repository) { it.senderPeerID in blockedPeerIDs }
        repository.initialize(AppStateStore::restorePrivateConversations)
        AppStateStore.restoreNearbyHistory(repository)
    }

    private companion object {
        const val PEER = "0123456789abcdef"
        const val MY_PEER = "fedcba9876543210"
        const val STREAM = "00112233aabbccdd"
    }
}
