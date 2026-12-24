package com.bitchat.android.ui.notices

import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.util.toHexString
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

class NoticeAuthorsTest {
    private val alice = 2
    private val peers = mutableMapOf<String, PeerInfo>()
    private val proven = mutableMapOf<String, ByteArray>()
    private val mesh = mock<MeshService> {
        on { getPeerNicknames() } doAnswer { peers.mapValues { it.value.nickname } }
        on { getPeerInfo(any()) } doAnswer { peers[it.getArgument(0)] }
    }
    private val authors = NoticeAuthors({ mesh }, proven::get, TestDisk().open())
    private val aliceKey = signingKey(alice).toHexString()

    /** [person] is in range and announces [signingKey]. */
    private fun announce(person: Int, signingKey: ByteArray = signingKey(person), isVerified: Boolean = true) {
        peers["$person"] = PeerInfo(
            id = "$person", nickname = "tester", isConnected = true, isDirectConnection = true,
            noisePublicKey = noiseKey(person), signingPublicKey = signingKey, isVerifiedNickname = true, lastSeen = 0,
            hasVerifiedAnnouncement = isVerified
        )
    }

    private fun find(blocked: Set<String> = emptySet()) = authors.find(listOf(post(1, author = alice)), blocked)

    @Test
    fun `an author in range is known, and still is after leaving`() {
        assertEquals(emptyMap<String, String>(), find())

        announce(alice)
        announce(3)
        assertEquals(mapOf(aliceKey to fingerprint(alice)), find())

        peers.clear()
        assertEquals(mapOf(aliceKey to fingerprint(alice)), find())
    }

    @Test
    fun `an announcement whose signature was not checked says nothing`() {
        announce(alice, isVerified = false)

        assertEquals(emptyMap<String, String>(), find())
    }

    @Test
    fun `an announcement cannot pin a notice on someone who proved to have another key`() {
        proven[fingerprint(3)] = signingKey(3)
        announce(3, signingKey = signingKey(alice))

        assertEquals(emptyMap<String, String>(), find())
    }

    @Test
    fun `someone blocked is known by their proven key without being in range`() {
        proven[fingerprint(alice)] = signingKey(alice)

        assertEquals(mapOf(aliceKey to fingerprint(alice)), find(blocked = setOf(fingerprint(alice))))
    }
}
