package com.bitchat.android.testhook

import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.wifiaware.WifiAwareController
import com.bitchat.android.wifiaware.WifiAwareMeshService

/**
 * Removes [peerID] from the Bluetooth and Wi-Fi Aware peer lists. It reads private fields of the
 * mesh services by name, and skips one that is not there without an error.
 */
internal fun removePeerFromMesh(mesh: MeshService, peerID: String): Boolean {
    val bluetooth = when (mesh) {
        is UnifiedMeshService -> privateField<BluetoothMeshService>(mesh, "bluetooth")
        else -> null
    } ?: MeshServiceHolder.meshService
    val wifi = (mesh as? WifiAwareMeshService)
        ?: runCatching { WifiAwareController.getService() }.getOrNull()

    var removed = false
    for (transport in listOfNotNull(bluetooth, wifi)) {
        val meshCore = privateField<MeshCore>(transport, "meshCore") ?: continue
        val existed = meshCore.getPeerInfo(peerID) != null || meshCore.getPeerNickname(peerID) != null
        meshCore.removePeer(peerID)
        removed = removed || existed
    }
    return removed
}

private inline fun <reified T> privateField(owner: Any, name: String): T? = runCatching {
    owner.javaClass.getDeclaredField(name).run {
        isAccessible = true
        get(owner) as? T
    }
}.getOrNull()
