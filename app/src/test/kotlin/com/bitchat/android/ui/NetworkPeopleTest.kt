package com.bitchat.android.ui

import com.bitchat.android.ui.people.NetworkPerson
import com.bitchat.android.ui.people.arrangeNetworkPeople
import com.bitchat.android.ui.people.groupAvatarMembers
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.ui.theme.DarkPaperPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPeopleTest {
    @Test
    fun `favorites are kept apart from the crowd, those in range first`() {
        val people = arrangeNetworkPeople(
            listOf(
                person("1", "zoe"),
                person("2", "Bob"),
                person("3", "away", isFavorite = true, isConnected = false),
                person("4", "here", isFavorite = true)
            )
        )

        assertEquals(listOf("here", "away"), people.favorites.map { it.displayName })
        assertEquals(listOf("Bob", "zoe"), people.others.map { it.displayName })
    }

    @Test
    fun `only a shared nickname gets a suffix`() {
        val others = arrangeNetworkPeople(
            listOf(
                person("aaaa000000000000", "sam"),
                person("bbbb000000000000", "Sam"),
                person("cccc000000000000", "kim")
            )
        ).others.associateBy { it.peerID.take(4) }

        assertTrue(others.getValue("cccc").suffix.isEmpty())
        assertTrue(others.getValue("aaaa").suffix.isNotEmpty())
        assertNotEquals(others.getValue("aaaa").suffix, others.getValue("bbbb").suffix)
    }

    @Test
    fun `avatar initial keeps an emoji whole`() {
        assertEquals("A", avatarInitial("alice"))
        assertEquals("👩‍🚀", avatarInitial("👩‍🚀 crew"))
    }

    @Test
    fun `group avatar shows the others before us`() {
        fun member(name: String, digit: String) = GroupMember(digit.repeat(64), ByteArray(32), name)
        val members = listOf(member("me", "a"), member("mara", "b"), member("sol", "c"))
        val palette = DarkPaperPalette

        val shown = groupAvatarMembers(members, "a".repeat(64), palette)

        assertEquals(listOf("mara", "sol", "me"), shown.map { it.name })
        assertEquals(palette.accentOrange, shown.last().color)
    }

    private fun person(
        peerID: String,
        name: String,
        isFavorite: Boolean = false,
        isConnected: Boolean = true
    ) = NetworkPerson(peerID, name, isConnected, isFavorite)
}
