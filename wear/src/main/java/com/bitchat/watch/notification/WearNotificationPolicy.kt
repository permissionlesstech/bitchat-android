package com.bitchat.watch.notification

/**
 * Pure notification decisions shared by the watch service and unit tests.
 */
object WearNotificationPolicy {
    fun shouldNotifyPrivateMessage(
        senderPeerID: String,
        isAppNotice: Boolean,
        appInForeground: Boolean,
        openDmPeer: String?
    ): Boolean {
        if (isAppNotice) return false
        return !appInForeground || openDmPeer != senderPeerID
    }

    /**
     * A call for help breaks through an open chat, where it is easily missed between messages.
     * Only the radar itself makes it plain enough.
     */
    fun shouldNotifyCrewCheckIn(isUrgent: Boolean, isChatVisible: Boolean, isRadarVisible: Boolean): Boolean =
        !isRadarVisible && (isUrgent || !isChatVisible)

    fun activePeerCount(peers: Collection<String>): Int = peers.distinct().size
}
