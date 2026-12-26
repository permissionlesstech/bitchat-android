package com.bitchat.android.conversations

import com.bitchat.android.model.PeerInfo

/** What [ContactDirectory] asks the mesh about the people in range. */
interface MeshPeers {
    fun getPeerNicknames(): Map<String, String>
    fun getPeerInfo(peerID: String): PeerInfo?
    /** Someone who wrote in the public chat and is out of range by now. Kept for a few hours. */
    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = null
}
