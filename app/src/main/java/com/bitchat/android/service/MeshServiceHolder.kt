package com.bitchat.android.service

import android.content.Context
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.identity.scope.IdentityScoped
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.sync.GossipSyncManager
import javax.inject.Inject

/**
 * Holds the identity's single BluetoothMeshService instance, shared between
 * the foreground service and UI (MainActivity/ViewModels).
 *
 * The only builder of the mesh services: [newBluetooth] is asked for a fresh
 * [BluetoothMeshService] and [newUnified] wraps the current one. The `context` the
 * accessors take is kept for their callers; the services are built with the
 * application context either way.
 */
@IdentityScoped
class MeshServiceHolder @Inject constructor(
    private val newBluetooth: BluetoothMeshService.Factory,
    private val newUnified: UnifiedMeshService.Factory,
    private val transportBridgeService: TransportBridgeService,
    private val identityHolder: IdentityHolder,
    teardown: IdentityTeardown,
) {
    private companion object {
        const val TAG = "MeshServiceHolder"
        const val ENDED = "the identity has ended"
        const val ENDING = "the identity is being wiped"
    }

    @Volatile
    var sharedGossipSyncManager: GossipSyncManager? = null
        private set

    private val activeGossipOwners = mutableSetOf<String>()
    private var ended = false

    init {
        teardown.register("MeshServiceHolder", ::end)
    }

    @Synchronized
    fun setGossipManager(
        mgr: GossipSyncManager,
        signer: (BitchatPacket) -> BitchatPacket
    ) {
        val previous = sharedGossipSyncManager
        if (previous !== mgr) {
            try { previous?.stop() } catch (_: Exception) { }
        }
        sharedGossipSyncManager = mgr
        mgr.delegate = TransportGossipDelegate(transportBridgeService, signer)
        if (activeGossipOwners.isNotEmpty()) {
            mgr.start()
        }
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
        private val transportBridgeService: TransportBridgeService,
        private val signer: (BitchatPacket) -> BitchatPacket
    ) : GossipSyncManager.Delegate {
        override fun sendPacket(packet: BitchatPacket) {
            transportBridgeService.broadcastFromLocal(RoutedPacket(packet))
        }

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
            transportBridgeService.sendToPeerFromLocal(peerID, packet)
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

    /**
     * The identity's Bluetooth mesh, built on the first call and again once the held one cannot be
     * reused. An identity that is being wiped or has ended builds nothing: the caller gets the mesh
     * already held, stopped as it may be, or an [IllegalStateException] when there is none.
     *
     * A build opens the identity's storage, which waits out a panic's wipe, and the panic's teardown
     * takes this holder's monitor inside that wipe. So the storage is entered first and the monitor
     * second, here as there: a build never waits for the wipe while holding the monitor.
     */
    fun getOrCreate(context: Context): BluetoothMeshService =
        SecureIdentityStateManager.outsideAnyWipe { synchronized(this) { bluetoothOrCreate() } }

    /** The unified mesh around [getOrCreate]'s, under the same rules. */
    fun getUnifiedOrCreate(context: Context): UnifiedMeshService =
        SecureIdentityStateManager.outsideAnyWipe { synchronized(this) { unifiedOrCreate() } }

    /** Why this identity builds no mesh, or null while it may. Read with the monitor held. */
    private fun refusal(): String? = when {
        ended -> ENDED
        identityHolder.ending.value -> ENDING
        else -> null
    }

    private fun bluetoothOrCreate(): BluetoothMeshService {
        refusal()?.let { return meshService ?: error(it) }
        val existing = meshService
        if (existing != null) {
            // If the existing instance is healthy, reuse it; otherwise, replace it.
            return try {
                if (existing.isReusable()) {
                    android.util.Log.d(TAG, "Reusing existing BluetoothMeshService instance")
                    existing
                } else {
                    android.util.Log.w(TAG, "Existing BluetoothMeshService not reusable; replacing with a fresh instance")
                    // Best-effort stop before replacing
                    try { existing.stopServices() } catch (e: Exception) {
                        android.util.Log.w(TAG, "Error while stopping non-reusable instance: ${e.message}")
                    }
                    dispose(existing)
                    val created = newBluetooth.create()
                    android.util.Log.i(TAG, "Created new BluetoothMeshService (replacement)")
                    meshService = created
                    unifiedMeshService = null
                    created
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Error checking service reusability; creating new instance: ${e.message}")
                dispose(existing)
                val created = newBluetooth.create()
                meshService = created
                unifiedMeshService = null
                created
            }
        }
        val created = newBluetooth.create()
        android.util.Log.i(TAG, "Created new BluetoothMeshService (no existing instance)")
        meshService = created
        unifiedMeshService = null
        return created
    }

    private fun unifiedOrCreate(): UnifiedMeshService {
        refusal()?.let { return unifiedMeshService ?: error(it) }
        val bluetooth = bluetoothOrCreate()
        val existing = unifiedMeshService
        if (existing != null) {
            existing.refreshDelegates()
            return existing
        }
        val created = newUnified.create(bluetooth)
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

    /** Drops the held mesh, which is disposed: one that was never running would otherwise live on. */
    @Synchronized
    fun clear() {
        android.util.Log.d(TAG, "Clearing BluetoothMeshService from holder")
        releaseGossip()
        meshService?.let(::dispose)
        meshService = null
        unifiedMeshService = null
    }

    /**
     * The identity is over. Whatever mesh is held is stopped, and one that was not running is
     * disposed here, including one built during a wipe after the session's had stopped: a mesh
     * that never started holds the identity's keys and follows process-wide flows just as a running
     * one does. A running mesh disposes itself 200 ms into its stop, which a panic's process does
     * not live to see; that mesh ends with the process. The references stay
     * so a late reader of this holder gets that stopped mesh: an ended identity builds nothing, since
     * a new mesh would generate keys and store them in the sandbox the panic has wiped. With no mesh
     * to give back, a late reader gets an exception instead.
     */
    @Synchronized
    private fun end() {
        ended = true
        val unified = unifiedMeshService
        try {
            unified?.delegate = null
            unified?.stopServices() ?: meshService?.stopServices()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Error while stopping the ended identity's mesh: ${e.javaClass.simpleName}")
        }
        meshService?.let(::dispose)
        releaseGossip()
    }

    /**
     * Ends [mesh] for good whether or not it was running. Every mesh this holder lets go of passes
     * through here, since stopping alone does nothing to one that is not running.
     */
    private fun dispose(mesh: BluetoothMeshService) {
        try {
            mesh.dispose()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Error while disposing a mesh: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseGossip() {
        try { sharedGossipSyncManager?.clear() } catch (_: Exception) { }
        try { sharedGossipSyncManager?.stop() } catch (_: Exception) { }
        sharedGossipSyncManager = null
        activeGossipOwners.clear()
    }
}
