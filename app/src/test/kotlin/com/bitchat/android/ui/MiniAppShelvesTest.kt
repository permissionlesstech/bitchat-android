package com.bitchat.android.ui

import com.bitchat.android.miniapps.LibraryApp
import com.bitchat.android.miniapps.MiniAppManifest
import com.bitchat.android.miniapps.MiniAppShelf
import com.bitchat.android.ui.miniapps.shelvesFor
import org.junit.Assert.assertEquals
import org.junit.Test

class MiniAppShelvesTest {
    private fun app(name: String, shelf: MiniAppShelf?, minPlayers: Int = 1) =
        LibraryApp(name, MiniAppManifest(name, "", "", maxPlayers = 8, minPlayers = minPlayers), shelf)

    private val apps = listOf(
        app("chess", MiniAppShelf.FOR_TWO, 2), app("frog", MiniAppShelf.FOR_GROUPS, 2), app("odd", MiniAppShelf.FOR_GROUPS, 3),
        app("wall", MiniAppShelf.TOGETHER), app("vote", MiniAppShelf.USEFUL, 2), app("added", null)
    )

    private fun named(isGroup: Boolean) = shelvesFor(apps, isGroup).map { (shelf, own) -> shelf to own.map { it.hashHex } }

    @Test
    fun `a private chat shows the games for two first and none that need a third`() {
        assertEquals(
            listOf(
                MiniAppShelf.FOR_TWO to listOf("chess"), MiniAppShelf.TOGETHER to listOf("wall"), MiniAppShelf.USEFUL to listOf("vote"),
                MiniAppShelf.FOR_GROUPS to listOf("frog")
            ),
            named(isGroup = false)
        )
    }

    @Test
    fun `a group shows what is useful to it and the party games first`() {
        assertEquals(
            listOf(
                MiniAppShelf.USEFUL to listOf("vote"), MiniAppShelf.FOR_GROUPS to listOf("frog", "odd"), MiniAppShelf.TOGETHER to listOf("wall"), MiniAppShelf.FOR_TWO to listOf("chess")
            ),
            named(isGroup = true)
        )
    }
}
