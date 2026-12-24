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
    /** Null in apps without private groups, such as Wear, which only relay group messages. */
    @Volatile
    var handler: MeshGroupTrafficHandler? = null
}
