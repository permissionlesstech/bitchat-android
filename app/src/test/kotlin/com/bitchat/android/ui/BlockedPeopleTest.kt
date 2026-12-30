package com.bitchat.android.ui

import com.bitchat.android.ui.people.BlockedPerson
import com.bitchat.android.ui.people.blockedPeopleFrom
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockedPeopleTest {
    private val alice = "a1".repeat(32)
    private val unnamed = "b2".repeat(32)
    private val aliceKey = "c3".repeat(32)
    private val strangerKey = "d4".repeat(32)
    private val zoeKey = "e5".repeat(32)

    private fun list(fingerprints: Set<String>, pubkeys: Set<String>) = blockedPeopleFrom(
        fingerprints = fingerprints,
        pubkeys = pubkeys,
        pubkeysOf = { if (it == alice) setOf(aliceKey) else emptySet() },
        nameOfFingerprint = { if (it == alice) "alice" else null },
        nameOfPubkey = { if (it == zoeKey) "Zoe" else null }
    )

    @Test
    fun `a person blocked by fingerprint and Nostr key is listed once`() {
        assertEquals(
            listOf(BlockedPerson(fingerprint = alice, pubkey = null, name = "alice")),
            list(setOf(alice), setOf(aliceKey))
        )
    }

    @Test
    fun `a key counts as someone else while the fingerprint is not blocked`() {
        assertEquals(
            listOf(BlockedPerson(fingerprint = null, pubkey = aliceKey, name = null)),
            list(emptySet(), setOf(aliceKey))
        )
    }

    @Test
    fun `people with a name come first, in alphabetical order`() {
        assertEquals(
            listOf(alice, zoeKey, unnamed, strangerKey),
            list(setOf(unnamed, alice), setOf(strangerKey, zoeKey)).map { it.key }
        )
    }

    @Test
    fun `the same identity in another case is listed once`() {
        assertEquals(
            listOf(unnamed, strangerKey),
            list(
                setOf(unnamed, unnamed.uppercase()),
                setOf(strangerKey, strangerKey.uppercase())
            ).map { it.key }
        )
    }
}
