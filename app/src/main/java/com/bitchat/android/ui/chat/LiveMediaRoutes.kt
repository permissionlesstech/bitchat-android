package com.bitchat.android.ui.chat

import android.app.Application
import com.bitchat.android.chat.media.PrivateMediaRecipientResolver
import com.bitchat.android.chat.session.GroupChatSession
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.groups.GroupIds
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/** Finds the route on which voice or video can stream live to a conversation right now, if any. */
@ActivityRetainedScoped
class LiveMediaRoutes @Inject constructor(
    private val application: Application,
    private val groupChatSession: GroupChatSession,
    private val meshAccess: MeshAccess
) {
    fun liveVoiceTarget(toPeerIDOrNull: String?, channelOrNull: String?): LiveVoiceTarget? {
        val context = application.applicationContext
        if (!LiveVoicePreferences.isEnabled(context)) return null
        if (GroupIds.isGroup(toPeerIDOrNull)) {
            return groupChatSession.liveVoiceTarget(requireNotNull(toPeerIDOrNull))
        }
        val mesh = meshAccess.unified
        val recipientPeerID = toPeerIDOrNull?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)?.meshPeerID
        }
        return when {
            toPeerIDOrNull != null && recipientPeerID != null && mesh.hasEstablishedSession(recipientPeerID) ->
                LiveVoiceTarget { payload -> mesh.sendVoiceFrame(recipientPeerID, payload) }
            toPeerIDOrNull == null && channelOrNull == null && mesh.getActivePeerCount() > 0 ->
                LiveVoiceTarget { payload -> mesh.sendVoiceFrame(null, payload) }
            else -> null
        }
    }

    /**
     * Live video uses the same routes as live voice: an established Noise session for a DM,
     * or the public mesh with at least one peer. Returns null when the conversation cannot
     * carry a live stream (location channels, or no route), in which case only clips apply.
     */
    fun createLiveVideoTarget(toPeerIDOrNull: String?, channelOrNull: String?): LiveVideoTarget? {
        val mesh = meshAccess.unified
        val recipientPeerID = toPeerIDOrNull?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)?.meshPeerID
        }
        return when {
            toPeerIDOrNull != null && recipientPeerID != null && mesh.hasEstablishedSession(recipientPeerID) ->
                LiveVideoTarget.of(
                    send = { payload -> mesh.sendVideoFrame(recipientPeerID, payload) },
                    backlog = { mesh.liveSendBacklog(recipientPeerID) },
                    packetBudget = { mesh.liveSendPacketBudget(recipientPeerID) },
                    peerID = recipientPeerID
                )
            toPeerIDOrNull == null && channelOrNull == null && mesh.getActivePeerCount() > 0 ->
                LiveVideoTarget.of(
                    send = { payload -> mesh.sendVideoFrame(null, payload) },
                    backlog = { mesh.liveSendBacklog(null) },
                    packetBudget = { mesh.liveSendPacketBudget(null) }
                )
            else -> null
        }
    }
}
