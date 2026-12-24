package com.bitchat.android.chat.command

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.message.MessageGrouping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

class ActionLineTest {
    private fun message(content: String, sender: String = "alice") =
        BitchatMessage(sender = sender, content = content, timestamp = Date(0), senderPeerID = "1111222233334444")

    @Test
    fun `an action loses its asterisks`() {
        assertEquals("alice gives bob a warm hug 🫂", actionLineOf(message("* alice gives bob a warm hug 🫂 *")))
        assertEquals("🫂 alice hugs bob", actionLineOf(message("* 🫂 alice hugs bob *")))
    }

    @Test
    fun `a suffixed sender is recognised by the name they typed`() {
        assertEquals("alice slaps bob around a bit with a large trout 🐟", actionLineOf(message("* alice slaps bob around a bit with a large trout 🐟 *", sender = "alice#ab12")))
    }

    @Test
    fun `nobody can narrate in another person's or the app's name`() {
        assertNull(actionLineOf(message("* bob leaves the group *")))
        assertNull(actionLineOf(message("* Tor is off *")))
        assertNull(actionLineOf(message("* alicent hugs bob *")))
    }

    @Test
    fun `nobody can narrate an announcement of the app by taking a name it starts with`() {
        assertNull(actionLineOf(message("* Tor connected *", sender = "Tor")))
        assertNull(actionLineOf(message("* Tor gives you a new address *", sender = "Tor")))
        assertNull(actionLineOf(message("* alice left the group *")))
        assertNull(actionLineOf(message("* 🫂 alice hugs bob and leaves the group *")))
    }

    @Test
    fun `ordinary text with asterisks stays a bubble`() {
        assertNull(actionLineOf(message("*alice* says hi")))
        assertNull(actionLineOf(message("* alice says hi")))
        assertNull(actionLineOf(message("* *")))
    }

    @Test
    fun `an action is not folded into the run around it`() {
        val before = message("hello")
        val action = message("* 🐟 alice slaps bob around a bit with a large trout *")
        assertFalse(MessageGrouping.shouldGroup(before, action))
        assertFalse(MessageGrouping.shouldGroup(action, before))
    }
}
