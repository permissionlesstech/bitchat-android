package com.bitchat.android.groups

import com.bitchat.android.features.voice.GroupVoiceRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupVoiceTest {
    private val alice = TestPerson(1)
    private val bob = TestPerson(2)
    private val carol = TestPerson(3)
    private val dave = TestPerson(4)
    private val group = group(alice, bob, carol)

    @Test
    fun `only members who are not blocked may speak into a group`() {
        fun route(speaker: TestPerson, blocked: TestPerson? = null, id: ByteArray = group.groupID) =
            GroupVoice.route(listOf(group), id, speaker.fingerprint) { it == blocked?.fingerprint }

        assertEquals(GroupVoiceRoute(group.peerID, "Trip", bob.nickname), route(bob))
        assertNull(route(dave))
        assertNull(route(bob, blocked = bob))
        assertNull(route(bob, id = ByteArray(16)))
    }

    @Test
    fun `other members in range hear us`() {
        val inRange = mapOf(alice.fingerprint to "a", bob.fingerprint to "b", dave.fingerprint to "d")
        assertEquals(
            mapOf(bob.fingerprint to "b"),
            GroupVoice.listeners(group, alice.fingerprint, inRange::get)
        )
    }

    @Test
    fun `internet listener counts respect relay state, routes and mesh presence`() {
        val routedGroup = BitchatGroup(
            groupID = ByteArray(16) { 7 },
            name = "Trip",
            epoch = 1,
            members = listOf(
                alice.member(withRoute = true),
                bob.member(withRoute = true),
                carol.member(withRoute = false),
                dave.member(withRoute = true)
            ),
            creatorFingerprint = alice.fingerprint
        )
        val inRange = mapOf(bob.fingerprint to "b")
        val nostrPubkey: (GroupMember) -> String? = { it.nostrPubkeyHex }

        assertEquals(
            0,
            GroupVoice.internetListenerCount(
                routedGroup, alice.fingerprint, isNostrConnected = false, nostrPubkey
            )
        )
        assertEquals(
            0,
            GroupVoice.internetOnlyListenerCount(
                routedGroup, alice.fingerprint, isNostrConnected = false, nostrPubkey, inRange::get
            )
        )
        // Bob and Dave have Nostr routes; Alice (self) and Carol (no route) are excluded.
        assertEquals(
            2,
            GroupVoice.internetListenerCount(
                routedGroup, alice.fingerprint, isNostrConnected = true, nostrPubkey
            )
        )
        // Bob is on mesh, so only Dave is internet-only.
        assertEquals(
            1,
            GroupVoice.internetOnlyListenerCount(
                routedGroup, alice.fingerprint, isNostrConnected = true, nostrPubkey, inRange::get
            )
        )
    }

    @Test
    fun `a hold reaches each listener until they are removed or we leave`() {
        var current: BitchatGroup? = group
        val sent = mutableListOf<Pair<String, ByteArray>>()
        val target = GroupLiveVoiceTarget(
            group.groupID,
            listeners = mapOf(bob.fingerprint to "b", carol.fingerprint to "c"),
            currentGroup = { current },
            sendFrame = { peerID, packet -> sent += peerID to packet }
        )
        fun heardBy(): List<String> {
            sent.clear()
            target.send(byteArrayOf(1))
            return sent.map { it.first }
        }

        assertArrayEquals(group.groupID, target.groupID)
        assertEquals(listOf("b", "c"), heardBy())
        assertArrayEquals(byteArrayOf(1), sent.first().second)
        current = group(alice, bob)
        assertEquals(listOf("b"), heardBy())
        current = null
        assertTrue(heardBy().isEmpty())
    }

    private fun group(vararg members: TestPerson) = BitchatGroup(
        groupID = ByteArray(16) { 7 },
        name = "Trip",
        epoch = 1,
        members = members.map { it.member() },
        creatorFingerprint = alice.fingerprint
    )
}
