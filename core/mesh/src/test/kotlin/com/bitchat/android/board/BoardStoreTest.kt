package com.bitchat.android.board

import com.bitchat.android.board.BoardIngestResult.ACCEPTED
import com.bitchat.android.board.BoardIngestResult.DUPLICATE
import com.bitchat.android.board.BoardIngestResult.REJECTED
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
import java.io.File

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

        // Relayed and limited like any deletion of a notice we do not have.
        (1..6).forEach { assertEquals(ACCEPTED, store.offer(other.tombstone(it))) }
        assertEquals(listOf(post), store.posts.value)
        assertEquals(1 + BoardStore.MAX_ORPHAN_TOMBSTONES_PER_AUTHOR, store.syncCandidates().size)
    }

    @Test
    fun `notices by two authors with the same ID do not affect each other`() {
        val store = openStore()
        assertEquals(ACCEPTED, store.offer(other.post(1, content = "Copied ID")))
        assertEquals(ACCEPTED, store.offer(author.post(1)))
        assertEquals(setOf("Copied ID", "Notice 1"), store.contents().toSet())

        assertEquals(ACCEPTED, store.offer(author.tombstone(1)))
        assertEquals(listOf("Copied ID"), store.contents())
    }

    @Test
    fun `deleted notices with the same ID stay deleted in every order of arrival`() {
        val packets = listOf(author.post(1), author.tombstone(1), other.post(1), other.tombstone(1))
        for (order in packets.permutations()) {
            val store = openStore(awaitLoad = false)
            order.forEach { store.offer(it) }

            val arrived = order.joinToString {
                (if (it.isBy(author.publicKey)) "author's " else "other's ") + it.javaClass.simpleName
            }
            assertEquals(arrived, emptyList<BoardPost>(), store.posts.value)
            assertEquals(arrived, REJECTED, store.offer(author.post(1)))
            assertEquals(arrived, REJECTED, store.offer(other.post(1)))
        }
    }

    @Test
    fun `a deletion survives a restart next to a notice by someone else with the same ID`() {
        val before = openStore()
        before.offer(author.post(1))
        before.offer(author.tombstone(1))
        before.offer(other.post(1, content = "Copied ID"))
        scheduler.advanceUntilIdle()

        val store = openStore()

        assertEquals(listOf("Copied ID"), store.contents())
        assertEquals(REJECTED, store.offer(author.post(1)))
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

    private fun openStore(awaitLoad: Boolean = true): BoardStore =
        BoardStore(file, { nowMs }, CoroutineScope(StandardTestDispatcher(scheduler)))
            .also { if (awaitLoad) scheduler.advanceUntilIdle() }

    private fun BoardStore.offer(wire: BoardWire) = ingest(wire, wire.toPacket())
    private fun BoardStore.contents() = posts.value.map { it.content }

    private fun <T> List<T>.permutations(): List<List<T>> =
        if (isEmpty()) listOf(emptyList())
        else flatMap { first -> (this - first).permutations().map { listOf(first) + it } }
}
