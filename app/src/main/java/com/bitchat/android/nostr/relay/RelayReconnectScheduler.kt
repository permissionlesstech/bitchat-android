package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.relay.NostrRelayManager.Relay
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Brings lost relays back with a growing delay between attempts ([RelayReconnectPolicy]).
 *
 * In the background a relay that keeps failing waits much longer, as long as another connected
 * relay already does its work.
 */
internal class RelayReconnectScheduler(
    private val relaysList: MutableList<Relay>,
    private val scope: CoroutineScope,
    private val monotonicClockMs: () -> Long,
    private val state: RelaySessionState,
    private val appEnvironment: RelayAppEnvironment,
    private val leases: RelayLeaseRegistry,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val connector: RelayConnector,
    private val liveLocationJobs: LiveLocationConnectionJobs,
    private val activeSubscriptions: Map<String, SubscriptionInfo>
) {
    private companion object {
        const val TAG = "NostrRelayManager"
        // Only reset exponential reconnect backoff if a relay stayed connected at least this long.
        // Prevents flapping relays that accept WebSocket upgrade and immediately close from
        // spinning at INITIAL_BACKOFF_INTERVAL_MS (1s) forever through Tor.
        const val STABLE_CONNECTION_RESET_MS = 30_000L
        // When the app is in the background and at least one other relay is already healthy,
        // throttle persistently failing relays so dead endpoints stop waking Tor/TLS every 5m.
        const val BACKGROUND_DEAD_RELAY_BACKOFF_MS = 15 * 60_000L
        const val BACKGROUND_DEAD_RELAY_MIN_ATTEMPTS = 4
    }

    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private val backgroundThrottledRelays = ConcurrentHashMap.newKeySet<String>()

    fun reconnectDisconnectedRelays(resetBackoff: Boolean) {
        if (!state.desiredConnected.get()) return
        val snapshot = synchronized(relaysList) {
            if (resetBackoff) {
                relaysList.forEach { relay ->
                    if (!relay.isConnected) {
                        relay.reconnectAttempts = 0
                        relay.nextReconnectTime = null
                    }
                }
            }
            relaysList.map { it.url }
        }
        scope.launch {
            snapshot.forEach { url ->
                if (!state.desiredConnected.get()) return@launch
                if (!sockets.connections.containsKey(url)) {
                    connector.launchIfAllowed(this, url) { connector.connectToRelay(url, it) }
                }
            }
        }
    }

    fun cancelAll() {
        backgroundThrottledRelays.clear()
        reconnectJobs.values.forEach(Job::cancel)
        reconnectJobs.clear()
    }

    fun cancel(relayUrl: String) {
        unthrottle(relayUrl)
        cancelReconnect(relayUrl)
    }

    fun unthrottle(relayUrl: String) {
        backgroundThrottledRelays.remove(relayUrl)
    }

    fun cancelReconnect(relayUrl: String) {
        reconnectJobs.remove(relayUrl)?.cancel()
    }

    /** Schedules the next attempt after [relayUrl] disconnected or could not be reached. */
    fun onConnectionLost(
        relayUrl: String,
        error: Throwable,
        liveLocationToken: Long?
    ) {
        val nowWall = System.currentTimeMillis()
        val nowMono = monotonicClockMs()
        // Only treat a connection as stable if it was ACTUALLY open right before this disconnect
        // AND stayed open for at least STABLE_CONNECTION_RESET_MS on a monotonic clock. A relay
        // that never opened (or closed quickly) must continue backing off instead of resetting.
        val wasStable = synchronized(relaysList) {
            val relay = relaysList.find { it.url == relayUrl }
            relay != null &&
                relay.isConnected &&
                relay.lastConnectedMonoMs != null &&
                (nowMono - relay.lastConnectedMonoMs!!) >= STABLE_CONNECTION_RESET_MS
        }

        statuses.updateRelayStatus(relayUrl, false, error)
        // If this disconnect removed the last healthy alternative for a background-throttled relay,
        // wake that relay immediately instead of leaving it sitting on a 15-minute backoff timer.
        wakeDegradedBackgroundRelays()

        val (allowed, connectionToken) = leases.authorizeRelayConnection(relayUrl, liveLocationToken)
        if (!state.desiredConnected.get() ||
            !state.networkAvailable.get() ||
            !allowed
        ) {
            backgroundThrottledRelays.remove(relayUrl)
            return
        }

        // Every failure backs off and retries, including a name-resolution
        // failure: "unable to resolve host" is what this device reports when it
        // simply has no network, so treating it as permanent turns a walk
        // through a tunnel into a dead relay layer for the rest of the process.
        // Decide backoff AND register both throttle marker and reconnect job atomically under
        // synchronized(relaysList) so a concurrent disconnect/release/revoke cannot interleave
        // and miss waking this relay.
        var backoffInterval = 0L
        synchronized(relaysList) {
            val relay = relaysList.find { it.url == relayUrl } ?: return
            val previousAttempts = if (wasStable) 0 else relay.reconnectAttempts
            relay.reconnectAttempts = RelayReconnectPolicy.nextAttempt(previousAttempts)
            var delayMs = RelayReconnectPolicy.backoffMs(relay.reconnectAttempts)
            val isBackground = appEnvironment.isAppBackgrounded()
            var extendedBackgroundThrottle = false
            if (isBackground &&
                relay.reconnectAttempts >= BACKGROUND_DEAD_RELAY_MIN_ATTEMPTS &&
                hasHealthyAlternativeForRelayLocked(relayUrl)
            ) {
                delayMs = maxOf(delayMs, BACKGROUND_DEAD_RELAY_BACKOFF_MS)
                extendedBackgroundThrottle = true
            }
            relay.nextReconnectTime = nowWall + delayMs
            backoffInterval = delayMs

            if (extendedBackgroundThrottle) {
                backgroundThrottledRelays.add(relayUrl)
            } else {
                backgroundThrottledRelays.remove(relayUrl)
            }

            reconnectJobs.remove(relayUrl)?.cancel()
            val reconnectJob = scope.launch {
                delay(delayMs)
                backgroundThrottledRelays.remove(relayUrl)
                val (stillAllowed, currentToken) = leases.authorizeRelayConnection(relayUrl, connectionToken)
                if (state.desiredConnected.get() &&
                    state.networkAvailable.get() &&
                    stillAllowed
                ) {
                    connector.connectToRelay(relayUrl, currentToken)
                }
            }
            reconnectJobs[relayUrl] = reconnectJob
            liveLocationJobs.track(reconnectJob, connectionToken)
            reconnectJob.invokeOnCompletion { reconnectJobs.remove(relayUrl, reconnectJob) }
        }

        Log.d(TAG, "Scheduling Nostr relay reconnection in ${backoffInterval}ms")
    }

    /**
     * Cancel extended 15-minute background backoff timers for any throttled relay that no longer
     * has a healthy connected alternative (for example after the healthy relay disconnects,
     * is released/revoked, or a new subscription targets the throttled relay exclusively).
     */
    fun wakeDegradedBackgroundRelays() {
        if (!state.desiredConnected.get() || !state.networkAvailable.get()) return

        val relaysToWake = synchronized(relaysList) {
            if (backgroundThrottledRelays.isEmpty()) return
            val toWake = mutableListOf<String>()
            for (url in backgroundThrottledRelays.toList()) {
                if (!hasHealthyAlternativeForRelayLocked(url)) {
                    toWake.add(url)
                    backgroundThrottledRelays.remove(url)
                    reconnectJobs.remove(url)?.cancel()
                    relaysList.find { it.url == url }?.nextReconnectTime = null
                }
            }
            toWake
        }
        if (relaysToWake.isEmpty()) return

        statuses.updateRelaysList()

        scope.launch {
            relaysToWake.forEach { url ->
                if (!state.desiredConnected.get() || !state.networkAvailable.get()) return@launch
                if (!sockets.connections.containsKey(url)) {
                    val (allowed, liveToken) = leases.authorizeRelayConnection(url)
                    if (allowed) connector.launchConnect(this, url, liveToken)
                }
            }
        }
    }

    /**
     * Caller holds `synchronized(relaysList)`. Returns true only when another connected relay
     * already serves every active subscription that targets [relayUrl], so background dead-relay
     * throttling never defers a subscription's sole relay for 15 minutes.
     */
    private fun hasHealthyAlternativeForRelayLocked(relayUrl: String): Boolean {
        val connectedUrls = relaysList.filter { it.isConnected && it.url != relayUrl }
            .mapTo(HashSet()) { it.url }
        if (connectedUrls.isEmpty()) return false
        // Default relays back the account DM/group inbox (which subscribes with targetRelayUrls = null).
        // A connected geohash, Place Feed, Bridge, or peer extra relay is NOT a healthy alternative
        // for the default DM pool.
        if (relayUrl in DEFAULT_RELAYS && connectedUrls.none { it in DEFAULT_RELAYS }) {
            return false
        }
        for (sub in activeSubscriptions.values) {
            val targets = sub.targetRelayUrls
            if (targets != null && relayUrl in targets) {
                if (targets.none { it != relayUrl && it in connectedUrls }) {
                    return false
                }
            }
        }
        return true
    }
}
