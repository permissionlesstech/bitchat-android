package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.MeshDelegate
import com.bitchat.android.mesh.MeshHooks
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class MeshMessageEventsTest {
    private val message = BitchatMessage(sender = "alice", content = "hi", timestamp = Date(0))
    private val seen = mutableListOf<String>()
    private val screen = screen { seen += "delegate" }
    private var delegate: MeshDelegate? = screen

    @Test
    fun `an attached delegate gets the message and nothing else is told`() {
        events().onMessageReceived(message)
        assertEquals(listOf("admit", "delegate"), seen)
    }

    @Test
    fun `a message without a delegate is reported`() {
        delegate = null
        events().onMessageReceived(message)
        assertEquals(listOf("admit", "without screen"), seen)
    }

    @Test
    fun `a delegate that leaves while the message is admitted does not lose it`() {
        events(admit = { delegate = null; true }).onMessageReceived(message)
        assertEquals(listOf("admit", "without screen"), seen)
    }

    @Test
    fun `a delegate that leaves while it gets the message does not lose it`() {
        delegate = screen {
            seen += "delegate"
            delegate = null
        }
        events().onMessageReceived(message)
        assertEquals(listOf("admit", "delegate", "without screen"), seen)
    }

    @Test
    fun `a delegate that comes while the message is admitted gets it`() {
        delegate = null
        events(admit = { delegate = screen; true }).onMessageReceived(message)
        assertEquals(listOf("admit", "delegate"), seen)
    }

    /** The new screen shows the message too: it is in the app state since it was admitted. */
    @Test
    fun `a message is reported when the delegate comes right after nobody was found`() {
        var reads = 0
        events(currentDelegate = { if (reads++ == 0) null else screen }).onMessageReceived(message)
        assertEquals(listOf("admit", "without screen"), seen)
    }

    @Test
    fun `a delegate that replaces another does not cause a report`() {
        val next = screen { seen += "next" }
        delegate = screen {
            seen += "delegate"
            delegate = next
        }
        events().onMessageReceived(message)
        assertEquals(listOf("admit", "delegate"), seen)
    }

    @Test
    fun `a refused message reaches nobody`() {
        events(admit = { false }).onMessageReceived(message)
        delegate = null
        events(admit = { false }).onMessageReceived(message)
        assertEquals(listOf("admit", "admit"), seen)
    }

    private fun screen(onMessage: () -> Unit): MeshDelegate = mock<MeshDelegate>().also {
        doAnswer { onMessage() }.whenever(it).didReceiveMessage(any())
    }

    private fun events(
        admit: () -> Boolean = { true },
        currentDelegate: () -> MeshDelegate? = { delegate }
    ) = MeshMessageEvents(
        transportID = "TEST",
        peerManager = mock(),
        securityManager = mock(),
        encryptionService = mock(),
        peerState = { mock() },
        gossip = { mock() },
        signer = mock(),
        dispatcher = mock(),
        handshakes = mock(),
        hooks = MeshHooks(
            onMessageReceived = { seen += "admit"; admit() },
            onMessageWithoutScreen = { seen += "without screen" }
        ),
        delegate = currentDelegate
    )
}
