package com.bitchat.android.nostr.dm

import android.content.Context
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.NostrRelayManager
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
 * in [NostrPeerInteropStore], and unsubscribes on the first valid event newer than any seen before
 * (repeats of the known version are ignored) or after a short bounded timeout.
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
        /** A group send needs up to one lookup per member; groups hold at most 64. */
        private const val MAX_PENDING_LOOKUPS = 128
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

    private class ActiveLookup(
        val subscriptionId: String,
        val generation: Long,
        /** Callers waiting for this lookup's result. Guarded by [lock]. */
        val waiters: MutableList<(List<String>) -> Unit>
    ) {
        @Volatile
        var job: Job? = null
    }

    private val lock = Any()
    private val lastQueriedAtMs = LinkedHashMap<String, Long>()
    private val bestCreatedAtByPubkey = LinkedHashMap<String, Int>()
    private val inFlight = ConcurrentHashMap<String, ActiveLookup>()
    /** Lookups waiting for a free slot, oldest first, with their waiters. Guarded by [lock]. */
    private val pendingLookups = LinkedHashMap<String, MutableList<(List<String>) -> Unit>>()
    private val generation = AtomicLong(0L)

    /**
     * Refreshes [pubkeyHex]'s kind-10050 list (subject to the cooldown) and passes the inbox
     * relays that [alreadySentTo] lacks to [deliver], so events already published to the default
     * and cached relays also reach an inbox the recipient only just advertised.
     */
    fun deliverToMissedInboxRelays(
        pubkeyHex: String,
        alreadySentTo: List<String>,
        deliver: (missedRelays: List<String>) -> Unit
    ) {
        resolveIfStale(pubkeyHex) { resolvedRelays ->
            val missedRelays = resolvedRelays.filterNot { it in alreadySentTo }
            if (missedRelays.isNotEmpty()) deliver(missedRelays)
        }
    }

    /**
     * Triggers a bounded one-shot kind-10050 lookup for [pubkeyHex] unless one was performed
     * within [queryCooldownMs].
     *
     * [onResolved] receives the stored (sanitized) relay list once, when a newer list is found.
     * If a lookup for [pubkeyHex] is already in flight or waiting, [onResolved] joins it instead
     * of being dropped. While [MAX_CONCURRENT_LOOKUPS] lookups run, new ones wait in a queue of
     * at most [MAX_PENDING_LOOKUPS] keys and start as slots free up; past that, the oldest waiting
     * key is dropped. [onResolved] is not called when the lookup is skipped, dropped, times out
     * or finds nothing.
     *
     * Returns `true` if a new subscription was started, `false` if skipped, queued or joined.
     */
    fun resolveIfStale(
        pubkeyHex: String,
        onResolved: ((List<String>) -> Unit)? = null
    ): Boolean {
        val normalized = pubkeyHex.trim().lowercase()
        if (!HEX_64_REGEX.matches(normalized)) return false
        if (relayTargetsProvider().isEmpty()) return false

        val lookup = synchronized(lock) {
            inFlight[normalized]?.let { active ->
                onResolved?.let(active.waiters::add)
                return false
            }
            pendingLookups[normalized]?.let { waiters ->
                onResolved?.let(waiters::add)
                return false
            }
            if (isCoolingDownLocked(normalized)) return false
            if (inFlight.size >= MAX_CONCURRENT_LOOKUPS) {
                while (pendingLookups.size >= MAX_PENDING_LOOKUPS) {
                    val oldest = pendingLookups.keys.firstOrNull() ?: break
                    pendingLookups.remove(oldest)
                }
                pendingLookups[normalized] = listOfNotNull(onResolved).toMutableList()
                return false
            }
            beginLookupLocked(normalized, listOfNotNull(onResolved))
        }
        runLookup(normalized, lookup)
        return true
    }

    private fun isCoolingDownLocked(normalizedPubkey: String): Boolean {
        val lastQueried = lastQueriedAtMs[normalizedPubkey] ?: return false
        return clockMs() - lastQueried < queryCooldownMs
    }

    private fun beginLookupLocked(
        normalizedPubkey: String,
        waiters: List<(List<String>) -> Unit>
    ): ActiveLookup {
        putBounded(lastQueriedAtMs, normalizedPubkey, clockMs())
        val lookup = ActiveLookup(
            subscriptionId = "dm-relays-${normalizedPubkey.take(12)}-${UUID.randomUUID().toString().take(8)}",
            generation = generation.get(),
            waiters = waiters.toMutableList()
        )
        inFlight[normalizedPubkey] = lookup
        return lookup
    }

    /** Starts queued lookups while slots are free. Returns them to be run outside [lock]. */
    private fun startQueuedLookupsLocked(): List<Pair<String, ActiveLookup>> {
        val started = mutableListOf<Pair<String, ActiveLookup>>()
        while (inFlight.size < MAX_CONCURRENT_LOOKUPS) {
            val next = pendingLookups.keys.firstOrNull() ?: break
            val waiters = pendingLookups.remove(next) ?: continue
            if (inFlight.containsKey(next) || isCoolingDownLocked(next)) continue
            started += next to beginLookupLocked(next, waiters)
        }
        return started
    }

    private fun runLookup(normalized: String, lookup: ActiveLookup) {
        val subscriptionId = lookup.subscriptionId
        val lookupGeneration = lookup.generation
        val targets = relayTargetsProvider()
        if (targets.isEmpty()) {
            finishLookup(normalized, subscriptionId)
            return
        }
        val filter = NostrFilter.dmRelayListsFor(listOf(normalized), limit = 1)

        lookup.job = scope.launch {
            delay(lookupTimeoutMs)
            finishLookup(normalized, subscriptionId)
        }

        runCatching {
            subscribe(filter, subscriptionId, targets) { event ->
                if (generation.get() != lookupGeneration) return@subscribe
                if (!event.pubkey.equals(normalized, ignoreCase = true)) return@subscribe
                val parsedRelays = NostrProtocol.parseDmRelayList(event)
                if (parsedRelays.isEmpty()) return@subscribe

                val isNewer = synchronized(lock) {
                    if (generation.get() != lookupGeneration) return@synchronized false
                    val previousCreatedAt = bestCreatedAtByPubkey[normalized]
                    // A repeat of the version already seen must not end the lookup: another
                    // relay may still deliver the replacement list within the timeout.
                    if (previousCreatedAt != null && event.createdAt <= previousCreatedAt) {
                        false
                    } else {
                        putBounded(bestCreatedAtByPubkey, normalized, event.createdAt)
                        true
                    }
                }
                if (isNewer) {
                    peerInteropStore.recordDmRelays(parsedRelays, normalized)
                    val stored = peerInteropStore.dmRelays(normalized)
                    finishLookup(normalized, subscriptionId).forEach { waiter ->
                        runCatching { waiter(stored) }
                    }
                }
            }
        }.onFailure {
            finishLookup(normalized, subscriptionId)
        }
    }

    /** Cancels all active lookups and clears cached query state (called during panic wipe). */
    fun clear() {
        generation.incrementAndGet()
        val active = synchronized(lock) {
            lastQueriedAtMs.clear()
            bestCreatedAtByPubkey.clear()
            pendingLookups.clear()
            val snapshot = inFlight.values.toList()
            inFlight.clear()
            snapshot
        }
        active.forEach { lookup ->
            lookup.job?.cancel()
            runCatching { unsubscribe(lookup.subscriptionId) }
        }
    }

    /** Ends the lookup if it is still current and returns its waiters, which run at most once. */
    private fun finishLookup(
        normalizedPubkey: String,
        subscriptionId: String
    ): List<(List<String>) -> Unit> {
        val (removed, waiters, started) = synchronized(lock) {
            val current = inFlight[normalizedPubkey]
                ?.takeIf { it.subscriptionId == subscriptionId }
                ?: return emptyList()
            inFlight.remove(normalizedPubkey)
            val waiters = current.waiters.toList().also { current.waiters.clear() }
            Triple(current, waiters, startQueuedLookupsLocked())
        }
        removed.job?.cancel()
        runCatching { unsubscribe(removed.subscriptionId) }
        started.forEach { (pubkey, lookup) -> runLookup(pubkey, lookup) }
        return waiters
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
