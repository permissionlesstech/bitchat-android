package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Sends signed events to a cell's relays, or to a nearby mesh gateway while none is connected,
 * and tracks the publishing work so a panic wipe can cancel it.
 */
internal class PlaceFeedEventSender(
    private val scope: CoroutineScope,
    private val gatewayForwarder: PlaceFeedGatewayForwarder
) {
    private val inFlightJobs = mutableSetOf<Job>()

    /**
     * Relays for an event about a post in [targetGeohash]: that cell's closest relays (where its
     * own readers look) plus the viewer's [centerGeohash] relays (where this feed subscribes).
     */
    fun relaysForTarget(
        deps: PlaceFeedDependencies,
        centerGeohash: String,
        targetGeohash: String
    ): List<String> {
        val center = deps.closestRelays(centerGeohash)
        if (targetGeohash == centerGeohash) return center
        val target = deps.closestRelays(targetGeohash)
        return (target + center).distinct()
    }

    /**
     * Sends [event] to [relays]. The session's subscription only connects the center cell's
     * relays, and sends queue for relays without a socket, so a neighboring [cell]'s relays are
     * connected first; its queued deliveries drain once they connect.
     */
    suspend fun publishToCell(
        deps: PlaceFeedDependencies,
        event: NostrEvent,
        relays: List<String>,
        token: Long?,
        cell: String,
        centerGeohash: String
    ): Boolean {
        val hasRelays = relays.isNotEmpty()
        if (hasRelays) {
            if (cell != centerGeohash) {
                runCatching { deps.connectRelaysForCell(cell, token) }
                    .onFailure { deps.logWarn("Failed to connect Place Feed cell relays: ${it.message}") }
            }
            deps.sendEvent(event, relays, token)
        }
        val relayConnected = hasRelays && deps.anyRelayConnected(relays)
        if (!relayConnected) {
            val uplinked = if (token == null || deps.acceptsLiveLocationToken(token)) {
                runCatching { deps.uplinkViaMesh(event, cell, token) }
                    .onFailure { deps.logWarn("Failed to uplink Place Feed event via mesh gateway: ${it.message}") }
                    .getOrDefault(false)
            } else {
                false
            }
            return hasRelays || uplinked
        }
        if (token == null || deps.acceptsLiveLocationToken(token)) {
            // Our optimistic local echo records our own event ID before relays echo it back;
            // forward to the gateway so nearby offline peers in this place also receive it.
            gatewayForwarder.forwardWithCachedRoot(deps, event, cell, token)
        }
        return true
    }

    /** Launches publishing work that panic wipe can cancel. */
    fun launchTracked(block: suspend CoroutineScope.() -> Unit): Job {
        val job = scope.launch(block = block)
        inFlightJobs.add(job)
        job.invokeOnCompletion { scope.launch { inFlightJobs.remove(job) } }
        return job
    }

    fun cancelAll() {
        inFlightJobs.toList().forEach { it.cancel() }
        inFlightJobs.clear()
    }
}
