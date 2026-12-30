package com.bitchat.android.groups

import com.bitchat.android.miniapps.MiniAppEntry
import com.bitchat.android.miniapps.MiniAppFrame
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mini app frames inside encrypted group messages: fields `0x10` and `0x11`. */
class MiniAppGroupMessageTest {
    private val network = TestNetwork()
    private val alice = network.phone(1)
    private val bob = network.phone(2)
    private val frame = byteArrayOf(1, 2, 3)
    private val far = mutableListOf<String>()

    private fun group(): String {
        alice.knows(bob)
        bob.knows(alice)
        network.link(alice, bob)
        alice.coordinator.createGroup("Crew", listOf(bob.person.fingerprint))
        network.run()
        return alice.group.peerID
    }

    @Test
    fun `a frame reaches the app of each member and never the chat`() {
        val id = group()
        assertTrue(alice.coordinator.sendAppFrame(id, frame, onlyTo = null, live = true, sendFar = far::add))
        network.run()
        val received = bob.environment.appFrames.single()
        assertEquals(id to alice.person.fingerprint, received.first)
        assertArrayEquals(frame, received.second)
        assertEquals(emptyList<String>(), bob.texts(id))
        assertEquals("kept by no gossip cache", false, alice.environment.gossipRecorded.last())
        assertTrue(GroupMessageEnvelope.decode(alice.environment.broadcasts.last())!!.isSilentTelemetry)
    }

    @Test
    fun `a frame goes over relays only to those out of range, and a live one never`() {
        val id = group()
        network.connectRelays(alice)
        network.connectRelays(bob)
        alice.coordinator.sendAppFrame(id, frame, onlyTo = null, live = false, sendFar = far::add)
        assertEquals(emptyList<String>(), far)
        network.unlink(alice, bob)
        assertEquals(false, alice.coordinator.sendAppFrame(id, frame, onlyTo = null, live = true, sendFar = far::add))
        assertEquals(emptyList<String>(), far)
        alice.environment.favorites += bob.person.fingerprint
        assertTrue(alice.coordinator.sendAppFrame(id, frame, onlyTo = null, live = false, sendFar = far::add))
        assertEquals(listOf(bob.person.fingerprint), far)
    }

    @Test
    fun `a recorded frame does not count again`() {
        val id = group()
        val gone = MiniAppFrame(ByteArray(16), MiniAppFrame.Body.Gone).encode()
        alice.coordinator.sendAppFrame(id, gone, onlyTo = null, live = false, sendFar = far::add)
        network.run()
        assertEquals(1, bob.environment.appFrames.size)
        val recorded = alice.environment.broadcasts.last()
        bob.coordinator.onMessage(recorded, viaNostr = false)
        assertEquals("sent again", 1, bob.environment.appFrames.size)
        bob.restart()
        network.advance(11 * 60_000)
        bob.coordinator.onMessage(recorded, viaNostr = false)
        assertEquals("sent again much later", 1, bob.environment.appFrames.size)
    }

    @Test
    fun `what was said hours ago still arrives`() {
        val id = group()
        network.lossyLinks += bob
        val said = MiniAppFrame(ByteArray(16), MiniAppFrame.Body.Data(listOf(MiniAppEntry(1, 1, "1".toByteArray())))).encode()
        alice.coordinator.sendAppFrame(id, said, onlyTo = null, live = false, sendFar = far::add)
        network.advance(3 * 60 * 60_000)
        bob.coordinator.onMessage(alice.environment.broadcasts.last(), viaNostr = true)
        assertArrayEquals(said, bob.environment.appFrames.single().second)
    }

    @Test
    fun `a frame that its author did not sign for this message is dropped`() {
        val key = ByteArray(32) { 9 }
        val groupID = ByteArray(16) { it.toByte() }
        fun seal(frame: ByteArray?, content: String = "", sign: (ByteArray) -> ByteArray = alice.person::sign) =
            GroupCrypto.sealMessage(
                content = content, messageID = "M1", senderNickname = "alice",
                senderSigningKey = alice.person.signingKey, senderNostrBinding = null,
                timestampMs = 1_700_000_000_000L, groupID = groupID, epoch = 1, key = key,
                appFrame = frame, nonce = ByteArray(12), sign = sign
            ).let { GroupCrypto.openMessage(GroupMessageEnvelope.decode(it)!!, key) }

        assertArrayEquals(frame, seal(frame).appFrame)
        assertNull(seal(null).appFrame)
        assertNull("never next to text", seal(frame, content = "hi").appFrame)
        val domain = "bitchat-app-v1".toByteArray()
        val forged = seal(frame, sign = { content ->
            val signsApp = content.copyOf(domain.size).contentEquals(domain)
            if (signsApp) bob.person.sign(content) else alice.person.sign(content)
        })
        assertNull("signed by another member", forged.appFrame)
    }

    @Test
    fun `the signature covers the documented bytes`() {
        assertEquals(
            "626974636861742d6170702d7631" + "000102030405060708090a0b0c0d0e0f" + "00000001" +
                "00000002" + "4d31" + "0000018bcfe56800" + "00000003" + "010203",
            GroupCrypto.appFrameSigningContent(
                ByteArray(16) { it.toByte() }, 1, "M1", 1_700_000_000_000L, frame
            ).hexEncodedString()
        )
    }
}
