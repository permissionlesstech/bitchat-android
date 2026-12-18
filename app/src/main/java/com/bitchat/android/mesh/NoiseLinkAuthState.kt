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

    private data class Attempt(val peerID: String, val timestampMs: Long)

    /**
     * In-flight revalidation reservation returned by [reserveRevalidation]. Callers that end up
     * not starting or not transmitting a reconnect handshake pass it to [releaseRevalidation] so
     * the link's cooldown is not consumed by a skipped or failed attempt.
     */
    class RevalidationReservation internal constructor(
        internal val linkID: String,
        internal val peerID: String,
        internal val timestampMs: Long,
        internal val previousPeerID: String?,
        internal val previousTimestampMs: Long?
    )

    private val authenticatedOwners = HashMap<String, Owner>()
    private val lastAttempts = HashMap<String, Attempt>()

    /** Record that [peerID]'s current session completed its handshake on this exact link. */
    @Synchronized
    fun markAuthenticated(linkID: String, relayAddress: String, peerID: String) {
        authenticatedOwners[linkID] = Owner(peerID, relayAddress)
        lastAttempts.remove(linkID)
    }

    @Synchronized
    fun isAuthenticated(linkID: String, peerID: String): Boolean =
        authenticatedOwners[linkID]?.peerID == peerID

    /** Forget a link's proof and revalidation attempts, for example after it disconnected. */
    @Synchronized
    fun retireLink(linkID: String) {
        authenticatedOwners.remove(linkID)
        lastAttempts.remove(linkID)
    }

    /**
     * Forget link proofs belonging to [peerID]'s previous session generation without clearing
     * active per-link revalidation rate limits.
     */
    @Synchronized
    fun retirePeerProofs(peerID: String) {
        authenticatedOwners.entries.removeAll { it.value.peerID == peerID }
    }

    /** Forget every proof and revalidation attempt owned by a departed peer. */
    @Synchronized
    fun retireLinks(ownedBy: String) {
        authenticatedOwners.entries.removeAll { it.value.peerID == ownedBy }
        lastAttempts.entries.removeAll { it.value.peerID == ownedBy }
    }

    @Synchronized
    fun removeAll() {
        authenticatedOwners.clear()
        lastAttempts.clear()
    }

    /**
     * Reserve a revalidation attempt when a verified direct ANNOUNCE from [peerID] on [linkID]
     * warrants revalidating the cached session. Returns null when no revalidation should run.
     *
     * Evaluates [isCurrentPeerLink] outside this object's monitor so callers never invoke
     * transport state lookups while holding the [NoiseLinkAuthState] lock.
     *
     * @param isCurrentPeerLink whether a recorded link is still connected and bound to the peer.
     */
    fun reserveRevalidation(
        linkID: String,
        peerID: String,
        hasEstablishedSession: Boolean,
        nowMs: Long,
        isCurrentPeerLink: (linkID: String, relayAddress: String, peerID: String) -> Boolean
    ): RevalidationReservation? {
        if (!hasEstablishedSession) return null
        val candidates = synchronized(this) {
            if (authenticatedOwners[linkID]?.peerID == peerID) return null
            authenticatedOwners.entries
                .filter { it.value.peerID == peerID }
                .map { it.key to it.value.relayAddress }
        }
        val coveringLinkID = candidates.firstOrNull { (ownedLinkID, relayAddress) ->
            isCurrentPeerLink(ownedLinkID, relayAddress, peerID)
        }?.first
        return synchronized(this) {
            if (authenticatedOwners[linkID]?.peerID == peerID) return null
            if (coveringLinkID != null && authenticatedOwners[coveringLinkID]?.peerID == peerID) {
                return null
            }
            val previous = lastAttempts[linkID]
            if (previous != null && nowMs - previous.timestampMs < minimumRetryIntervalMs) {
                return null
            }
            val current = Attempt(peerID, nowMs)
            lastAttempts[linkID] = current
            RevalidationReservation(
                linkID = linkID,
                peerID = peerID,
                timestampMs = nowMs,
                previousPeerID = previous?.peerID,
                previousTimestampMs = previous?.timestampMs
            )
        }
    }

    /**
     * Release an unused [reservation] (for example when a replacement handshake was already in
     * progress or the packet could not be broadcast), restoring any earlier attempt timestamp.
     */
    @Synchronized
    fun releaseRevalidation(reservation: RevalidationReservation) {
        val current = lastAttempts[reservation.linkID] ?: return
        if (current.peerID != reservation.peerID || current.timestampMs != reservation.timestampMs) {
            return
        }
        val previousPeerID = reservation.previousPeerID
        val previousTimestampMs = reservation.previousTimestampMs
        if (previousPeerID != null && previousTimestampMs != null) {
            lastAttempts[reservation.linkID] = Attempt(previousPeerID, previousTimestampMs)
        } else {
            lastAttempts.remove(reservation.linkID)
        }
    }

    /**
     * Convenience wrapper for callers and tests that immediately commit a revalidation attempt.
     */
    fun shouldRevalidate(
        linkID: String,
        peerID: String,
        hasEstablishedSession: Boolean,
        nowMs: Long,
        isCurrentPeerLink: (linkID: String, relayAddress: String, peerID: String) -> Boolean
    ): Boolean = reserveRevalidation(
        linkID = linkID,
        peerID = peerID,
        hasEstablishedSession = hasEstablishedSession,
        nowMs = nowMs,
        isCurrentPeerLink = isCurrentPeerLink
    ) != null

    companion object {
        const val MINIMUM_RETRY_INTERVAL_MS = 60_000L
    }
}
