package com.bitchat.watch.ui

import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.services.TestMeshStores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SendHelpersVoiceNoteTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store = TestMeshStores(ApplicationProvider.getApplicationContext()).appStateStore
    private val mesh = FakeWearMesh(myPeerID = "aaaaaaaaaaaaaaaa")

    /** What the helper handed the watch's private sender, in order. */
    private class PrivateSend(
        val peerID: String,
        val packet: BitchatFilePacket,
        val onSent: (String?) -> Unit,
        val onFailed: () -> Unit
    )

    private val privateSends = mutableListOf<PrivateSend>()

    private fun send(path: String) = sendVoiceNote(store, mesh, "synthetic-self", PEER_ID, path) {
            peerID, packet, onSent, onFailed ->
        privateSends += PrivateSend(peerID, packet, onSent, onFailed)
    }

    @Test
    fun `a dm voice note shows at once and takes the shared ID once sent`() {
        send(recording("voice_note.m4a"))
        assertEquals(PEER_ID, privateSends.single().peerID)

        assertEquals(DeliveryStatus.Sending, onlyEcho().deliveryStatus)

        privateSends.single().onSent(SHARED_ID)

        assertEquals(SHARED_ID, onlyEcho().id)
        assertEquals(DeliveryStatus.Sent, onlyEcho().deliveryStatus)
    }

    @Test
    fun `a dm voice note that never goes out is marked failed`() {
        send(recording("voice_note.m4a"))

        privateSends.single().onFailed()

        assertTrue(onlyEcho().deliveryStatus is DeliveryStatus.Failed)
    }

    @Test
    fun `a live burst keeps its name and other notes get a unique one`() {
        send(recording("voice_0011223344556677.m4a"))
        send(recording("recording.m4a"))

        assertEquals(2, privateSends.size)
        assertEquals("voice_0011223344556677.m4a", privateSends[0].packet.fileName)
        assertTrue(
            privateSends[1].packet.fileName,
            Regex("voice_\\d{8}_\\d{6}_[0-9A-F-]{36}\\.m4a").matches(privateSends[1].packet.fileName)
        )
    }

    private fun recording(name: String): String =
        folder.newFile(name).apply { writeBytes(byteArrayOf(1, 2, 3)) }.absolutePath

    private fun onlyEcho() = store.privateMessages.value.getValue(PEER_ID).single()

    private companion object {
        const val PEER_ID = "bbbbbbbbbbbbbbbb"
        const val SHARED_ID = "media-00112233445566778899aabbccddeeff"
    }
}
