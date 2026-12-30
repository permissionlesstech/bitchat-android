package com.bitchat.android.services.routing

/** The state in which a side effect was planned. It is not carried out if its peer was cancelled since. */
internal data class DispatchGuard(
    val persistenceGeneration: Long,
    val cancellationRevision: Long,
    val conversationID: String,
    val scopes: Set<String>,
    val blockCheckIds: Set<String>
)

/**
 * Remembers which peers were cancelled, so that side effects planned before are dropped.
 * Call it only while holding the router's monitor.
 */
internal class DispatchCancellations(private val scopeResolver: PeerScopeResolver) {
    /** Counts the wipes. Loads and saves that began before a wipe must not take effect after it. */
    var persistenceGeneration: Long = 0L
        private set
    private var cancellationRevision: Long = 0L
    private var evictedCancellationRevision: Long = 0L
    private val cancelledScopeRevisions = ArrayDeque<Pair<Long, Set<String>>>()

    fun invalidateAllLocked() {
        persistenceGeneration++
        cancellationRevision++
        evictedCancellationRevision = cancellationRevision
        cancelledScopeRevisions.clear()
    }

    fun captureDispatchGuardLocked(
        conversationID: String,
        vararg extraIds: String
    ): DispatchGuard {
        val scopes = linkedSetOf<String>()
        val blockCheckIds = linkedSetOf<String>()
        if (conversationID.isNotBlank()) {
            scopes.addAll(scopeResolver.matchingPeerScopes(conversationID))
            blockCheckIds.add(conversationID)
        }
        for (extra in extraIds) {
            if (extra.isNotBlank()) {
                scopes.addAll(scopeResolver.matchingPeerScopes(extra))
                blockCheckIds.add(extra)
            }
        }
        return DispatchGuard(
            persistenceGeneration = persistenceGeneration,
            cancellationRevision = cancellationRevision,
            conversationID = conversationID,
            scopes = scopes,
            blockCheckIds = blockCheckIds
        )
    }

    fun recordScopeCancellationLocked(scopes: Set<String>) {
        val rev = ++cancellationRevision
        cancelledScopeRevisions.addLast(rev to scopes)
        while (cancelledScopeRevisions.size > MAX_CANCELLED_SCOPE_REVISIONS) {
            val (oldestRev, _) = cancelledScopeRevisions.removeFirst()
            if (oldestRev > evictedCancellationRevision) {
                evictedCancellationRevision = oldestRev
            }
        }
    }

    fun isDispatchCancelledLocked(guard: DispatchGuard): Boolean {
        if (guard.persistenceGeneration != persistenceGeneration) return true
        if (guard.cancellationRevision < evictedCancellationRevision) return true
        for ((rev, cancelledScopes) in cancelledScopeRevisions) {
            if (rev <= guard.cancellationRevision) continue
            if (cancelledScopes.any { it in guard.scopes } ||
                (guard.conversationID.isNotEmpty() && scopeResolver.bucketMatchesPeer(guard.conversationID, cancelledScopes))
            ) {
                return true
            }
        }
        return false
    }

    private companion object {
        const val MAX_CANCELLED_SCOPE_REVISIONS = 256
    }
}
