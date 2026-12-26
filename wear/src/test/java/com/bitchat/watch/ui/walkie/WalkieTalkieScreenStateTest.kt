package com.bitchat.watch.ui.walkie

import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationPolicy
import com.bitchat.watch.ui.chat.WearChatState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class WalkieTalkieScreenStateTest {

    @Before
    fun setUp() {
        WearChatState.closeDm()
        WearChatState.setAppInForeground(true)
    }

    @After
    fun tearDown() {
        WearChatState.closeDm()
        WearChatState.setAppInForeground(false)
    }

    @Test
    fun `cancel can only arm while starting or on air`() {
        assertTrue(canArmWalkieCancel(WalkieTransmitState.Starting))
        assertTrue(canArmWalkieCancel(WalkieTransmitState.OnAir(startedAtMs = 1_000L, isLive = true)))
        assertFalse(canArmWalkieCancel(WalkieTransmitState.Sending(isLive = true)))
        assertFalse(canArmWalkieCancel(WalkieTransmitState.Idle))
    }

    @Test
    fun `live streaming availability evaluates the current mesh dynamically`() {
        val peerID = "bbbbbbbbbbbbbbbb"
        val disconnectedMesh = mock<WearMeshService> {
            on { hasEstablishedSession(peerID) } doReturn false
        }
        val establishedMesh = mock<WearMeshService> {
            on { hasEstablishedSession(peerID) } doReturn true
        }

        assertFalse(canStreamWalkieLive(peerIDOrNull = null, mesh = null, hasPeers = true))
        assertFalse(canStreamWalkieLive(peerIDOrNull = null, mesh = disconnectedMesh, hasPeers = false))
        assertTrue(canStreamWalkieLive(peerIDOrNull = null, mesh = disconnectedMesh, hasPeers = true))

        assertFalse(canStreamWalkieLive(peerIDOrNull = peerID, mesh = null, hasPeers = true))
        assertFalse(canStreamWalkieLive(peerIDOrNull = peerID, mesh = disconnectedMesh, hasPeers = true))
        assertTrue(canStreamWalkieLive(peerIDOrNull = peerID, mesh = establishedMesh, hasPeers = false))
    }

    @Test
    fun `dm walkie claims open conversation, suppresses notifications, and clears on exit`() {
        val peerID = "bbbbbbbbbbbbbbbb"
        val liveVoice = mock<LiveVoiceManager>()
        val cleared = mutableListOf<String>()

        WearChatState.onPrivateMessageArrived(peerID)
        assertEquals(1, WearChatState.unreadCount(peerID))

        claimDirectWalkieConversation(
            peerID = peerID,
            liveVoice = liveVoice,
            clearNotifications = { cleared += it },
        )

        verify(liveVoice).showDirectMessage(peerID)
        assertEquals(peerID, WearChatState.openDmPeer)
        assertEquals(0, WearChatState.unreadCount(peerID))
        assertEquals(listOf(peerID), cleared)
        assertFalse(
            WearNotificationPolicy.shouldNotifyPrivateMessage(
                senderPeerID = peerID,
                isAppNotice = false,
                appInForeground = WearChatState.appInForeground,
                openDmPeer = WearChatState.openDmPeer,
            )
        )

        // Incoming DM while on the DM walkie screen stays read.
        WearChatState.onPrivateMessageArrived(peerID)
        assertEquals(0, WearChatState.unreadCount(peerID))

        releaseDirectWalkieConversation(liveVoice)

        verify(liveVoice).clearVisibleConversation()
        assertNull(WearChatState.openDmPeer)
        assertTrue(
            WearNotificationPolicy.shouldNotifyPrivateMessage(
                senderPeerID = peerID,
                isAppNotice = false,
                appInForeground = WearChatState.appInForeground,
                openDmPeer = WearChatState.openDmPeer,
            )
        )
    }
}
