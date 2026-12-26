package com.bitchat.android.wifiaware

import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.NetworkSpecifier

/** What the server and the client side of a data path ask the system for. */
internal object WifiAwareDataPathRequest {
    const val PSK = "bitchat_secret"
    const val TIMEOUT_MS = 30_000

    // Default capabilities include NET_CAPABILITY_NOT_VPN.
    // Keeping defaults for hardware interface handle acquisition compatibility with global VPNs.
    fun build(specifier: NetworkSpecifier): NetworkRequest = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
        .setNetworkSpecifier(specifier)
        .build()
}
