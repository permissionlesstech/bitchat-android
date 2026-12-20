package com.bitchat.android.service

import android.content.Context
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.sync.GossipSyncManager

/**
 * Process-wide holder to share a single BluetoothMeshService instance
 * between the foreground service and UI (MainActivity/ViewModels).
 */
object MeshServiceHolder {
    private const val TAG = "MeshServiceHolder"
    @Volatile
    var sharedGossipSyncManager: GossipSyncManager? = null
        private set

    private val activeGossipOwners = mutableSetOf<String>()
    private var retiringGossipManager: GossipSyncManager? = null

    @Synchronized
    fun setGossipManager(
        mgr: GossipSyncManager,
        signer: (BitchatPacket) -> BitchatPacket
    ) {
        val previous = sharedGossipSyncManager
        if (previous !== mgr && previous != null) {
            try { previous.stop() } catch (_: Exception) { }
            previous.delegate = null
            retiringGossipManager = previous
        }
        val prerequisite = retiringGossipManager?.takeIf { it !== mgr }
        if (prerequisite != null) {
            mgr.setArchivePrerequisite { prerequisite.awaitArchiveIdle() }
            retiringGossipManager = null
        }
        sharedGossipSyncManager = mgr
        mgr.delegate = TransportGossipDelegate(signer)
        if (activeGossipOwners.isNotEmpty()) {
            mgr.start()
        }
    }

    suspend fun awaitArchiveIdle() {
        val (retiring, current) = synchronized(this) {
            retiringGossipManager to sharedGossipSyncManager
        }
        retiring?.awaitArchiveIdle()
        if (current != null && current !== retiring) {
            current.awaitArchiveIdle()
        }
    }

    /**
     * Triggers an immediate archive persist on the active shared gossip manager (if any) without
     * disposing the underlying mesh transport yet, so callers like `AppShutdownCoordinator` can
     * await disk completion before process termination even while a leave packet is draining.
     */
    fun flushArchive() {
        val current = synchronized(this) { sharedGossipSyncManager }
        try { current?.stop() } catch (_: Exception) { }
    }

    @Synchronized
    fun startSharedGossip(owner: String) {
        val wasIdle = activeGossipOwners.isEmpty()
        activeGossipOwners.add(owner)
        if (wasIdle) {
            sharedGossipSyncManager?.start()
        }
    }

    @Synchronized
    fun stopSharedGossip(owner: String) {
        activeGossipOwners.remove(owner)
        if (activeGossipOwners.isEmpty()) {
            sharedGossipSyncManager?.stop()
        }
    }

    private class TransportGossipDelegate(
        private val signer: (BitchatPacket) -> BitchatPacket
    ) : GossipSyncManager.Delegate {
        override fun sendPacket(packet: BitchatPacket) {
            TransportBridgeService.broadcastFromLocal(RoutedPacket(packet))
        }

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
            TransportBridgeService.sendToPeerFromLocal(peerID, packet)
        }

        override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket {
            return signer(packet)
        }
    }

    @Volatile
    var meshService: BluetoothMeshService? = null
        private set

    @Volatile
    var unifiedMeshService: UnifiedMeshService? = null
        private set

    @Synchronized
    fun getOrCreate(context: Context): BluetoothMeshService {
        val existing = meshService
        if (existing != null) {
            // If the existing instance is healthy, reuse it; otherwise, replace it.
            return try {
                if (existing.isReusable()) {
                    android.util.Log.d(TAG, "Reusing existing BluetoothMeshService instance")
                    existing
                } else {
                    android.util.Log.w(TAG, "Existing BluetoothMeshService not reusable; replacing with a fresh instance")
                    // Best-effort stop and unconditional dispose before replacing
                    try { existing.stopServices() } catch (e: Exception) {
                        android.util.Log.w(TAG, "Error while stopping non-reusable instance: ${e.message}")
                    }
                    dispose(existing)
                    val created = BluetoothMeshService(context.applicationContext)
                    android.util.Log.i(TAG, "Created new BluetoothMeshService (replacement)")
                    meshService = created
                    unifiedMeshService = null
                    created
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Error checking service reusability; creating new instance: ${e.message}")
                dispose(existing)
                val created = BluetoothMeshService(context.applicationContext)
                meshService = created
                unifiedMeshService = null
                created
            }
        }
        val created = BluetoothMeshService(context.applicationContext)
        android.util.Log.i(TAG, "Created new BluetoothMeshService (no existing instance)")
        meshService = created
        unifiedMeshService = null
        return created
    }

    @Synchronized
    fun getUnifiedOrCreate(context: Context): UnifiedMeshService {
        val bluetooth = getOrCreate(context)
        val existing = unifiedMeshService
        if (existing != null) {
            existing.refreshDelegates()
            return existing
        }
        val created = UnifiedMeshService(context.applicationContext, bluetooth)
        unifiedMeshService = created
        android.util.Log.i(TAG, "Created new UnifiedMeshService")
        return created
    }

    @Synchronized
    fun attach(service: BluetoothMeshService) {
        android.util.Log.d(TAG, "Attaching BluetoothMeshService to holder")
        meshService = service
        unifiedMeshService = null
    }

    @Synchronized
    fun clear() {
        android.util.Log.d(TAG, "Clearing BluetoothMeshService from holder")
        // Stop first so any dirty public archive is persisted before in-memory teardown,
        // and preserve the persisted archive across ordinary service stop/restarts.
        val retiring = sharedGossipSyncManager
        try { retiring?.stop() } catch (_: Exception) { }
        try { retiring?.clear(wipeArchive = false) } catch (_: Exception) { }
        if (retiring != null) {
            retiring.delegate = null
            retiringGossipManager = retiring
        }
        sharedGossipSyncManager = null
        activeGossipOwners.clear()
        meshService?.let(::dispose)
        meshService = null
        unifiedMeshService = null
    }

    private fun dispose(mesh: BluetoothMeshService) {
        try {
            mesh.dispose()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Error while disposing BluetoothMeshService: ${e.javaClass.simpleName}")
        }
    }
}
