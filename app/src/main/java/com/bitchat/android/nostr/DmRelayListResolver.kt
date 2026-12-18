package com.bitchat.android.nostr

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded, deduplicated one-shot resolver for NIP-17 kind-10050 recipient DM relay lists.
 *
 * Queries default relays for a recipient's kind-10050 event, verifies the event signature and
 * public-internet `wss://` relay URLs via [NostrProtocol.parseDmRelayList], caches verified hints
 * in [NostrPeerInteropStore], and unsubscribes on the first valid newer event or after a short
 * bounded timeout.
 */
class DmRelayListResolver internal constructor(
    private val subscribe: (
        filter: NostrFilter,
        id: String,
        targetRelayUrls: List<String>,
        handler: (NostrEvent) -> Unit
    ) -> Unit,
    private val unsubscribe: (String) -> Unit,
    private val peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val lookupTimeoutMs: Long = DEFAULT_LOOKUP_TIMEOUT_MS,
    private val queryCooldownMs: Long = DEFAULT_QUERY_COOLDOWN_MS,
    private val relayTargetsProvider: () -> List<String> = { NostrRelayManager.defaultRelays() }
) {
    companion object {
        const val DEFAULT_LOOKUP_TIMEOUT_MS = 4_000L
        const val DEFAULT_QUERY_COOLDOWN_MS = 10 * 60 * 1000L
        private const val MAX_TRACKED_PUBKEYS = 1024
        private const val MAX_CONCURRENT_LOOKUPS = 8
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

        @Volatile
        private var INSTANCE: DmRelayListResolver? = null

        fun getInstance(context: Context): DmRelayListResolver {
            val appContext = context.applicationContext
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DmRelayListResolver(
                    subscribe = { filter, id, targetRelays, handler ->
                        NostrRelayManager.getInstance(appContext).subscribe(
                            filter = filter,
                            id = id,
                            handler = handler,
                            targetRelayUrls = targetRelays,
                            owner = NostrRelayManager.OWNER_BACKGROUND
                        )
                    },
                    unsubscribe = { id ->
                        NostrRelayManager.getInstance(appContext).unsubscribe(id)
                    }
                ).also { INSTANCE = it }
            }
        }
    }

    private data class ActiveLookup(
        val subscriptionId: String,
        val job: Job,
        val generation: Long
    )

    private val lock = Any()
    private val lastQueriedAtMs = LinkedHashMap<String, Long>()
    private val bestCreatedAtByPubkey = LinkedHashMap<String, Int>()
    private val inFlight = ConcurrentHashMap<String, ActiveLookup>()
    private val generation = AtomicLong(0L)

    /**
     * Triggers a bounded one-shot kind-10050 lookup for [pubkeyHex] unless a lookup is already
     * in flight or was performed within [queryCooldownMs].
     *
     * Returns `true` if a new subscription was started, `false` if skipped.
     */
    fun resolveIfStale(
        pubkeyHex: String,
        onResolved: ((List<String>) -> Unit)? = null
    ): Boolean {
        val normalized = pubkeyHex.trim().lowercase()
        if (!HEX_64_REGEX.matches(normalized)) return false

        val targets = relayTargetsProvider()
        if (targets.isEmpty()) return false

        val now = clockMs()
        val currentGen = generation.get()
        val subscriptionId: String
        synchronized(lock) {
            if (inFlight.containsKey(normalized)) return false
            if (inFlight.size >= MAX_CONCURRENT_LOOKUPS) return false
            val lastQueried = lastQueriedAtMs[normalized]
            if (lastQueried != null && now - lastQueried < queryCooldownMs) return false

            putBounded(lastQueriedAtMs, normalized, now)
            subscriptionId = "dm-relays-${normalized.take(12)}-${UUID.randomUUID().toString().take(8)}"
        }

        val filter = NostrFilter.dmRelayListsFor(listOf(normalized), limit = 1)

        val timeoutJob = scope.launch {
            delay(lookupTimeoutMs)
            finishLookup(normalized, subscriptionId)
        }
        inFlight[normalized] = ActiveLookup(subscriptionId, timeoutJob, currentGen)

        runCatching {
            subscribe(filter, subscriptionId, targets) { event ->
                if (generation.get() != currentGen) return@subscribe
                if (!event.pubkey.equals(normalized, ignoreCase = true)) return@subscribe
                val parsedRelays = NostrProtocol.parseDmRelayList(event)
                if (parsedRelays.isEmpty()) return@subscribe

                val isNewer = synchronized(lock) {
                    if (generation.get() != currentGen) return@synchronized false
                    val previousCreatedAt = bestCreatedAtByPubkey[normalized]
                    if (previousCreatedAt != null && event.createdAt < previousCreatedAt) {
                        false
                    } else {
                        putBounded(bestCreatedAtByPubkey, normalized, event.createdAt)
                        true
                    }
                }
                if (isNewer) {
                    peerInteropStore.recordDmRelays(parsedRelays, normalized)
                    finishLookup(normalized, subscriptionId)
                    onResolved?.invoke(parsedRelays)
                }
            }
        }.onFailure {
            finishLookup(normalized, subscriptionId)
        }

        return true
    }

    /** Cancels all active lookups and clears cached query state (called during panic wipe). */
    fun clear() {
        generation.incrementAndGet()
        val active = synchronized(lock) {
            lastQueriedAtMs.clear()
            bestCreatedAtByPubkey.clear()
            val snapshot = inFlight.values.toList()
            inFlight.clear()
            snapshot
        }
        active.forEach { lookup ->
            lookup.job.cancel()
            runCatching { unsubscribe(lookup.subscriptionId) }
        }
    }

    private fun finishLookup(normalizedPubkey: String, subscriptionId: String) {
        var removedLookup: ActiveLookup? = null
        inFlight.compute(normalizedPubkey) { _, current ->
            if (current != null && current.subscriptionId == subscriptionId) {
                removedLookup = current
                null
            } else {
                current
            }
        }
        removedLookup?.let {
            it.job.cancel()
            runCatching { unsubscribe(it.subscriptionId) }
        }
    }

    private fun <V> putBounded(map: LinkedHashMap<String, V>, key: String, value: V) {
        if (map.containsKey(key)) {
            map.remove(key)
        } else {
            while (map.size >= MAX_TRACKED_PUBKEYS) {
                val eldest = map.keys.firstOrNull() ?: break
                map.remove(eldest)
            }
        }
        map[key] = value
    }
}
