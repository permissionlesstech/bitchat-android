package com.bitchat.android.nostr.relay

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Pauses reconnecting while the device is offline, and hurries it when network or user come back. */
internal class RelayConnectivityMonitor(
    private val scope: CoroutineScope,
    private val state: RelaySessionState,
    private val appEnvironment: RelayAppEnvironment,
    private val reconnects: RelayReconnectScheduler
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    private val networkCallbackRegistered = AtomicBoolean(false)
    private val backgroundObserverStarted = AtomicBoolean(false)
    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null

    fun ensureBackgroundObserverRegistered() {
        val bgFlow = appEnvironment.backgroundChanges ?: return
        if (!backgroundObserverStarted.compareAndSet(false, true)) return
        scope.launch {
            var wasBackground = appEnvironment.isAppBackgrounded()
            bgFlow.collect { nowBackground ->
                if (wasBackground && !nowBackground &&
                    state.desiredConnected.get() && state.networkAvailable.get()
                ) {
                    // Cancel long background backoff timers and recover disconnected relays immediately on foregrounding.
                    reconnects.cancelAll()
                    reconnects.reconnectDisconnectedRelays(resetBackoff = true)
                }
                wasBackground = nowBackground
            }
        }
    }

    fun ensureNetworkCallbackRegistered() {
        val ctx = appEnvironment.appContext ?: return
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: run {
                networkCallbackRegistered.set(false)
                return
            }
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            state.networkAvailable.set(
                activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
            )
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wasOffline = !state.networkAvailable.getAndSet(true)
                    if (state.desiredConnected.get() && wasOffline) {
                        Log.i(TAG, "Network restored; reconnecting disconnected Nostr relays")
                        reconnects.reconnectDisconnectedRelays(resetBackoff = true)
                    }
                }

                override fun onLost(network: Network) {
                    val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (_: Exception) { null }
                    val stillOnline = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                    if (!stillOnline) {
                        state.networkAvailable.set(false)
                        // Pause reconnect timers while completely offline to avoid burning Tor/CPU.
                        reconnects.cancelAll()
                    }
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            connectivityCallback = callback
        } catch (e: Exception) {
            networkCallbackRegistered.set(false)
            state.networkAvailable.set(true)
        }
    }
}
