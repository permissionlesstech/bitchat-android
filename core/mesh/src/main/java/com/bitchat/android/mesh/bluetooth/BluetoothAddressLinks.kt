package com.bitchat.android.mesh.bluetooth

import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection

/** Our two possible links with one address: as its client, and as its server. */
internal data class BluetoothAddressLinks(
    val client: DeviceConnection? = null,
    val server: DeviceConnection? = null
) {
    fun get(role: ConnectionRole): DeviceConnection? = when (role) {
        ConnectionRole.CLIENT -> client
        ConnectionRole.SERVER -> server
    }

    fun with(conn: DeviceConnection): BluetoothAddressLinks = when (conn.role) {
        ConnectionRole.CLIENT -> copy(client = conn)
        ConnectionRole.SERVER -> copy(server = conn)
    }

    fun without(role: ConnectionRole): BluetoothAddressLinks = when (role) {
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
