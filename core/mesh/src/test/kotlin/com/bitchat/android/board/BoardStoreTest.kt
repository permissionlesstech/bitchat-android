package com.bitchat.android.board

import com.bitchat.android.board.BoardIngestResult.ACCEPTED
import com.bitchat.android.board.BoardIngestResult.DUPLICATE
import com.bitchat.android.board.BoardIngestResult.REJECTED
import com.bitchat.android.protocol.WirePayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BoardStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scheduler = TestCoroutineScheduler()
    private val file by lazy { File(folder.root, "board/notices.bin") }
    private var nowMs = NOW_MS
    private val author = TestAuthor(1)
    private val other = TestAuthor(2)

    @Test
    fun `a notice is kept once and offered for sync`() {
        val store = openStore()
        val post = author.post(1)

        assertEquals(ACCEPTED, store.offer(post))
        assertEquals(DUPLICATE, store.offer(post))

        assertEquals(listOf(post), store.posts.value)
        assertEquals(1, store.syncCandidates().size)
    }

    @Test
    fun `expired and implausibly dated notices are rejected`() {
        val store = openStore()

        assertEquals(REJECTED, store.offer(author.post(1, createdAtMs = NOW_MS - DAY_MS, expiresAtMs = NOW_MS)))
        assertEquals(REJECTED, store.offer(author.post(2, createdAtMs = NOW_MS + HOUR_MS + 1)))
        assertEquals(ACCEPTED, store.offer(author.post(3, createdAtMs = NOW_MS + HOUR_MS)))
    }

    @Test
    fun `a notice disappears when it expires`() {
        val store = openStore()
        store.offer(author.post(1, expiresAtMs = NOW_MS + HOUR_MS))
        store.offer(author.post(2, expiresAtMs = NOW_MS + DAY_MS))

        nowMs += HOUR_MS

        assertEquals(1, store.syncCandidates().size)
        assertEquals(listOf("Notice 2"), store.contents())
    }

    @Test
    fun `a sixth notice by one author replaces their oldest`() {
        val store = openStore()
        store.offer(other.post(100, createdAtMs = NOW_MS - 100))
        (1..6).forEach { assertEquals(ACCEPTED, store.offer(author.post(it, createdAtMs = NOW_MS - 10 + it))) }

        assertEquals(setOf("Notice 100") + (2..6).map { "Notice $it" }, store.contents().toSet())
    }

    @Test
    fun `the store holds at most two hundred notices and drops the oldest`() {
        val store = openStore()
        repeat(201) { store.offer(TestAuthor(it % 41 + 1).post(it, createdAtMs = NOW_MS - 1_000 + it)) }

        assertEquals(BoardStore.MAX_POSTS, store.posts.value.size)
        assertFalse("Notice 0" in store.contents())
    }

    @Test
    fun `the author's deletion removes a notice and keeps it away until it would have expired`() {
        val store = openStore()
        val post = author.post(1, expiresAtMs = NOW_MS + DAY_MS)
        store.offer(post)

        assertEquals(ACCEPTED, store.offer(author.tombstone(1)))
        assertEquals(emptyList<BoardPost>(), store.posts.value)
        assertEquals(REJECTED, store.offer(post))
        assertArrayEquals(author.tombstone(1).encode(), store.syncCandidates().single().payload)

        nowMs += DAY_MS
        assertTrue(store.syncCandidates().isEmpty())
    }

    @Test
    fun `nobody else can delete a notice`() {
        val store = openStore()
        val post = author.post(1)
        store.offer(post)

        assertEquals(REJECTED, store.offer(other.tombstone(1)))
        assertEquals(listOf(post), store.posts.value)
    }

    @Test
    fun `a deletion that arrives first keeps out only the notice of its own author`() {
        val store = openStore()
        assertEquals(ACCEPTED, store.offer(other.tombstone(1)))
        assertEquals(ACCEPTED, store.offer(author.tombstone(2)))

        assertEquals(ACCEPTED, store.offer(author.post(1)))
        assertEquals(REJECTED, store.offer(author.post(2)))
        assertEquals("A forged deletion does not stand in for the real one", ACCEPTED, store.offer(author.tombstone(1)))
        assertEquals(DUPLICATE, store.offer(author.tombstone(1)))
    }

    @Test
    fun `deletions of unknown notices are limited per author and overall`() {
        val store = openStore()
        (1..6).forEach { store.offer(author.tombstone(it)) }
        assertEquals(BoardStore.MAX_ORPHAN_TOMBSTONES_PER_AUTHOR, store.syncCandidates().size)
        assertEquals("The first was dropped", ACCEPTED, store.offer(author.post(1)))

        repeat(120) { store.offer(TestAuthor(it % 30 + 10).tombstone(100 + it)) }
        assertEquals(BoardStore.MAX_ORPHAN_TOMBSTONES + 1, store.syncCandidates().size)
    }

    @Test
    fun `deletions of unknown notices still count towards the limit after a restart`() {
        val before = openStore()
        (1..5).forEach { before.offer(author.tombstone(it)) }
        before.offer(other.post(10))
        before.offer(other.tombstone(10))
        scheduler.advanceUntilIdle()

        val store = openStore()
        (6..10).forEach { store.offer(author.tombstone(it)) }
        (11..15).forEach { store.offer(other.tombstone(it)) }

        val byAuthor = store.syncCandidates().map { BoardWire.decode(it.payload) as BoardTombstone }
            .groupingBy { it.isBy(author.publicKey) }.eachCount()
        assertEquals(BoardStore.MAX_ORPHAN_TOMBSTONES_PER_AUTHOR, byAuthor[true])
        assertEquals("The one for a notice we had does not count", 6, byAuthor[false])
    }

    @Test
    fun `a deletion dated far ahead is not kept for longer than any notice lasts`() {
        val store = openStore()
        assertEquals(ACCEPTED, store.offer(author.tombstone(1, deletedAtMs = Long.MAX_VALUE)))
        assertEquals(REJECTED, store.offer(author.tombstone(2, deletedAtMs = NOW_MS - 7 * DAY_MS)))

        nowMs += 7 * DAY_MS + HOUR_MS
        assertTrue(store.syncCandidates().isEmpty())
    }

    @Test
    fun `notices and deletions survive a restart with the same sync identity`() {
        val first = openStore()
        val kept = author.post(1)
        first.offer(kept)
        first.offer(author.post(2))
        first.offer(author.tombstone(2))
        val offered = first.syncCandidates()
        scheduler.advanceUntilIdle()

        val second = openStore()

        assertEquals(listOf(kept), second.posts.value)
        assertEquals(offered, second.syncCandidates())
        assertEquals(REJECTED, second.offer(author.post(2)))
    }

    @Test
    fun `what arrives before the saved notices are read is merged with them`() {
        openStore().offer(author.post(1))
        scheduler.advanceUntilIdle()

        val store = openStore(awaitLoad = false)
        store.offer(author.post(2))
        scheduler.advanceUntilIdle()

        assertEquals(setOf("Notice 1", "Notice 2"), store.contents().toSet())
        assertEquals(setOf("Notice 1", "Notice 2"), openStore().contents().toSet())
    }

    @Test
    fun `what expired or has no valid signature is not loaded`() {
        val store = openStore()
        val real = author.post(2)
        val forged = BoardPost(
            real.postID, real.geohash, "forged", real.authorSigningKey, real.authorNickname,
            real.createdAtMs, real.expiresAtMs, real.flags, real.signature
        )
        store.offer(author.post(1, content = "short", expiresAtMs = NOW_MS + HOUR_MS))
        store.offer(forged)
        store.offer(author.post(3, content = "intact"))
        scheduler.advanceUntilIdle()
        nowMs += HOUR_MS

        assertEquals(listOf("intact"), openStore().contents())
    }

    @Test
    fun `an unreadable file is treated as empty`() {
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))

        val store = openStore()

        assertTrue(store.posts.value.isEmpty())
        assertEquals(ACCEPTED, store.offer(author.post(1)))
    }

    @Test
    fun `wiping clears memory at once and deletes the file`() {
        val store = openStore()
        store.offer(author.post(1))
        scheduler.advanceUntilIdle()
        assertTrue(file.exists())

        store.wipe()

        assertTrue(store.posts.value.isEmpty())
        assertTrue(store.syncCandidates().isEmpty())
        scheduler.advanceUntilIdle()
        assertFalse(file.exists())
    }

    @Test
    fun `wiping before the saved notices are read does not bring them back`() {
        openStore().offer(author.post(1))
        scheduler.advanceUntilIdle()

        val store = openStore(awaitLoad = false)
        store.wipe()
        scheduler.advanceUntilIdle()

        assertTrue(store.posts.value.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun `non-orphan deletions are capped per author and overall in FIFO order`() {
        val store = openStore()
        (1..10).forEach {
            store.offer(author.post(it, expiresAtMs = NOW_MS + 7 * DAY_MS))
            store.offer(author.tombstone(it))
        }
        store.offer(author.post(11, expiresAtMs = NOW_MS + HOUR_MS))
        store.offer(author.tombstone(11))

        assertEquals(BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR, store.syncCandidates().size)
        assertEquals("Short-lived deletion stays", REJECTED, store.offer(author.post(11, expiresAtMs = NOW_MS + HOUR_MS)))
        assertEquals("Oldest deletion was evicted first", ACCEPTED, store.offer(author.post(1, expiresAtMs = NOW_MS + 7 * DAY_MS)))

        repeat(110) {
            val writer = TestAuthor(it % 25 + 10)
            store.offer(writer.post(200 + it))
            store.offer(writer.tombstone(200 + it))
        }
        assertEquals(
            BoardStore.MAX_NON_ORPHAN_TOMBSTONES,
            store.syncCandidates().count { BoardWire.decode(it.payload) is BoardTombstone }
        )
    }

    @Test
    fun `non-orphan churn and orphan floods keep separate budgets`() {
        val store = openStore()
        repeat(BoardStore.MAX_ORPHAN_TOMBSTONES) {
            store.offer(TestAuthor(it % 25 + 10).tombstone(500 + it))
        }
        repeat(BoardStore.MAX_NON_ORPHAN_TOMBSTONES + 10) {
            val writer = TestAuthor(it % 25 + 40)
            store.offer(writer.post(700 + it))
            store.offer(writer.tombstone(700 + it))
        }

        assertEquals(
            BoardStore.MAX_ORPHAN_TOMBSTONES + BoardStore.MAX_NON_ORPHAN_TOMBSTONES,
            store.syncCandidates().size
        )
        assertEquals("Orphan slot was not starved", REJECTED, store.offer(TestAuthor(10).post(500)))

        repeat(50) { store.offer(TestAuthor(it % 10 + 80).tombstone(900 + it)) }
        assertEquals("Non-orphan slot was not starved", REJECTED, store.offer(TestAuthor(50).post(710)))
    }

    @Test
    fun `non-orphan limits persist across restart and keep newer startup deletions`() {
        val before = openStore()
        (1..10).forEach {
            before.offer(author.post(it))
            before.offer(author.tombstone(it))
        }
        before.offer(other.post(20))
        scheduler.advanceUntilIdle()

        val after = openStore(awaitLoad = false)
        after.offer(other.tombstone(20))
        after.offer(author.post(11))
        after.offer(author.tombstone(11))
        scheduler.advanceUntilIdle()

        assertTrue("Startup deletion suppresses saved post", after.posts.value.isEmpty())
        val authorTombstones = after.syncCandidates().count {
            val wire = BoardWire.decode(it.payload)
            wire is BoardTombstone && wire.isBy(author.publicKey)
        }
        assertEquals(BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR, authorTombstones)
        assertEquals("Newer startup deletion survives load merge", REJECTED, after.offer(author.post(11)))
        assertEquals("Oldest saved deletion was evicted first", ACCEPTED, after.offer(author.post(1)))
    }

    @Test
    fun `load preserves a longer-lived startup duplicate tombstone across restarts`() {
        val before = openStore()
        before.offer(author.tombstone(1, deletedAtMs = NOW_MS - 5 * DAY_MS))
        before.offer(other.tombstone(2, deletedAtMs = NOW_MS))
        scheduler.advanceUntilIdle()

        val after = openStore(awaitLoad = false)
        val newer = author.tombstone(1, deletedAtMs = NOW_MS)
        after.offer(newer)
        after.offer(other.tombstone(2, deletedAtMs = NOW_MS - 5 * DAY_MS))
        scheduler.advanceUntilIdle()

        assertTrue(after.syncCandidates().any { it.payload.contentEquals(newer.encode()) })
        nowMs += 2 * DAY_MS
        val stillLive = author.post(1, expiresAtMs = NOW_MS + 5 * DAY_MS)
        assertEquals(REJECTED, after.offer(stillLive))
        assertEquals(REJECTED, openStore().offer(stillLive))
        assertEquals(REJECTED, after.offer(other.post(2, expiresAtMs = NOW_MS + 5 * DAY_MS)))
    }

    @Test
    fun `load keeps saved non-orphan expiry and FIFO order on startup orphan echo`() {
        val before = openStore()
        before.offer(other.post(100, expiresAtMs = NOW_MS + HOUR_MS))
        before.offer(other.tombstone(100))
        (1..BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR).forEach {
            before.offer(author.post(it))
            before.offer(author.tombstone(it))
        }
        (21 until 21 + BoardStore.MAX_ORPHAN_TOMBSTONES_PER_AUTHOR).forEach { before.offer(author.tombstone(it)) }
        scheduler.advanceUntilIdle()

        val after = openStore(awaitLoad = false)
        after.offer(other.tombstone(100))
        after.offer(author.tombstone(1))
        after.offer(author.post(11))
        after.offer(author.tombstone(11))
        scheduler.advanceUntilIdle()

        assertEquals("Newer saved deletion stays ahead in FIFO", REJECTED, after.offer(author.post(2)))
        assertEquals("Oldest echoed deletion was evicted first", ACCEPTED, after.offer(author.post(1)))
        assertEquals("Saved orphan was not evicted", REJECTED, after.offer(author.post(21)))
        assertEquals("Saved non-orphan still suppresses notice before expiry", REJECTED, after.offer(other.post(100, expiresAtMs = NOW_MS + HOUR_MS)))

        nowMs += HOUR_MS
        assertTrue(
            "Saved 1-hour non-orphan expires on schedule",
            after.syncCandidates().none { (BoardWire.decode(it.payload) as? BoardTombstone)?.isBy(other.publicKey) == true }
        )
    }

    @Test
    fun `load promotes saved orphan to non-orphan with post expiry and cap`() {
        val before = openStore()
        (1..BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR).forEach {
            before.offer(author.post(it))
            before.offer(author.tombstone(it))
        }
        before.offer(author.tombstone(11))
        scheduler.advanceUntilIdle()

        val after = openStore(awaitLoad = false)
        after.offer(author.post(11, expiresAtMs = NOW_MS + HOUR_MS))
        after.offer(author.tombstone(11))
        scheduler.advanceUntilIdle()

        assertEquals(BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR, after.syncCandidates().size)

        nowMs += HOUR_MS
        assertEquals("Promoted tombstone expires with its 1-hour post", BoardStore.MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR - 1, after.syncCandidates().size)
        assertEquals("Oldest saved non-orphan was evicted", ACCEPTED, after.offer(author.post(1)))
    }

    @Test
    fun `oversized raw and compressed wire payloads are rejected`() {
        val store = openStore()
        val post = author.post(1)
        val bloatedWire = post.toPacket().copy(
            wirePayload = WirePayload(ByteArray(BoardWire.MAX_PAYLOAD_BYTES + 1), true, post.encode())
        )
        val bloatedPayload = post.toPacket().copy(payload = ByteArray(BoardWire.MAX_PAYLOAD_BYTES + 1))

        assertEquals(REJECTED, store.ingest(post, bloatedWire))
        assertEquals(REJECTED, store.ingest(post, bloatedPayload))
        assertTrue(store.syncCandidates().isEmpty())
    }

    @Test
    fun `oversized notices file streams valid prefix, skips oversized entries, and stops on truncated framing`() {
        file.parentFile!!.mkdirs()
        fun writeEntries(vararg entries: ByteArray, trailingTruncated: Boolean = false) {
            DataOutputStream(FileOutputStream(file)).use { output ->
                output.writeInt(0x42434E42)
                output.writeByte(1)
                for (bytes in entries) {
                    output.writeLong(NOW_MS + DAY_MS)
                    output.writeBoolean(false)
                    output.writeInt(bytes.size)
                    output.write(bytes)
                }
                if (trailingTruncated) {
                    output.writeLong(NOW_MS + DAY_MS)
                    output.writeBoolean(false)
                    output.writeInt(100)
                    output.write(ByteArray(4))
                }
            }
        }

        val valid = author.post(1).toPacket().toBinaryData(padding = false)!!
        val filler = ByteArray(BoardStore.MAX_ENTRY_BYTES)
        writeEntries(valid, *Array(1100) { filler })
        assertTrue(file.length() > BoardStore.MAX_FILE_BYTES)
        val recovered = openStore()
        assertEquals(listOf("Notice 1"), recovered.contents())
        assertTrue(file.length() <= BoardStore.MAX_FILE_BYTES)

        writeEntries(
            author.post(2).toPacket().toBinaryData(padding = false)!!,
            ByteArray(BoardStore.MAX_ENTRY_BYTES + 1),
            author.post(3).toPacket().toBinaryData(padding = false)!!,
            trailingTruncated = true
        )
        assertEquals(listOf("Notice 2", "Notice 3"), openStore().contents())
    }

    private fun openStore(awaitLoad: Boolean = true): BoardStore =
        BoardStore(file, { nowMs }, CoroutineScope(StandardTestDispatcher(scheduler)))
            .also { if (awaitLoad) scheduler.advanceUntilIdle() }

    private fun BoardStore.offer(wire: BoardWire) = ingest(wire, wire.toPacket())
    private fun BoardStore.contents() = posts.value.map { it.content }
}
