package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlin.math.abs

private const val GATEWAY_BACKFILL_WINDOW_SECONDS = 15L * 60L
private const val GATEWAY_CACHED_ROOT_MAX_AGE_SECONDS = 24L * 60L * 60L

/** Hands the place's events to the Internet Gateway for nearby offline peers. */
internal class PlaceFeedGatewayForwarder(private val timeline: PlaceFeedTimelineStore) {

    private val forwardedRootIds = mutableSetOf<String>()

    fun shouldForward(
        event: NostrEvent,
        nowSeconds: Long,
        allowHistoricalGatewayForward: Boolean
    ): Boolean {
        if (allowHistoricalGatewayForward) return true
        return abs(nowSeconds - event.createdAt.toLong()) <= GATEWAY_BACKFILL_WINDOW_SECONDS
    }

    /**
     * Forwards [event] to the Internet Gateway and, when [event] is a live reply or reaction
     * pointing at a cached top-level root post that was skipped during backfill (> 15 min old),
     * forwards that cached root once first (within the 24h gateway downlink window and NIP-40
     * expiration bounds) so offline peers do not receive orphan replies or reactions.
     */
    fun forwardWithCachedRoot(
        deps: PlaceFeedDependencies,
        event: NostrEvent,
        matchedCell: String,
        token: Long?
    ) {
        val nowSeconds = deps.nowSeconds()
        val referencedRootId = when (event.kind) {
            NostrKind.TEXT_NOTE -> NostrProtocol.parseThreadReference(event.tags)?.rootEventID?.lowercase()
            NostrKind.REACTION -> NostrProtocol.parseReactionTarget(event)?.targetEventID?.lowercase()
            else -> null
        }
        if (referencedRootId != null && referencedRootId !in forwardedRootIds) {
            val cached = timeline.notes.cachedRoot(referencedRootId)
            if (cached != null && !timeline.deletions.isDeleted(referencedRootId)) {
                val notExpired = cached.expiresAtSeconds == null || cached.expiresAtSeconds > nowSeconds
                val ageDeltaSec = nowSeconds - cached.event.createdAt.toLong()
                val withinGatewayWindow = ageDeltaSec <= GATEWAY_CACHED_ROOT_MAX_AGE_SECONDS &&
                    ageDeltaSec >= -GATEWAY_BACKFILL_WINDOW_SECONDS
                if (notExpired && withinGatewayWindow && (token == null || deps.acceptsLiveLocationToken(token))) {
                    forwardedRootIds.add(referencedRootId)
                    runCatching { deps.onRelayEventForGateway(cached.event, cached.geohash, token) }
                        .onFailure { deps.logWarn("Failed to forward cached Place Feed root to gateway: ${it.message}") }
                }
            }
        }
        if (event.kind == NostrKind.TEXT_NOTE && referencedRootId == null) {
            forwardedRootIds.add(event.id.lowercase())
        }
        if (token == null || deps.acceptsLiveLocationToken(token)) {
            runCatching { deps.onRelayEventForGateway(event, matchedCell, token) }
                .onFailure { deps.logWarn("Failed to forward Place Feed event to gateway: ${it.message}") }
        }
    }

    fun clear() {
        forwardedRootIds.clear()
    }
}
