package com.bitchat.android.mesh

/**
 * Per-link Noise authentication state for direct transport links, mirroring the iOS link
 * authentication and reconnect revalidation policy.
 *
 * A peer-level Noise session can outlive the physical link that established it, for example when
 * the peer restarts and loses its keys while this side still holds the old session. This state
 * records the exact direct link each handshake completed on, so that a verified direct ANNOUNCE
 * on a link that no current proof covers can revalidate the cached session with a fresh
 * handshake. Attempts are bounded to one per link per [minimumRetryIntervalMs]; link IDs are
 * unique per connection, so a reconnect is a new link and permits one fresh attempt.
 */
internal class NoiseLinkAuthState(
    private val minimumRetryIntervalMs: Long = MINIMUM_RETRY_INTERVAL_MS
) {
    private data class Owner(val peerID: String, val relayAddress: String)

    private val authenticatedOwners = HashMap<String, Owner>()
    private val lastAttemptAt = HashMap<String, Long>()

    /** Record that [peerID]'s current session completed its handshake on this exact link. */
    @Synchronized
    fun markAuthenticated(linkID: String, relayAddress: String, peerID: String) {
        authenticatedOwners[linkID] = Owner(peerID, relayAddress)
    }

    @Synchronized
    fun isAuthenticated(linkID: String, peerID: String): Boolean =
        authenticatedOwners[linkID]?.peerID == peerID

    /** Forget a link's proof and revalidation attempts, for example after it disconnected. */
    @Synchronized
    fun retireLink(linkID: String) {
        authenticatedOwners.remove(linkID)
        lastAttemptAt.remove(linkID)
    }

    /** Forget every proof owned by a departed peer. */
    @Synchronized
    fun retireLinks(ownedBy: String) {
        val departed = authenticatedOwners.filterValues { it.peerID == ownedBy }.keys
        departed.forEach(::retireLink)
    }

    @Synchronized
    fun removeAll() {
        authenticatedOwners.clear()
        lastAttemptAt.clear()
    }

    /**
     * Whether a verified direct ANNOUNCE from [peerID] on [linkID] warrants revalidating the
     * cached session. Records the attempt when it returns true.
     *
     * @param isCurrentPeerLink whether a recorded link is still connected and bound to the peer.
     */
    @Synchronized
    fun shouldRevalidate(
        linkID: String,
        peerID: String,
        hasEstablishedSession: Boolean,
        nowMs: Long,
        isCurrentPeerLink: (linkID: String, relayAddress: String, peerID: String) -> Boolean
    ): Boolean {
        if (!hasEstablishedSession) return false
        if (isAuthenticated(linkID, peerID)) return false
        val hasAuthenticatedPeerLink = authenticatedOwners.any { (ownedLinkID, owner) ->
            owner.peerID == peerID && isCurrentPeerLink(ownedLinkID, owner.relayAddress, peerID)
        }
        if (hasAuthenticatedPeerLink) return false
        val previous = lastAttemptAt[linkID]
        if (previous != null && nowMs - previous < minimumRetryIntervalMs) return false
        lastAttemptAt[linkID] = nowMs
        return true
    }

    companion object {
        const val MINIMUM_RETRY_INTERVAL_MS = 60_000L
    }
}
