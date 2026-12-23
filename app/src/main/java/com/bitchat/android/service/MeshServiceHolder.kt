package com.bitchat.android.service

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.sync.GossipSyncManager
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide holder to share a single BluetoothMeshService instance
 * between the foreground service and UI (MainActivity/ViewModels).
 */
object MeshServiceHolder {
    private const val TAG = "MeshServiceHolder"
    private val panicSuspended = AtomicBoolean(false)
    private val panicGeneration = AtomicLong(0L)

    /** True while panic teardown/wipe is active and services must not be started or recreated. */
    fun isPanicSuspended(): Boolean = panicSuspended.get()

    @VisibleForTesting
    internal fun isSuspendedForPanic(): Boolean = isPanicSuspended()

    internal fun currentPanicGeneration(): Long = panicGeneration.get()

    /** Allows mesh services and shared gossip to be created again after a confirmed panic wipe. */
    @Synchronized
    fun resumeAfterPanic() {
        if (panicSuspended.compareAndSet(true, false)) {
            panicGeneration.incrementAndGet()
        }
    }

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
        if (panicSuspended.get()) {
            android.util.Log.w(TAG, "Ignoring setGossipManager while suspended for panic wipe")
            try { mgr.clear(wipeArchive = true) } catch (_: Exception) { }
            try { mgr.stop() } catch (_: Exception) { }
            mgr.delegate = null
            return
        }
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
        if (panicSuspended.get()) {
            android.util.Log.d(TAG, "Ignoring startSharedGossip($owner): suspended for panic wipe")
            return
        }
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

    /**
     * Panic-safe gossip stop for [owner]: when the last transport detaches, wipes the archive
     * BEFORE stopping so [GossipSyncManager.stop]'s `persistNow()` cannot flush pre-panic
     * messages back to disk.
     */
    @Synchronized
    fun stopSharedGossipForPanic(owner: String) {
        activeGossipOwners.remove(owner)
        if (activeGossipOwners.isEmpty()) {
            val mgr = sharedGossipSyncManager
            try { mgr?.clear(wipeArchive = true) } catch (_: Exception) { }
            try { mgr?.stop() } catch (_: Exception) { }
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

        override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) =
            TransportBridgeService.sendBulkToPeerFromLocal(peerID, packet)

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
     * Returns the shared [BluetoothMeshService] unless panic teardown is active, in which case
     * returns null without instantiating a pre-panic service.
     */
    @Synchronized
    fun getOrCreateIfNotSuspended(context: Context): BluetoothMeshService? {
        if (panicSuspended.get()) {
            android.util.Log.w(TAG, "Refusing to create BluetoothMeshService while suspended for panic wipe")
            return null
        }
        return getOrCreate(context)
    }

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

    fun clear() {
        android.util.Log.d(TAG, "Clearing mesh services from holder")
        // Tear down Wi-Fi Aware outside our monitor so it can safely detach from shared gossip.
        try { com.bitchat.android.wifiaware.WifiAwareController.stop() } catch (_: Exception) { }
        val oldMesh = synchronized(this) {
            // Stop first so any dirty public archive is persisted before in-memory teardown,
            // and preserve the persisted archive across ordinary service stop/restarts.
            // Never clear panicSuspended here; only explicit resumeAfterPanic() may lift panic suspension.
            val retiring = sharedGossipSyncManager
            try { retiring?.stop() } catch (_: Exception) { }
            try { retiring?.clear(wipeArchive = false) } catch (_: Exception) { }
            if (retiring != null) {
                retiring.delegate = null
                retiringGossipManager = retiring
            }
            sharedGossipSyncManager = null
            activeGossipOwners.clear()
            val previousMesh = meshService
            meshService = null
            unifiedMeshService = null
            previousMesh
        }
        oldMesh?.let(::dispose)
    }

    /**
     * Panic teardown: immediately stops both Wi-Fi Aware and BLE transports (without leave
     * delays), wipes the shared gossip archive BEFORE stopping it so `persistNow()` cannot
     * resurrect `public-messages.bin`, and clears all holder references.
     *
     * When [expectedGeneration] is provided, teardown is aborted if [panicGeneration] has already
     * advanced (for example after [resumeAfterPanic] recreated fresh post-panic services).
     */
    fun clearForPanic(expectedGeneration: Long? = null) {
        val teardownGen = synchronized(this) {
            if (expectedGeneration != null && panicGeneration.get() != expectedGeneration) {
                null
            } else {
                if (panicSuspended.compareAndSet(false, true)) {
                    panicGeneration.incrementAndGet()
                }
                panicGeneration.get()
            }
        } ?: run {
            android.util.Log.d(
                TAG,
                "Ignoring stale clearForPanic(expectedGeneration=$expectedGeneration, current=${panicGeneration.get()})"
            )
            return
        }
        android.util.Log.w(TAG, "Clearing mesh services and wiping gossip archive for panic")
        try { com.bitchat.android.wifiaware.WifiAwareController.stopForPanic() } catch (_: Exception) { }
        val oldBluetooth = synchronized(this) {
            if (panicGeneration.get() != teardownGen || !panicSuspended.get()) {
                return
            }
            val current = meshService
            meshService = null
            unifiedMeshService = null
            current
        }
        try { oldBluetooth?.stopForPanic() } catch (_: Exception) { }
        synchronized(this) {
            if (panicGeneration.get() != teardownGen || !panicSuspended.get()) {
                return
            }
            val lateBluetooth = meshService?.takeIf { it !== oldBluetooth }
            if (lateBluetooth != null) {
                try { lateBluetooth.stopForPanic() } catch (_: Exception) { }
            }
            val retiring = sharedGossipSyncManager
            try { retiring?.clear(wipeArchive = true) } catch (_: Exception) { }
            try { retiring?.stop() } catch (_: Exception) { }
            if (retiring != null) {
                retiring.delegate = null
                retiringGossipManager = retiring
            }
            sharedGossipSyncManager = null
            activeGossipOwners.clear()
            meshService = null
            unifiedMeshService = null
        }
    }

    private fun dispose(mesh: BluetoothMeshService) {
        try {
            mesh.dispose()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Error while disposing BluetoothMeshService: ${e.javaClass.simpleName}")
        }
    }
}
