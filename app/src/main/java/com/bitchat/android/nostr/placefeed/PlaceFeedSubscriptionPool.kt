package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The relay subscriptions of the open place, and the one ordered queue their traffic goes
 * through until it is verified. Confined to the manager's (main) thread.
 */
internal class PlaceFeedSubscriptionPool(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession
) {
    /** Inbound relay traffic for the active subscription, consumed in arrival order. */
    sealed interface Inbound {
        val subId: String
        data class Event(override val subId: String, val event: NostrEvent) : Inbound
        data class Eose(override val subId: String, val relays: List<String>) : Inbound
    }

    /** The posts subscription; its EOSE completes the initial load. */
    var postsSubscriptionId: String? = null
        private set
    var engagementSubscriptionId: String? = null
        private set
    /** Engagement and one-shot missing-post subscriptions belonging to the same session. */
    private val auxSubscriptionIds = mutableSetOf<String>()
    var inboundChannel: Channel<Inbound>? = null
        private set
    private var inboundJob: Job? = null

    // Opaque subscription IDs avoid echoing the geohash in NIP-01 REQ IDs.
    private fun newSubscriptionId(): String = "pfeed-${UUID.randomUUID().toString().take(12)}"

    fun newPostsSubscription(): String =
        newSubscriptionId().also { postsSubscriptionId = it }

    fun newEngagementSubscription(): String {
        val subId = newAuxSubscription()
        engagementSubscriptionId = subId
        return subId
    }

    fun newAuxSubscription(): String =
        newSubscriptionId().also { auxSubscriptionIds.add(it) }

    private fun isOpen(subId: String): Boolean =
        subId == postsSubscriptionId || subId in auxSubscriptionIds

    fun subscribeInto(
        deps: PlaceFeedDependencies,
        inbound: Channel<Inbound>,
        centerGeohash: String,
        relays: List<String>,
        token: Long?,
        subId: String,
        filter: NostrFilter
    ) {
        deps.subscribe(
            centerGeohash,
            filter,
            subId,
            relays,
            token,
            // May be called on a relay socket thread: only enqueue here. Events and EOSE share
            // one ordered queue so EOSE never overtakes events still being verified.
            { event -> inbound.trySend(Inbound.Event(subId, event)) },
            { inbound.trySend(Inbound.Eose(subId, relays)) }
        )
    }

    /** Traffic of [subId] is ignored from now on; the relays are not told. */
    fun forget(subId: String) {
        auxSubscriptionIds.remove(subId)
    }

    fun close(subId: String) {
        auxSubscriptionIds.remove(subId)
        runCatching { session.dependencies?.unsubscribe?.invoke(subId) }
    }

    fun closeAll() {
        stopInboundConsumer()
        postsSubscriptionId?.let { subId ->
            runCatching { session.dependencies?.unsubscribe?.invoke(subId) }
            postsSubscriptionId = null
        }
        for (subId in auxSubscriptionIds) {
            runCatching { session.dependencies?.unsubscribe?.invoke(subId) }
        }
        auxSubscriptionIds.clear()
        engagementSubscriptionId = null
    }

    /**
     * Starts consuming relay traffic. [onEvent] gets events of subscriptions still open, with a
     * valid signature; [onEose] gets each relay's end of stored events.
     */
    fun startInboundConsumer(
        deps: PlaceFeedDependencies,
        onEvent: (subId: String, event: NostrEvent) -> Unit,
        onEose: (subId: String, relays: List<String>) -> Unit
    ): Channel<Inbound> {
        stopInboundConsumer()
        val channel = Channel<Inbound>(Channel.UNLIMITED)
        inboundChannel = channel
        inboundJob = scope.launch {
            for (item in channel) {
                if (!isOpen(item.subId)) continue
                when (item) {
                    is Inbound.Event -> {
                        val valid = withContext(deps.verifyDispatcher) {
                            runCatching { deps.verifySignature(item.event) }.getOrDefault(false)
                        }
                        if (!valid) {
                            deps.logWarn("Rejected Place Feed event with invalid signature")
                            continue
                        }
                        if (isOpen(item.subId)) onEvent(item.subId, item.event)
                    }
                    is Inbound.Eose -> onEose(item.subId, item.relays)
                }
            }
        }
        return channel
    }

    private fun stopInboundConsumer() {
        inboundChannel?.close()
        inboundChannel = null
        inboundJob?.cancel()
        inboundJob = null
    }
}
