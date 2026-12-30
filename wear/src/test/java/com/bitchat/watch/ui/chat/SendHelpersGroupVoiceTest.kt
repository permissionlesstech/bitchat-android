package com.bitchat.watch.ui.chat

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SendHelpersGroupVoiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val mesh = mock<WearMeshService> {
        on { nickname } doReturn "synthetic-self"
        on { myPeerID } doReturn "aaaaaaaaaaaaaaaa"
    }
    private val runtime = mock<WearGroupRuntime> { on { isMember(GROUP) } doReturn true }
    private val recording by lazy { folder.newFile("voice_0011223344556677.m4a") }

    @Before
    fun setUp() {
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
    }

    @After
    fun tearDown() = AppStateStore.clear()

    private fun messages() = AppStateStore.privateMessages.value[GROUP].orEmpty()

    @Test
    fun `what the group heard live stays in its chat as sent`() {
        sendGroupVoice(mesh, runtime, GROUP, recording.path, isHeard = true)
        assertEquals(DeliveryStatus.Sent, messages().single().deliveryStatus)
        assertTrue(recording.exists())
    }

    @Test
    fun `what nobody was there to hear is deleted and said to be so`() {
        sendGroupVoice(mesh, runtime, GROUP, recording.path, isHeard = false)
        assertTrue(messages().isEmpty())
        assertFalse(recording.exists())
        verify(runtime).reportVoiceNotHeard(GROUP)
    }

    @Test
    fun `what was recorded for a group we have left meanwhile is deleted`() {
        whenever(runtime.isMember(GROUP)).thenReturn(false)
        sendGroupVoice(mesh, runtime, GROUP, recording.path, isHeard = true)
        assertTrue(messages().isEmpty())
        assertFalse(recording.exists())
    }

    private companion object {
        val GROUP = "group_" + "01".repeat(16)
    }
}
