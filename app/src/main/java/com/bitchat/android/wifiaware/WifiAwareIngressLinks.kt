package com.bitchat.android.wifiaware

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Gives every socket being read an ID, so that a packet names the exact link that delivered it. */
internal class WifiAwareIngressLinks(private val connectionTracker: WifiAwareConnectionTracker) {
    private val links = ConcurrentHashMap<String, IngressLinkPolicy.Link<SyncedSocket>>()

    /** Registers a socket under the peer it was opened for and returns the ID of the link. */
    fun open(relayAddress: String, socket: SyncedSocket): String {
        val linkID = UUID.randomUUID().toString()
        links[linkID] = IngressLinkPolicy.Link(relayAddress, socket)
        return linkID
    }

    fun close(linkID: String) {
        links.remove(linkID)
    }

    /** Null once another socket replaced the one that delivered the packet. */
    fun resolve(linkID: String, relayAddress: String): IngressLinkPolicy.Link<SyncedSocket>? =
        IngressLinkPolicy.resolve(
            ingressLinkID = linkID,
            relayAddress = relayAddress,
            links = links,
            currentTransportForRelay = connectionTracker::getSocketForPeer
        )

    fun clear() = links.clear()
}
