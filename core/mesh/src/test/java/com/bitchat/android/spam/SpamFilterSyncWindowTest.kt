package com.bitchat.android.spam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mesh sync can deliver public messages hours old, so the filter must judge that history on its
 * own timestamps, not as one burst.
 */
class SpamFilterSyncWindowTest {

    private var now = 2_000_000_000L
    private var nextId = 0
    private val filter = SpamFilter(clock = { now })

    private fun send(content: String, sender: String = "mesh:alice", minutesAgo: Double): SpamVerdict {
        // A sync response arrives as one burst, 100 ms apart.
        now += 100
        return filter.check(
            sender, "m${nextId++}", content, now - (minutesAgo * 60_000).toLong(), mayBeSyncedHistory = true
        )
    }

    /** Distinct lines, so only the rule under test can fire. */
    private val lines = listOf(
        "anyone near the north gate right now",
        "the coffee truck by stage two is open again",
        "lost a blue jacket somewhere near the food court",
        "battery at ten percent, heading to the charging tent",
        "rain is starting, bring a poncho if you have one",
        "who is going to the late set tonight",
        "the shuttle back to town leaves every half hour",
        "found some keys on a red lanyard, at the info desk",
        "water refill station near camp b is working",
        "great show, the drummer was amazing",
        "meeting my friends by the big tree at six",
        "toilets near the east field are way less busy",
        "does anyone have a spare phone cable",
        "wifi is dead but this mesh thing works fine",
        "sunset from the hill is really worth the walk"
    )

    @Test
    fun `trust window covers six hours of mesh history`() {
        assertTrue(SpamFilterConfig().syncedHistoryBackdateMs >= 6 * 60 * 60 * 1000L)
    }

    @Test
    fun `synced history up to six hours old is shown`() {
        // 15 lines, one every 20 minutes, from 350 to 70 minutes ago.
        val verdicts = lines.indices.map { send(lines[it], minutesAgo = 350.0 - it * 20) }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `a burst inside old history is still rate limited`() {
        // 10 lines sent within 9 seconds, three hours ago.
        val verdicts = (0 until 10).map { send(lines[it], minutesAgo = 180.0 - it * 0.015) }
        assertEquals(6, verdicts.count { it == SpamVerdict.ALLOWED })
        assertEquals(4, verdicts.count { it == SpamVerdict.MESSAGE_RATE })
    }

    @Test
    fun `history older than the window is still clamped`() {
        // 10 lines from 16 to 7 hours ago: all land at the window's edge.
        val verdicts = (0 until 10).map { send(lines[it], minutesAgo = (16 - it) * 60.0) }
        assertEquals(6, verdicts.count { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `long posts hours apart are shown`() {
        fun long(seed: Int) = (0 until 10).joinToString(". ") { lines[(seed + it) % lines.size] }
        val verdicts = listOf(300.0, 200.0, 100.0).mapIndexed { i, ago ->
            send(long(i * 5), sender = "mesh:bob", minutesAgo = ago)
        }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `a question repeated hours apart is shown`() {
        val verdicts = listOf(300.0, 200.0, 100.0).map {
            send("is anyone around the camp tonight", sender = "mesh:carol", minutesAgo = it)
        }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `made-up times do not let one text through again and again`() {
        // 25 copies in one burst, each claiming to be 11 minutes after the last.
        val copies = (0 until 25).map {
            send("is anyone around the camp tonight${"!".repeat(it % 3)}", minutesAgo = 350.0 - it * 11)
        }
        assertEquals(3, copies.count { it == SpamVerdict.ALLOWED })
        assertTrue(copies.drop(3).all { it == SpamVerdict.REPEATED_MESSAGE })
        // Their other messages are still shown.
        assertEquals(SpamVerdict.ALLOWED, send(lines[0], minutesAgo = 70.0))
    }

    @Test
    fun `the same phrase from four people hours apart is shown`() {
        val verdicts = listOf(300.0, 240.0, 180.0, 120.0).mapIndexed { i, ago ->
            send("good morning everyone, how is it going", sender = "mesh:person$i", minutesAgo = ago)
        }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }

    /** Unrelated made-up words, so no two lines are near-copies. */
    private fun prose(count: Int): List<String> {
        val random = kotlin.random.Random(7)
        return List(count) {
            buildString {
                while (length < 40) {
                    if (isNotEmpty()) append(' ')
                    repeat(random.nextInt(2, 8)) { append('a' + random.nextInt(26)) }
                }
            }.take(40)
        }
    }

    @Test
    fun `synced history is capped per sender on arrival`() {
        val lines = prose(80)
        // 40 lines per sender, one every 7 minutes, from 350 to 77 minutes ago, in one burst.
        val alice = (0 until 40).map { send(lines[it], minutesAgo = 350.0 - it * 7) }
        val bob = (0 until 40).map { send(lines[40 + it], sender = "mesh:bob", minutesAgo = 350.0 - it * 7) }
        assertEquals(30, alice.count { it == SpamVerdict.ALLOWED })
        assertTrue(alice.takeLast(10).all { it == SpamVerdict.MESSAGE_RATE })
        assertEquals(30, bob.count { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `a sender who backdates gains little over the live rate`() {
        val lines = prose(600)
        // One message per second for 10 minutes, each claiming to be 10 s after the last,
        // starting 6 hours back: on message time alone, every one would pass.
        val start = now - 6 * 60 * 60 * 1000L + 60_000L
        var allowed = 0
        lines.forEachIndexed { i, line ->
            now += 1_000L
            if (
                filter.check(
                    "mesh:mallory", "b$i", line, start + i * 10_000L, mayBeSyncedHistory = true
                ) == SpamVerdict.ALLOWED
            ) allowed++
        }
        // 30 at once, then 30 every 10 minutes: about 60, close to the live 6 + 60.
        assertTrue("allowed=$allowed", allowed in 55..61)
    }

    @Test
    fun `the archive filter does not cap what was synced before`() {
        val archive = SpamFilter(SpamFilterConfig(maxBackdateMs = 6 * 60 * 60 * 1000L), clock = { now })
        val verdicts = prose(40).mapIndexed { i, line ->
            archive.check("mesh:alice", "a$i", line, now - (350 - i * 7) * 60_000L)
        }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }
}
