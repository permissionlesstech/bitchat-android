package com.bitchat.android.groups

import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.noise.NoiseSession

/** What private groups need of the mesh, whichever app and transports it runs on. */
interface GroupMesh {
    val myPeerID: String

    fun getIdentityFingerprint(): String
    fun getSigningPublicKey(): ByteArray?
    fun signData(data: ByteArray): ByteArray?

    fun getPeerNicknames(): Map<String, String>
    fun getPeerInfo(peerID: String): PeerInfo?
    fun getPeerFingerprint(peerID: String): String?
    fun hasEstablishedSession(peerID: String): Boolean
    fun getSessionState(peerID: String): NoiseSession.NoiseSessionState
    fun initiateNoiseHandshake(peerID: String)

    fun sendGroupInvite(payload: ByteArray, recipientPeerID: String)
    fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String)
    fun sendMiniAppFrame(frame: ByteArray, recipientPeerID: String)
    fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean = true)
    /** Sends a crew beacon to whoever is near. [senderID] is random, so that it does not name us. */
    fun broadcastCrewBeacon(payload: ByteArray, senderID: ByteArray)
    fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray)
}
