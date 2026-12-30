package com.bitchat.android.ui

import com.bitchat.android.ui.people.conversationSecurityLabel
import com.bitchat.android.ui.people.resolveConversationSessionState
import com.bitchat.android.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationSecurityStateTest {
    @Test
    fun `active mesh peer session wins for canonical conversation`() {
        val result = resolveConversationSessionState(
            conversationID = "contact-alice",
            activeMeshPeerID = "mesh-alice",
            peerSessionStates = mapOf(
                "contact-alice" to "uninitialized",
                "mesh-alice" to "established"
            )
        )

        assertEquals("established", result)
    }

    @Test
    fun `conversation session is fallback when live identity has no state`() {
        val result = resolveConversationSessionState(
            conversationID = "contact-alice",
            activeMeshPeerID = "mesh-alice",
            peerSessionStates = mapOf("contact-alice" to "handshaking")
        )

        assertEquals("handshaking", result)
    }

    @Test
    fun `conversation session resolves when mesh and conversation IDs are identical`() {
        val result = resolveConversationSessionState(
            conversationID = "mesh-alice",
            activeMeshPeerID = "mesh-alice",
            peerSessionStates = mapOf("mesh-alice" to "established")
        )

        assertEquals("established", result)
    }

    @Test
    fun `security label reports the session until the person is verified`() {
        assertEquals(R.string.fingerprint_status_encrypted, conversationSecurityLabel(false, "established"))
        assertEquals(R.string.fingerprint_status_handshaking, conversationSecurityLabel(false, "handshaking"))
        assertEquals(R.string.fingerprint_status_failed, conversationSecurityLabel(false, "failed: timeout"))
        assertEquals(R.string.fingerprint_status_uninitialized, conversationSecurityLabel(false, null))
        assertEquals(R.string.fingerprint_status_verified, conversationSecurityLabel(true, "established"))
    }

    @Test
    fun `a failed session is reported even for a verified person`() {
        assertEquals(R.string.fingerprint_status_failed, conversationSecurityLabel(true, "failed"))
        assertEquals(R.string.fingerprint_status_failed, conversationSecurityLabel(true, "failed: timeout"))
        assertEquals(R.string.fingerprint_status_verified, conversationSecurityLabel(true, null))
    }
}
