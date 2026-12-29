package com.bitchat.android.net

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Whether the phone has a default network meant for internet access. Such a network can still be
 * dead, which only failing connects reveal. Reports true if Android cannot be asked.
 */
internal fun networkAvailability(application: Application): Flow<Boolean> = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(capabilities.offersInternet())
        }

        // For the default network this means that no other network has replaced it.
        override fun onLost(network: Network) {
            trySend(false)
        }
    }
    val connectivity =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val registered = try {
        // Android calls back at once if there is a network, but stays silent if there is none.
        val network = connectivity?.activeNetwork
        trySend(
            connectivity == null || network != null &&
                connectivity.getNetworkCapabilities(network)?.offersInternet() != false
        )
        connectivity?.registerDefaultNetworkCallback(callback)
        connectivity != null
    } catch (e: RuntimeException) {
        Log.w("NetworkAvailability", "Cannot observe the network: ${e.javaClass.simpleName}")
        trySend(true)
        false
    }
    awaitClose {
        if (registered) connectivity?.unregisterNetworkCallback(callback)
    }
}.conflate().distinctUntilChanged()

private fun NetworkCapabilities.offersInternet(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
