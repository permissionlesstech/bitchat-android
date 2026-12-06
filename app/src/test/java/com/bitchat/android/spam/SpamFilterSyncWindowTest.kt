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
        return filter.check(sender, "m${nextId++}", content, now - (minutesAgo * 60_000).toLong())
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
        assertTrue(SpamFilterConfig().maxBackdateMs >= 6 * 60 * 60 * 1000L)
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
    fun `the same phrase from four people hours apart is shown`() {
        val verdicts = listOf(300.0, 240.0, 180.0, 120.0).mapIndexed { i, ago ->
            send("good morning everyone, how is it going", sender = "mesh:person$i", minutesAgo = ago)
        }
        assertTrue(verdicts.all { it == SpamVerdict.ALLOWED })
    }

    @Test
    fun `geohash judged time is clamped into the last hour`() {
        val nowMs = 2_000_000_000L
        val hour = SpamFilterConfig.GEOHASH_MAX_BACKDATE_MS
        assertEquals(60 * 60 * 1000L, hour)
        assertEquals(nowMs - hour, SpamFilterConfig.geohashJudgedTimeMs(nowMs - 3 * hour, nowMs))
        assertEquals(nowMs - 600_000L, SpamFilterConfig.geohashJudgedTimeMs(nowMs - 600_000L, nowMs))
        assertEquals(nowMs, SpamFilterConfig.geohashJudgedTimeMs(nowMs + 600_000L, nowMs))
    }
}
