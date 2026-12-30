package com.bitchat.android.mesh

/**
 * Picks the local transport for live voice and live video. Voice goes over Bluetooth where it can;
 * video prefers Wi-Fi Aware, which has an order of magnitude more room.
 */
internal class LiveMediaTransport(private val transports: MeshTransports) {
    private val bluetooth = transports.bluetooth

    fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) {
        if (recipientPeerID == null) {
            when {
                transports.isBleEnabled() -> bluetooth.sendVoiceFrame(null, payload)
                else -> transports.wifi()?.sendVoiceFrame(null, payload)
            }
            return
        }
        when {
            transports.isBleReady(recipientPeerID) -> bluetooth.sendVoiceFrame(recipientPeerID, payload)
            transports.isWifiReady(recipientPeerID) -> transports.wifi()?.sendVoiceFrame(recipientPeerID, payload)
            transports.isBleConnected(recipientPeerID) || (transports.isBleEnabled() && !transports.isWifiConnected(recipientPeerID)) ->
                bluetooth.sendVoiceFrame(recipientPeerID, payload)
            else -> transports.wifi()?.sendVoiceFrame(recipientPeerID, payload)
        }
    }

    fun sendBacklog(recipientPeerID: String?): Int {
        return if (shouldUseWifiForLiveVideo(recipientPeerID)) {
            transports.wifi()?.liveSendBacklog(recipientPeerID) ?: 0
        } else if (transports.isBleEnabled()) {
            bluetooth.liveSendBacklog()
        } else {
            transports.wifi()?.liveSendBacklog(recipientPeerID) ?: 0
        }
    }

    fun sendPacketBudget(recipientPeerID: String?): Int {
        // Mirrors sendVideoFrame's route choice: prefer Wi-Fi Aware when ready (an order of magnitude more room).
        return if (shouldUseWifiForLiveVideo(recipientPeerID)) {
            WIFI_LIVE_PACKET_BUDGET
        } else if (transports.isBleEnabled()) {
            bluetooth.liveSendPacketBudget(recipientPeerID)
        } else {
            WIFI_LIVE_PACKET_BUDGET
        }
    }

    fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) {
        if (recipientPeerID == null) {
            when {
                shouldUseWifiForLiveVideo(null) -> transports.wifi()?.sendVideoFrame(null, payload)
                transports.isBleEnabled() -> bluetooth.sendVideoFrame(null, payload)
                else -> transports.wifi()?.sendVideoFrame(null, payload)
            }
            return
        }
        when {
            transports.isWifiReady(recipientPeerID) -> transports.wifi()?.sendVideoFrame(recipientPeerID, payload)
            transports.isBleReady(recipientPeerID) -> bluetooth.sendVideoFrame(recipientPeerID, payload)
            transports.isWifiConnected(recipientPeerID) -> transports.wifi()?.sendVideoFrame(recipientPeerID, payload)
            transports.isBleConnected(recipientPeerID) || transports.isBleEnabled() ->
                bluetooth.sendVideoFrame(recipientPeerID, payload)
            else -> transports.wifi()?.sendVideoFrame(recipientPeerID, payload)
        }
    }

    fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) {
        if (isPrivate) {
            // The report rides the same Noise session the stream does.
            when {
                transports.isWifiReady(streamerPeerID) -> transports.wifi()?.sendVideoFeedback(streamerPeerID, true, payload)
                transports.isBleReady(streamerPeerID) -> bluetooth.sendVideoFeedback(streamerPeerID, true, payload)
                transports.isWifiConnected(streamerPeerID) -> transports.wifi()?.sendVideoFeedback(streamerPeerID, true, payload)
                else -> bluetooth.sendVideoFeedback(streamerPeerID, true, payload)
            }
            return
        }
        when {
            shouldUseWifiForLiveVideo(null) -> transports.wifi()?.sendVideoFeedback(streamerPeerID, false, payload)
            transports.isBleEnabled() -> bluetooth.sendVideoFeedback(streamerPeerID, false, payload)
            else -> transports.wifi()?.sendVideoFeedback(streamerPeerID, false, payload)
        }
    }

    private fun shouldUseWifiForLiveVideo(recipientPeerID: String?): Boolean {
        return if (recipientPeerID == null) {
            transports.hasWifiConnectedPeers() || !transports.isBleEnabled()
        } else {
            transports.isWifiReady(recipientPeerID) || (!transports.isBleReady(recipientPeerID) && transports.isWifiConnected(recipientPeerID))
        }
    }

    private companion object {
        const val WIFI_LIVE_PACKET_BUDGET = 300
    }
}
