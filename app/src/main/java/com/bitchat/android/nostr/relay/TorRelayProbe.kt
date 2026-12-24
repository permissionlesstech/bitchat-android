package com.bitchat.android.nostr.relay

import com.bitchat.android.net.TorCircuitHealth
import com.bitchat.android.net.TorCircuits
import com.bitchat.android.nostr.relay.NostrRelayManager.Relay
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.job
import okhttp3.Request

/** Finds out how Tor is doing by trying relays in use, when [TorProbePolicy] says so. */
internal class TorRelayProbe(
    private val relaysList: List<Relay>,
    private val scope: CoroutineScope,
    private val state: RelaySessionState,
    private val appEnvironment: RelayAppEnvironment,
    private val leases: RelayLeaseRegistry,
    private val sockets: RelaySockets,
    private val connector: RelayConnector,
    private val reconnects: RelayReconnectScheduler,
    private val tryTorCircuit: suspend (host: String, port: Int) -> Unit
) {
    private val openRelayTries = ConcurrentHashMap.newKeySet<Job>()

    suspend fun followTorHealth(torCircuits: Flow<TorCircuits>) {
        var wasFailing = false
        torCircuits.distinctUntilChanged().collectLatest { (health) ->
            // One relay's retry is enough to show that Tor recovered from an outage. The
            // others would otherwise sit out the backoff they built up during it.
            val recovered = wasFailing && health != TorCircuitHealth.FAILING
            wasFailing = health == TorCircuitHealth.FAILING
            if (recovered) reconnects.reconnectDisconnectedRelays(resetBackoff = true)
            probeTor(health)
        }
    }

    fun cancelOpenRelayTries() {
        openRelayTries.forEach(Job::cancel)
    }

    /** Tries one relay after another for as long as [health] leaves a question open. */
    private suspend fun probeTor(health: TorCircuitHealth) {
        val probed = mutableListOf<String>()
        var probes = 0
        var elapsedMs = 0L
        while (true) {
            val delayMs = TorProbePolicy.nextDelayMs(health, probes, elapsedMs, appEnvironment.isAppBackgrounded())
                ?: return
            delay(delayMs)
            elapsedMs += delayMs
            if (!state.desiredConnected.get() || !state.networkAvailable.get()) continue
            val relay = nextRelayToProbe(probed) ?: continue
            probes++
            probed.remove(relay.url)
            probed.add(relay.url)
            // Not children of this coroutine: an answer ends the probing, but not the connect.
            if (relay.isConnected) {
                connector.launchIfAllowed(scope, relay.url) { tryOpenRelay(relay.url) }
            } else {
                reconnects.cancel(relay.url)
                connector.launchIfAllowed(scope, relay.url) { connector.connectToRelay(relay.url, it) }
            }
        }
    }

    /** An open socket reveals nothing by itself: it may be idle, or dead unnoticed. */
    private suspend fun tryOpenRelay(url: String) {
        val job = currentCoroutineContext().job
        openRelayTries.add(job)
        try {
            if (!state.desiredConnected.get() || !state.networkAvailable.get()) return
            val address = Request.Builder().url(url).build().url
            tryTorCircuit(address.host, address.port)
        } finally {
            openRelayTries.remove(job)
        }
    }

    /**
     * The relay tried longest ago, because only different relays settle the matter. Relays that are
     * connecting are left out, as they will have an answer soon.
     */
    private fun nextRelayToProbe(probed: List<String>): Relay? {
        val candidates = synchronized(relaysList) {
            relaysList
                .sortedWith(compareBy({ probed.indexOf(it.url) }, { it.lastDisconnectedAt ?: 0L }))
                .map { it.copy() }
        }
        return candidates.firstOrNull {
            it.isConnected == sockets.connections.containsKey(it.url) &&
                leases.authorizeRelayConnection(it.url).first
        }
    }
}
