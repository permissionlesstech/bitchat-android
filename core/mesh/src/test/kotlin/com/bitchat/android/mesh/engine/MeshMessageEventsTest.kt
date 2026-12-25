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
    private var delegate: MeshDelegate? = mock<MeshDelegate>().also {
        doAnswer { seen += "delegate" }.whenever(it).didReceiveMessage(any())
    }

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
    fun `a refused message reaches nobody`() {
        events(admit = { false }).onMessageReceived(message)
        delegate = null
        events(admit = { false }).onMessageReceived(message)
        assertEquals(listOf("admit", "admit"), seen)
    }

    private fun events(admit: () -> Boolean = { true }) = MeshMessageEvents(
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
        delegate = { delegate }
    )
}
