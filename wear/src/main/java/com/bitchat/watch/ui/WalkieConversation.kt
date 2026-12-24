package com.bitchat.watch.ui

import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.watch.mesh.WearMeshService

internal fun canStreamWalkieLive(
    peerIDOrNull: String?,
    mesh: WearMeshService?,
    hasPeers: Boolean,
): Boolean = if (peerIDOrNull == null) {
    mesh != null && hasPeers
} else {
    mesh?.hasEstablishedSession(peerIDOrNull) == true
}

internal fun claimDirectWalkieConversation(
    peerID: String,
    liveVoice: LiveVoiceManager,
    clearNotifications: (String) -> Unit,
) {
    liveVoice.showDirectMessage(peerID)
    WearChatState.openDm(peerID)
    clearNotifications(peerID)
}

internal fun releaseDirectWalkieConversation(liveVoice: LiveVoiceManager) {
    WearChatState.closeDm()
    liveVoice.clearVisibleConversation()
}
