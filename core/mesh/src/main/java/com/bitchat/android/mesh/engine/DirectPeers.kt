package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.peer.PeerManager
import java.util.concurrent.ConcurrentHashMap

/** The peers this transport reaches without a relay. */
internal interface DirectPeers {
    fun isLinked(peerID: String): Boolean

    /** The linked peers to show and advertise as neighbors. */
    fun toPublish(): Set<String>

    fun hasAny(): Boolean

    /** Drops [peerID]. True when the peer list has to be published again because of it. */
    fun forget(peerID: String): Boolean

    fun clear()
}

/** Links the transport reports itself, one peer at a time. */
internal class ReportedDirectPeers : DirectPeers {
    private val linked = ConcurrentHashMap.newKeySet<String>()

    fun set(peerID: String, isLinked: Boolean) {
        if (isLinked) linked.add(peerID) else linked.remove(peerID)
    }

    override fun isLinked(peerID: String): Boolean = linked.contains(peerID)

    override fun toPublish(): Set<String> = linked.toSet()

    override fun hasAny(): Boolean = linked.isNotEmpty()

    override fun forget(peerID: String): Boolean {
        linked.remove(peerID)
        return true
    }

    override fun clear() = linked.clear()
}

/** Links read live from the radio; only verified peers of a running mesh are advertised. */
internal class ObservedDirectPeers(
    private val hasLink: (peerID: String) -> Boolean,
    private val peerManager: PeerManager,
    private val isActive: () -> Boolean
) : DirectPeers {
    override fun isLinked(peerID: String): Boolean = hasLink(peerID)

    override fun toPublish(): Set<String> =
        if (isActive()) {
            peerManager.getVerifiedPeers().filter { it.value.isDirectConnection }.keys.toSet()
        } else {
            emptySet()
        }

    /** The peer manager and the app state already cover the peers seen on the radio. */
    override fun hasAny(): Boolean = false

    override fun forget(peerID: String): Boolean = false

    override fun clear() = Unit
}
