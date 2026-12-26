package com.bitchat.watch.ui.walkie

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.android.features.walkie.asWalkieRecorder
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.ui.chat.WearChatState
import com.bitchat.watch.ui.chat.sendVoiceNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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

/**
 * Whether audio could stream to [target] right now. While [active], a direct channel without an
 * encrypted session asks for one and keeps checking.
 */
@Composable
internal fun canStreamWalkieLiveTo(target: WalkieTarget, active: Boolean, hasPeers: Boolean): Boolean {
    val mesh = WearMeshService.peek()
    var sessionEstablished by remember(target.peerIDOrNull) {
        mutableStateOf((target as? WalkieTarget.Direct)?.let { mesh?.hasEstablishedSession(it.peerID) } == true)
    }
    if (target is WalkieTarget.Direct) {
        LaunchedEffect(target.peerID, active) {
            if (!active) return@LaunchedEffect
            var handshakeRequested = false
            while (isActive) {
                val currentMesh = WearMeshService.peek()
                val established = currentMesh?.hasEstablishedSession(target.peerID) == true
                sessionEstablished = established
                if (!established && !handshakeRequested && currentMesh != null) {
                    handshakeRequested = true
                    runCatching { currentMesh.initiateNoiseHandshake(target.peerID) }
                }
                delay(2_000)
            }
        }
    }
    return when (target) {
        WalkieTarget.PublicMesh -> mesh != null && hasPeers
        is WalkieTarget.Direct -> mesh != null && sessionEstablished
        // The watch is in no groups, so it never opens on one.
        is WalkieTarget.Group -> false
    }
}

/** The transmitter that talks to [peerIDOrNull], or to everyone in range when that is null. */
@Composable
internal fun rememberWalkieTransmitter(peerIDOrNull: String?, hasPeers: Boolean): WalkieTransmitter {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestHasPeers = rememberUpdatedState(hasPeers)
    return remember(peerIDOrNull) {
        WalkieTransmitter(
            scope = scope,
            recorderFactory = {
                val currentMesh = WearMeshService.peek()
                val canLiveNow = canStreamWalkieLive(
                    peerIDOrNull = peerIDOrNull,
                    mesh = currentMesh,
                    hasPeers = latestHasPeers.value,
                )
                val liveTarget = if (
                    currentMesh != null && LiveVoicePreferences.isEnabled(context) && canLiveNow
                ) {
                    LiveVoiceTarget { payload -> currentMesh.sendVoiceFrame(peerIDOrNull, payload) }
                } else {
                    null
                }
                VoiceRecorder(context, liveTarget).asWalkieRecorder()
            },
            onSend = { path ->
                WearMeshService.peek()?.let { currentMesh ->
                    currentMesh.serviceScope.launch(Dispatchers.IO) {
                        sendVoiceNote(currentMesh, peerIDOrNull, path)
                    }
                }
            },
        )
    }
}

/**
 * A DM's radio claims its conversation so its incoming voice auto-plays here and incoming notes
 * from this peer do not raise unread counts or notifications over the radio. The mesh radio
 * shares the home screen's claim instead (see WearScreenContent).
 */
@Composable
internal fun DirectWalkieConversationClaim(peerID: String, liveVoice: LiveVoiceManager) {
    val context = LocalContext.current
    DisposableEffect(peerID) {
        claimDirectWalkieConversation(
            peerID = peerID,
            liveVoice = liveVoice,
            clearNotifications = {
                WearNotificationCoordinator.getInstance(context).clearConversation(it)
            },
        )
        onDispose { releaseDirectWalkieConversation(liveVoice) }
    }
}
