package com.bitchat.android.ui.notices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class NoticeMemoryTest {
    private val disk = TestDisk()

    @Test
    fun `what was seen, hidden and learned is still known after a restart`() {
        val seen = notice(post(1))
        val hidden = notice(post(2))
        disk.open().apply {
            markSeen(listOf(seen))
            hide(hidden)
            rememberAuthors(mapOf("aa" to fingerprint(2)))
        }

        val contents = disk.open().contents.value
        assertEquals(setOf(seen.id), contents.seen.keys)
        assertEquals(setOf(hidden.id), contents.hidden.keys)
        assertEquals(mapOf("aa" to fingerprint(2)), contents.authors)
    }

    @Test
    fun `a notice is forgotten once it has expired`() {
        val memory = disk.open()
        memory.markSeen(listOf(notice(post(1, expiresAtMs = NOW_MS + HOUR_MS))))
        disk.nowMs = NOW_MS + 2 * HOUR_MS
        val later = notice(post(2, expiresAtMs = NOW_MS + 3 * HOUR_MS))
        memory.markSeen(listOf(later))

        assertEquals(setOf(later.id), memory.contents.value.seen.keys)
    }

    @Test
    fun `nothing is written when nothing changed`() {
        val memory = disk.open()
        repeat(2) { memory.rememberAuthors(mapOf("aa" to fingerprint(2))) }
        repeat(2) { memory.markSeen(listOf(notice(post(1)))) }

        assertEquals(2, disk.writes)
    }

    @Test
    fun `unreadable or incomplete data starts empty`() {
        assertEquals(NoticeMemory.Contents(), TestDisk("not json").open().contents.value)
        assertEquals(NoticeMemory.Contents(), TestDisk("{}").open().contents.value)
        assertTrue(TestDisk("""{"seen":{"a":1}}""").open().contents.value.hidden.isEmpty())
    }
}
