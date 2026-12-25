package com.bitchat.android.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeerNicknameTest {
    @Test
    fun `a name with something to see is only trimmed`() {
        assertEquals("alice", PeerNickname.clean("  alice\n"))
        assertEquals("a b", PeerNickname.clean("a b"))
        assertEquals("😀", PeerNickname.clean("😀"))
        // A joined emoji and a right-to-left name keep their formatting characters.
        assertEquals("👩‍🚀", PeerNickname.clean("👩‍🚀"))
        assertEquals("‏שלום", PeerNickname.clean("‏שלום"))
    }

    @Test
    fun `a name with nothing to see is none`() {
        listOf(null, "", "   ", "\t\n", " ", "​", "​ ⁠", "‮", "\u0000")
            .forEach { assertNull(PeerNickname.clean(it)) }
    }

    @Test
    fun `someone without a name is called after their ID`() {
        assertEquals("anonabcd", PeerNickname.orAnonymous(" ​", "abcdef0123456789"))
        assertEquals("alice", PeerNickname.orAnonymous("alice", "abcdef0123456789"))
    }
}
