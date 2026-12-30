package com.bitchat.android.nostr.geohash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class GeohashActivityWithinTest {

    private fun channel(geohash: String, people: Int, messages: Int, at: Long = 100L) = GeohashChannelActivity(
        geohash = geohash,
        latitude = 10.0,
        longitude = 10.0,
        online = people,
        chatters = if (messages > 0) 1 else 0,
        messages = messages,
        people = people,
        lastActiveAt = at
    )

    private fun snapshot(vararg channels: GeohashChannelActivity) =
        GeohashActivitySnapshot(channels.toList(), totalOnline = 0, activeChats = 0)

    @Test
    fun `a quiet region counts the busy city inside it`() {
        val city = channel("s0d", people = 64, messages = 58, at = 200L)
        val within = snapshot(city).activityWithin("s0")!!

        assertEquals("s0", within.geohash)
        assertEquals(58, within.messages)
        assertEquals(64, within.people)
        assertEquals(200L, within.lastActiveAt)
    }

    @Test
    fun `messages add up while people are not counted twice across levels`() {
        val region = channel("s0", people = 5, messages = 2)
        val cityA = channel("s0d", people = 3, messages = 4)
        val cityB = channel("s0e", people = 4, messages = 6)
        val within = snapshot(region, cityA, cityB).activityWithin("s0")!!

        assertEquals(12, within.messages)
        // Busiest level: the two cities hold 7 people, the region heartbeat 5.
        assertEquals(7, within.people)
    }

    @Test
    fun `a channel with nothing inside it is returned as it is`() {
        val only = channel("s0d", people = 2, messages = 1)
        assertSame(only, snapshot(only).activityWithin("s0d"))
    }

    @Test
    fun `neighbours and an empty selection count for nothing`() {
        val neighbour = channel("s1d", people = 9, messages = 9)
        assertNull(snapshot(neighbour).activityWithin("s0"))
        assertNull(snapshot(neighbour).activityWithin(""))
    }
}
