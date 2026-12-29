package com.bitchat.android.mesh

/**
 * Receives private-group traffic from every mesh transport.
 *
 * Registered for the whole process rather than through [MeshDelegate], which is detached while
 * the app is in the background. Group keys and messages must not be lost then.
 */
interface MeshGroupTrafficHandler {
    /** [remoteStaticKey] is the Noise key that authenticated the session. */
    fun onGroupInvite(remoteStaticKey: ByteArray, payload: ByteArray)
    fun onGroupKeyUpdate(remoteStaticKey: ByteArray, payload: ByteArray)
    fun onGroupMessage(payload: ByteArray)
    /** A mini app in a private chat. Only the phone runs them. */
    fun onMiniAppFrame(remoteStaticKey: ByteArray, frame: ByteArray) = Unit

    /** Someone nearby, of any crew, wants to be found; see [MeshCrewBeacons]. */
    fun onCrewBeacon(beacon: HeardCrewBeacon) = Unit

    /** A new link to someone nearby can carry packets now. Who it is may not be known yet. */
    fun onLinkReady() = Unit

    /**
     * Where a live voice frame that names [groupID] belongs, or null if it must be dropped: we are
     * not in that group, or the sender is not, or they are blocked. Asked for every frame, so that
     * a member who is removed falls silent at once.
     */
    fun groupVoiceRoute(remoteStaticKey: ByteArray, groupID: ByteArray): GroupVoiceRoute?
    /** A Noise session with this peer is up and their capabilities are settled. */
    fun onPeerReady(peerID: String)
}

/** The group conversation a live voice frame was spoken into, and by whom. */
data class GroupVoiceRoute(
    val conversationID: String,
    val groupName: String,
    val senderNickname: String
)

object MeshGroupTraffic {
    /** Null until the app runs private groups; group messages are only relayed then. */
    @Volatile
    var handler: MeshGroupTrafficHandler? = null
}
