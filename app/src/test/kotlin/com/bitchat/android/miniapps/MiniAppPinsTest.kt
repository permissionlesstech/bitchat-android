package com.bitchat.android.miniapps

import com.bitchat.android.model.MiniAppInvite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppPinsTest {
    private val files = MemoryFiles()
    private var nowMs = 1_700_000_000_000L
    private fun pins(files: MiniAppFiles = this.files) = MiniAppPins(files) { nowMs }

    private fun invite(title: String): MiniAppInvite =
        requireNotNull(MiniAppPackage.ofHtml("<!doctype html><title>$title</title>".toByteArray())).invite(ByteArray(16))

    private fun MiniAppPins.name(conversationID: String) =
        pins.value[conversationID]?.let { MiniAppInvite.parse(it.invite)?.name }

    @Test
    fun `the app of a deleted chat only comes back when the chat does`() {
        val pins = pins().apply {
            pin("a", invite("Chess"), host = null)
            setDeleted("a", true)
        }
        assertNull(pins.pins.value["a"])
        assertNull("killed before Undo went away", pins().also { it.load() }.pins.value["a"])
        pins.setDeleted("a", false)
        assertEquals("Chess", pins.name("a"))
        pins.setDeleted("a", true)
        pins.forget("a")
        pins.setDeleted("a", false)
        assertNull(pins.pins.value["a"])
    }

    @Test
    fun `the app opened last is pinned, one for each chat`() {
        val pins = pins()
        pins.pin("a", invite("Chess"), host = null)
        pins.pin("b", invite("Vote"), host = "0011223344556677")
        pins.pin("a", invite("Doodle"), host = null)
        assertEquals("Doodle", pins.name("a"))
        assertEquals("Vote", pins.name("b"))
        assertEquals("0011223344556677", pins.pins.value.getValue("b").host)
    }

    @Test
    fun `a pinned app is still there after a restart, and a closed one is not`() {
        pins().apply {
            pin("a", invite("Chess"), host = null)
            pin("b", invite("Vote"), host = "0011223344556677")
            unpin("a")
        }
        val restarted = pins().also { assertTrue(it.load()) }
        assertNull(restarted.pins.value["a"])
        assertEquals("Vote", restarted.name("b"))
        assertEquals("0011223344556677", restarted.pins.value.getValue("b").host)
    }

    @Test
    fun `what cannot be read at first is neither lost nor brought back once closed`() {
        pins().apply {
            pin("a", invite("Chess"), host = null)
            pin("b", invite("Vote"), host = null)
        }
        var isLocked = true
        val locked = object : MiniAppFiles by files {
            override fun load(name: String) = if (isLocked) null else files.load(name)
        }
        val pins = pins(locked)
        assertFalse(pins.load())
        pins.unpin("a")
        pins.pin("c", invite("Doodle"), host = null)
        isLocked = false
        assertTrue(pins.load())
        assertEquals(setOf("b", "c"), pins.pins.value.keys)
        assertEquals(setOf("b", "c"), pins().also { it.load() }.pins.value.keys)
    }

    @Test
    fun `an app that nobody opened for a month is not pinned any more`() {
        pins().pin("a", invite("Chess"), host = null)
        nowMs += 31 * 24 * 60 * 60 * 1000L
        assertTrue(pins().also { it.load() }.pins.value.isEmpty())
    }

    @Test
    fun `a wipe leaves nothing behind`() {
        val pins = pins()
        pins.pin("a", invite("Chess"), host = null)
        pins.wipe()
        assertTrue(pins.pins.value.isEmpty())
        assertTrue(files.names().isEmpty())
    }
}
