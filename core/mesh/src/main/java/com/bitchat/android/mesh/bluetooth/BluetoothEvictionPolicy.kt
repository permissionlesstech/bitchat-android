package com.bitchat.android.mesh.bluetooth

import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection

/** Chooses the links to give up when there are more than the settings allow. */
internal object BluetoothEvictionPolicy {
    /**
     * Calculate which connections should be evicted to satisfy limits.
     *
     * 1. Enforce role limits ([maxClient], [maxServer]), prioritizing redundant links (dual-role
     *    links whose sibling in the opposite role is ready) and unsubscribed servers before
     *    evicting sole connections to unique peers.
     * 2. Enforce overall limit ([maxOverall]), preferring clients over servers and redundant links
     *    over sole links.
     */
    fun getConnectionsToEvict(
        snapshot: Map<String, BluetoothAddressLinks>,
        maxOverall: Int,
        maxServer: Int,
        maxClient: Int
    ): List<DeviceConnection> {
        val currentDevices = snapshot.values.flatMap { it.all() }
        val toEvict = LinkedHashSet<DeviceConnection>()

        fun hasSubscribedServerSibling(conn: DeviceConnection): Boolean {
            val server = snapshot[conn.device.address]?.server ?: return false
            return server.isSubscribed && server !in toEvict
        }

        fun hasReadyClientSibling(conn: DeviceConnection): Boolean {
            val client = snapshot[conn.device.address]?.client ?: return false
            return client.isReady && client !in toEvict
        }

        val clientOrder = compareByDescending<DeviceConnection> { hasSubscribedServerSibling(it) }
            .thenBy { it.connectedAt }
        val serverOrder = compareBy<DeviceConnection> { it.isSubscribed }
            .thenByDescending { hasReadyClientSibling(it) }
            .thenBy { it.connectedAt }

        // 1. Enforce role limits
        val clients = currentDevices.filter { it.isClient }.sortedWith(clientOrder)
        if (clients.size > maxClient) {
            toEvict.addAll(clients.take(clients.size - maxClient))
        }

        val servers = currentDevices.filter { !it.isClient }.sortedWith(serverOrder)
        if (servers.size > maxServer) {
            toEvict.addAll(servers.take(servers.size - maxServer))
        }

        // 2. Enforce overall limit, preferring redundant clients -> sole clients -> servers
        val remaining = currentDevices.filter { it !in toEvict }
        if (remaining.size > maxOverall) {
            var needed = remaining.size - maxOverall
            val fromClients = remaining.filter { it.isClient }.sortedWith(clientOrder).take(needed)
            toEvict.addAll(fromClients)
            needed -= fromClients.size

            if (needed > 0) {
                val fromServers = remaining.filter { !it.isClient }.sortedWith(serverOrder).take(needed)
                toEvict.addAll(fromServers)
            }
        }

        return toEvict.toList()
    }
}
