package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks active Bluetooth GATT connections and handles link-scoped lifecycle cleanup.
 *
 * Android BLE peers routinely hold both an outbound GATT client connection and an inbound GATT
 * server connection to the same remote MAC address over one shared BLE ACL. Modeling each address
 * as an independent `(client, server)` slot pair keeps roles, server notification subscriptions,
 * and verified peer observations isolated while enforcing strict link-generation replacement
 * within each role.
 */
class BluetoothConnectionTracker(
    private val connectionScope: CoroutineScope,
    private val powerManager: PowerManager
) : MeshConnectionTracker(connectionScope, TAG) {

    companion object {
        private const val TAG = "BluetoothConnectionTracker"
        private const val CLEANUP_DELAY = com.bitchat.android.util.AppConstants.Mesh.CONNECTION_CLEANUP_DELAY_MS
    }

    enum class ConnectionRole {
        CLIENT,
        SERVER
    }

    /**
     * Consolidated GATT link state for one `(deviceAddress, role)` slot.
     */
    data class DeviceConnection(
        val device: BluetoothDevice,
        val gatt: BluetoothGatt? = null,
        val characteristic: BluetoothGattCharacteristic? = null,
        val rssi: Int = Int.MIN_VALUE,
        val role: ConnectionRole = ConnectionRole.SERVER,
        val connectedAt: Long = System.currentTimeMillis(),
        /** Unverified peer ID hint from BLE scan service data (client links only). */
        val peerID: String? = null,
        /** Unique to this GATT link generation, even when Android reuses the device address. */
        val linkID: String = UUID.randomUUID().toString(),
        /** Peer ID verified via a direct, non-relayed ANNOUNCE on this exact link. */
        val observedPeerID: String? = null,
        /** Timestamp of the most recent direct, non-relayed ANNOUNCE on this link (0 if none). */
        val lastObservedAt: Long = 0L,
        /** Server links only: whether the remote central enabled characteristic notifications. */
        val isSubscribed: Boolean = false
    ) {
        val freshnessAt: Long
            get() = if (lastObservedAt > 0L) lastObservedAt else connectedAt

        val isClient: Boolean
            get() = role == ConnectionRole.CLIENT

        val isReady: Boolean
            get() = when (role) {
                ConnectionRole.CLIENT -> gatt != null && characteristic != null
                ConnectionRole.SERVER -> isSubscribed
            }
    }

    private data class AddressLinks(
        val client: DeviceConnection? = null,
        val server: DeviceConnection? = null
    ) {
        fun get(role: ConnectionRole): DeviceConnection? = when (role) {
            ConnectionRole.CLIENT -> client
            ConnectionRole.SERVER -> server
        }

        fun with(conn: DeviceConnection): AddressLinks = when (conn.role) {
            ConnectionRole.CLIENT -> copy(client = conn)
            ConnectionRole.SERVER -> copy(server = conn)
        }

        fun without(role: ConnectionRole): AddressLinks = when (role) {
            ConnectionRole.CLIENT -> copy(client = null)
            ConnectionRole.SERVER -> copy(server = null)
        }

        fun findByLinkID(linkID: String): DeviceConnection? =
            client?.takeIf { it.linkID == linkID } ?: server?.takeIf { it.linkID == linkID }

        val isEmpty: Boolean
            get() = client == null && server == null

        val count: Int
            get() = (if (client != null) 1 else 0) + (if (server != null) 1 else 0)

        fun preferredObservedPeerID(): String? = server?.observedPeerID ?: client?.observedPeerID

        fun all(): List<DeviceConnection> = listOfNotNull(server, client)
    }

    private val connectionStateLock = Any()
    // Guarded exclusively by connectionStateLock.
    private val linksByAddress = HashMap<String, AddressLinks>()
    // RSSI tracking from scan results (for devices we discover before connecting or as servers).
    private val scanRSSI = ConcurrentHashMap<String, Int>()

    override fun start() {
        super.start()
    }

    override fun stop() {
        val connectionsToClose = clearAndSnapshotConnections()
        super.stop()
        closeClientConnections(connectionsToClose)
    }

    override fun isConnected(id: String): Boolean = synchronized(connectionStateLock) {
        linksByAddress.containsKey(id)
    }

    override fun disconnect(id: String) {
        val removed = removeAllConnectionsForAddress(id)
        closeClientConnections(removed)
        Log.d(TAG, "Requested disconnect for $id")
    }

    override fun getConnectionCount(): Int = synchronized(connectionStateLock) {
        linksByAddress.values.sumOf { it.count }
    }

    fun getConnectedDeviceCount(): Int = getConnectionCount()

    fun hasClientConnection(deviceAddress: String): Boolean = synchronized(connectionStateLock) {
        linksByAddress[deviceAddress]?.client != null
    }

    fun hasServerConnection(deviceAddress: String): Boolean = synchronized(connectionStateLock) {
        linksByAddress[deviceAddress]?.server != null
    }

    /**
     * Returns true when [deviceAddress] already has a usable link (an outbound client connection
     * or a subscribed inbound server connection). An unsubscribed server connection does not block
     * scanning from establishing a usable client link.
     */
    fun hasUsableConnection(deviceAddress: String): Boolean = synchronized(connectionStateLock) {
        val links = linksByAddress[deviceAddress] ?: return@synchronized false
        links.client != null || links.server?.isSubscribed == true
    }

    fun getServerLinkID(deviceAddress: String): String? = synchronized(connectionStateLock) {
        linksByAddress[deviceAddress]?.server?.linkID
    }

    /**
     * Register a connection in its role slot (`CLIENT` or `SERVER`).
     *
     * Adding one role preserves any live sibling link in the opposite role at the same address.
     * Replacing an existing same-role client link disconnects and schedules close on the displaced
     * [BluetoothGatt] handle so it cannot leak a native `client_if` slot.
     *
     * Returns the replaced link, which the caller must report as disconnected: Android will not,
     * and whatever is queued or remembered for it would otherwise stay forever.
     */
    fun addDeviceConnection(deviceAddress: String, deviceConn: DeviceConnection): DeviceConnection? {
        Log.d(TAG, "Tracker: Adding ${deviceConn.role} connection for $deviceAddress")
        val displaced = synchronized(connectionStateLock) {
            val existing = linksByAddress[deviceAddress] ?: AddressLinks()
            val previous = existing.get(deviceConn.role)
            linksByAddress[deviceAddress] = existing.with(deviceConn)
            previous
        }
        if (displaced != null && displaced.isClient && displaced.gatt != null && displaced.gatt !== deviceConn.gatt) {
            closeClientConnections(listOf(displaced))
        }
        return displaced
    }

    /**
     * Starts a new generation of the server link at [deviceAddress], for a peer whose app started
     * over while the radio link stayed up. Android reports nothing then, but what we knew about the
     * peer on that link no longer holds. Returns the replaced link, to be reported as disconnected.
     */
    fun renewServerConnection(deviceAddress: String, subscribed: Boolean): DeviceConnection? =
        synchronized(connectionStateLock) {
            val links = linksByAddress[deviceAddress] ?: return@synchronized null
            val replaced = links.server ?: return@synchronized null
            linksByAddress[deviceAddress] = links.with(
                DeviceConnection(
                    device = replaced.device,
                    rssi = replaced.rssi,
                    role = ConnectionRole.SERVER,
                    isSubscribed = subscribed
                )
            )
            replaced
        }

    fun updateDeviceConnectionIfCurrent(
        deviceAddress: String,
        linkID: String,
        update: (DeviceConnection) -> DeviceConnection
    ): Boolean = synchronized(connectionStateLock) {
        val links = linksByAddress[deviceAddress] ?: return@synchronized false
        val current = links.findByLinkID(linkID) ?: return@synchronized false
        val updated = update(current)
        if (updated.role != current.role || updated.linkID != linkID) return@synchronized false
        linksByAddress[deviceAddress] = links.with(updated)
        true
    }

    fun getDeviceConnection(deviceAddress: String, linkID: String): DeviceConnection? =
        synchronized(connectionStateLock) {
            linksByAddress[deviceAddress]?.findByLinkID(linkID)
        }

    fun getDeviceConnection(deviceAddress: String, role: ConnectionRole): DeviceConnection? =
        synchronized(connectionStateLock) {
            linksByAddress[deviceAddress]?.get(role)
        }

    fun isLinkCurrent(deviceAddress: String, linkID: String): Boolean =
        synchronized(connectionStateLock) {
            linksByAddress[deviceAddress]?.findByLinkID(linkID) != null
        }

    fun getObservedPeerForLink(deviceAddress: String, linkID: String): String? =
        getDeviceConnection(deviceAddress, linkID)?.observedPeerID

    fun getObservedPeerForAddress(deviceAddress: String): String? =
        synchronized(connectionStateLock) {
            linksByAddress[deviceAddress]?.preferredObservedPeerID()
        }

    fun hasObservedAddress(deviceAddress: String): Boolean =
        getObservedPeerForAddress(deviceAddress) != null

    fun hasObservedPeer(peerID: String): Boolean = synchronized(connectionStateLock) {
        linksByAddress.values.any { links ->
            links.server?.observedPeerID == peerID || links.client?.observedPeerID == peerID
        }
    }

    fun getAddressForObservedPeer(peerID: String): String? = synchronized(connectionStateLock) {
        linksByAddress.entries.firstOrNull { (_, links) ->
            links.server?.observedPeerID == peerID || links.client?.observedPeerID == peerID
        }?.key
    }

    /**
     * Immutable address -> observed peerID snapshot (preferring server observation when both roles
     * coexist at one address).
     */
    fun getAddressPeerSnapshot(): Map<String, String> = synchronized(connectionStateLock) {
        val snapshot = LinkedHashMap<String, String>()
        linksByAddress.forEach { (address, links) ->
            links.preferredObservedPeerID()?.let { snapshot[address] = it }
        }
        snapshot
    }

    /**
     * Records that the exact current link delivered a validated, non-relayed ANNOUNCE for [peerID].
     */
    fun observePeerIfCurrent(deviceAddress: String, linkID: String, peerID: String): Boolean =
        updateDeviceConnectionIfCurrent(deviceAddress, linkID) {
            it.copy(observedPeerID = peerID, lastObservedAt = System.currentTimeMillis())
        }

    /**
     * Bind notification subscription state to a specific server link generation.
     */
    fun setServerSubscribedIfCurrent(
        deviceAddress: String,
        linkID: String,
        subscribed: Boolean
    ): Boolean = synchronized(connectionStateLock) {
        val links = linksByAddress[deviceAddress] ?: return@synchronized false
        val server = links.server ?: return@synchronized false
        if (server.linkID != linkID) return@synchronized false
        linksByAddress[deviceAddress] = links.copy(server = server.copy(isSubscribed = subscribed))
        true
    }

    fun getAllConnections(): List<DeviceConnection> = synchronized(connectionStateLock) {
        linksByAddress.values.flatMap { it.all() }
    }

    fun getClientConnections(): List<DeviceConnection> = synchronized(connectionStateLock) {
        linksByAddress.values.mapNotNull { it.client }
    }

    fun getServerConnections(): List<DeviceConnection> = synchronized(connectionStateLock) {
        linksByAddress.values.mapNotNull { it.server }
    }

    fun getSubscribedServerConnections(): List<DeviceConnection> = synchronized(connectionStateLock) {
        linksByAddress.values.mapNotNull { it.server?.takeIf { s -> s.isSubscribed } }
    }

    fun getDeviceRSSI(deviceAddress: String): Int? = synchronized(connectionStateLock) {
        val links = linksByAddress[deviceAddress] ?: return@synchronized null
        links.client?.rssi?.takeIf { it != Int.MIN_VALUE }
            ?: links.server?.rssi?.takeIf { it != Int.MIN_VALUE }
    }

    fun updateScanRSSI(deviceAddress: String, rssi: Int) {
        scanRSSI[deviceAddress] = rssi
    }

    fun getBestRSSI(deviceAddress: String): Int? =
        getDeviceRSSI(deviceAddress) ?: scanRSSI[deviceAddress]

    /**
     * Check if a peer is already connected via a client link or a subscribed server link.
     */
    fun isPeerConnected(peerID: String): Boolean = synchronized(connectionStateLock) {
        linksByAddress.values.any { links ->
            val clientMatch = links.client?.let { it.observedPeerID == peerID || it.peerID == peerID } == true
            val serverMatch = links.server?.let {
                it.isSubscribed && (it.observedPeerID == peerID || it.peerID == peerID)
            } == true
            clientMatch || serverMatch
        }
    }

    /**
     * Check if a new client connection is allowed based on limits.
     *
     * Counts unique connected addresses against [maxOverall] so dual-role peers sharing one ACL do
     * not halve peer capacity; [getConnectionsToEvict] trims redundant client links first when
     * total links exceed [maxOverall].
     */
    fun canConnectAsClient(maxOverall: Int, maxClient: Int): Boolean =
        synchronized(connectionStateLock) {
            val uniqueAddresses = linksByAddress.size
            val clients = linksByAddress.values.count { it.client != null }
            uniqueAddresses < maxOverall && clients < maxClient
        }

    /**
     * Calculate which connections should be evicted to satisfy limits.
     *
     * 1. Enforce role limits ([maxClient], [maxServer]), prioritizing redundant links (dual-role
     *    links whose sibling in the opposite role is ready) and unsubscribed servers before
     *    evicting sole connections to unique peers.
     * 2. Enforce overall limit ([maxOverall]), preferring clients over servers and redundant links
     *    over sole links.
     */
    fun getConnectionsToEvict(maxOverall: Int, maxServer: Int, maxClient: Int): List<DeviceConnection> {
        val snapshot = synchronized(connectionStateLock) { linksByAddress.toMap() }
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

    /**
     * Remove the exact link generation [expectedLinkID] at [deviceAddress] if still current,
     * returning the removed [DeviceConnection] (including its own [DeviceConnection.observedPeerID])
     * without disturbing any sibling link in the opposite role.
     */
    fun removeDeviceConnectionIfCurrent(
        deviceAddress: String,
        expectedLinkID: String
    ): DeviceConnection? = synchronized(connectionStateLock) {
        val links = linksByAddress[deviceAddress] ?: return@synchronized null
        val target = links.findByLinkID(expectedLinkID) ?: return@synchronized null
        val updated = links.without(target.role)
        if (updated.isEmpty) {
            linksByAddress.remove(deviceAddress)
        } else {
            linksByAddress[deviceAddress] = updated
        }
        Log.d(TAG, "Cleaned up ${target.role.name.lowercase()} connection for $deviceAddress")
        target
    }

    /**
     * Atomically remove the current server connection for [deviceAddress], returning it if present.
     */
    fun removeServerConnection(deviceAddress: String): DeviceConnection? =
        synchronized(connectionStateLock) {
            val links = linksByAddress[deviceAddress] ?: return@synchronized null
            val server = links.server ?: return@synchronized null
            val updated = links.without(ConnectionRole.SERVER)
            if (updated.isEmpty) {
                linksByAddress.remove(deviceAddress)
            } else {
                linksByAddress[deviceAddress] = updated
            }
            Log.d(TAG, "Cleaned up server connection for $deviceAddress")
            server
        }

    /**
     * Atomically remove all tracked links (client and server) at [deviceAddress] and return them.
     */
    fun removeAllConnectionsForAddress(deviceAddress: String): List<DeviceConnection> =
        synchronized(connectionStateLock) {
            linksByAddress.remove(deviceAddress)?.all().orEmpty()
        }

    /** Atomically remove every link we hold in [role] and return them. */
    fun removeConnections(role: ConnectionRole): List<DeviceConnection> =
        synchronized(connectionStateLock) {
            val removed = linksByAddress.values.mapNotNull { it.get(role) }
            linksByAddress.replaceAll { _, links -> links.without(role) }
            linksByAddress.values.removeAll { it.isEmpty }
            removed
        }

    /**
     * Disconnect and close client [BluetoothGatt] handles for [connections].
     *
     * Uses [CoroutineStart.ATOMIC] when scheduling delayed close so [BluetoothGatt.close] still
     * executes in `finally` even if [connectionScope] is cancelled immediately afterward.
     */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    fun closeClientConnections(connections: List<DeviceConnection>, immediate: Boolean = false) {
        val gatts = connections.mapNotNull { it.takeIf { c -> c.isClient }?.gatt }
        if (gatts.isEmpty()) return
        gatts.forEach { gatt ->
            try { gatt.disconnect() } catch (_: Exception) { }
        }
        if (immediate || !connectionScope.isActive) {
            closeGatts(gatts)
            return
        }
        connectionScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                delay(CLEANUP_DELAY)
            } finally {
                closeGatts(gatts)
            }
        }
    }

    private fun closeGatts(gatts: List<BluetoothGatt>) {
        gatts.forEach { gatt ->
            try {
                gatt.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing GATT during cleanup: ${e.message}")
            }
        }
    }

    private fun clearAndSnapshotConnections(): List<DeviceConnection> =
        synchronized(connectionStateLock) {
            val snapshot = linksByAddress.values.flatMap { it.all() }
            linksByAddress.clear()
            pendingConnections.clear()
            scanRSSI.clear()
            snapshot
        }

    fun getDebugInfo(): String {
        val allConnections = getAllConnections()
        val subscribedCount = allConnections.count { !it.isClient && it.isSubscribed }
        return buildString {
            appendLine("Connected Devices: ${allConnections.size} / ${powerManager.getMaxConnections()}")
            allConnections.forEach { deviceConn ->
                val age = (System.currentTimeMillis() - deviceConn.connectedAt) / 1000
                val role = if (deviceConn.isClient) "client" else "server"
                val sub = if (!deviceConn.isClient) ", subscribed=${deviceConn.isSubscribed}" else ""
                appendLine("  - ${deviceConn.device.address} (we're $role$sub, ${age}s, RSSI: ${deviceConn.rssi})")
            }
            appendLine()
            appendLine("Subscribed Devices (server mode): $subscribedCount")
            appendLine()
            appendLine("Pending Connections: ${pendingConnections.size}")
            val now = System.currentTimeMillis()
            pendingConnections.forEach { (address, attempt) ->
                val elapsed = (now - attempt.lastAttempt) / 1000
                appendLine("  - $address: ${attempt.attempts} attempts, last ${elapsed}s ago")
            }
            appendLine()
            appendLine("Scan RSSI Cache: ${scanRSSI.size}")
            scanRSSI.forEach { (address, rssi) ->
                appendLine("  - $address: $rssi dBm")
            }
        }
    }
}
