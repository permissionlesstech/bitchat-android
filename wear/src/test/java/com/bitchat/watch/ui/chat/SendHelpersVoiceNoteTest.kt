package com.bitchat.watch.ui.chat

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.watch.mesh.WearMeshService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class SendHelpersVoiceNoteTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val mesh = mock<WearMeshService> {
        on { nickname } doReturn "synthetic-self"
        on { myPeerID } doReturn "aaaaaaaaaaaaaaaa"
    }
    private val packet = argumentCaptor<BitchatFilePacket>()
    private val onSent = argumentCaptor<(String?) -> Unit>()
    private val onFailed = argumentCaptor<() -> Unit>()

    @Before
    fun setUp() {
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
    }

    @After
    fun tearDown() {
        AppStateStore.clear()
    }

    @Test
    fun `a dm voice note shows at once and takes the shared ID once sent`() {
        sendVoiceNote(mesh, PEER_ID, recording("voice_note.m4a"))
        verify(mesh).sendFilePrivateEncrypted(eq(PEER_ID), packet.capture(), onSent.capture(), onFailed.capture())

        assertEquals(DeliveryStatus.Sending, onlyEcho().deliveryStatus)

        onSent.firstValue(SHARED_ID)

        assertEquals(SHARED_ID, onlyEcho().id)
        assertEquals(DeliveryStatus.Sent, onlyEcho().deliveryStatus)
    }

    @Test
    fun `a dm voice note that never goes out is marked failed`() {
        sendVoiceNote(mesh, PEER_ID, recording("voice_note.m4a"))
        verify(mesh).sendFilePrivateEncrypted(eq(PEER_ID), any(), onSent.capture(), onFailed.capture())

        onFailed.firstValue()

        assertTrue(onlyEcho().deliveryStatus is DeliveryStatus.Failed)
    }

    @Test
    fun `a live burst keeps its name and other notes get a unique one`() {
        sendVoiceNote(mesh, PEER_ID, recording("voice_0011223344556677.m4a"))
        sendVoiceNote(mesh, PEER_ID, recording("recording.m4a"))
        verify(mesh, org.mockito.kotlin.times(2))
            .sendFilePrivateEncrypted(eq(PEER_ID), packet.capture(), any(), any())

        assertEquals("voice_0011223344556677.m4a", packet.firstValue.fileName)
        assertTrue(
            packet.secondValue.fileName,
            Regex("voice_\\d{8}_\\d{6}_[0-9A-F-]{36}\\.m4a").matches(packet.secondValue.fileName)
        )
    }

    private fun recording(name: String): String =
        folder.newFile(name).apply { writeBytes(byteArrayOf(1, 2, 3)) }.absolutePath

    private fun onlyEcho() = AppStateStore.privateMessages.value.getValue(PEER_ID).single()

    private companion object {
        const val PEER_ID = "bbbbbbbbbbbbbbbb"
        const val SHARED_ID = "media-00112233445566778899aabbccddeeff"
    }
}
