package com.bitchat.android.navigation

import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A sheet is a leaf: whatever is pushed while one is on top takes its place. That holds for two
 * taps that land in the same frame as much as for a sheet's own actions.
 */
class AppNavigatorSheetTest {

    private val navigator = AppNavigator()

    private fun stack(): List<NavKey> = navigator.backStack.toList()

    @Test
    fun `a second sheet pushed straight after the first replaces it`() {
        navigator.resetTo(Root)

        navigator.goTo(Sheet("a"))
        navigator.goTo(Sheet("b"))

        assertEquals(listOf(Root, Sheet("b")), stack())
    }

    @Test
    fun `a different kind of sheet replaces the one on top`() {
        navigator.resetTo(Root)
        navigator.goTo(Screen("chat"))

        navigator.goTo(OtherSheet)
        navigator.goTo(Sheet("a"))

        assertEquals(listOf(Root, Screen("chat"), Sheet("a")), stack())
    }

    @Test
    fun `a screen pushed while a sheet is on top takes the sheet's place`() {
        navigator.resetTo(Root)
        navigator.goTo(Screen("chat"))
        navigator.goTo(Sheet("a"))

        navigator.goTo(Screen("verification"))

        assertEquals(listOf(Root, Screen("chat"), Screen("verification")), stack())
        assertTrue("Back returns to the screen the sheet was over", navigator.goBack())
        assertEquals(listOf(Root, Screen("chat")), stack())
    }

    @Test
    fun `a sheet still opens over a full screen`() {
        navigator.resetTo(Root)
        navigator.goTo(Screen("chat"))

        navigator.goTo(Sheet("a"))

        assertEquals(listOf(Root, Screen("chat"), Sheet("a")), stack())
    }

    @Test
    fun `screens still stack on screens`() {
        navigator.resetTo(Root)

        navigator.goTo(Screen("list"))
        navigator.goTo(Screen("chat"))

        assertEquals(listOf(Root, Screen("list"), Screen("chat")), stack())
    }

    @Test
    fun `the same sheet pushed twice is on the stack once`() {
        navigator.resetTo(Root)

        navigator.goTo(Sheet("a"))
        navigator.goTo(Sheet("a"))

        assertEquals(listOf(Root, Sheet("a")), stack())
    }

    @Test
    fun `a screen pushed from a sheet over the same screen leaves that screen once`() {
        navigator.resetTo(Root)
        navigator.goTo(Screen("chat"))
        navigator.goTo(Sheet("a"))

        navigator.goTo(Screen("chat"))

        assertEquals(listOf(Root, Screen("chat")), stack())
    }

    private data object Root : NavKey
    private data class Screen(val name: String) : NavKey
    private data class Sheet(val name: String) : SheetRoute
    private data object OtherSheet : SheetRoute
}
