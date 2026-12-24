package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothGatt
import android.util.Log
import com.bitchat.android.mesh.peer.MeshConnectionTracker

/**
 * One outgoing connection on its way to becoming a link. A peer can be reachable at several
 * addresses (Android changes them), so attempts are also matched by the advertised peer ID.
 */
internal class BluetoothConnectAttempt(val address: String, val peerID: String?) {
    val startedAt = System.currentTimeMillis()
    var gatt: BluetoothGatt? = null
    @Volatile var connected = false

    /** Android reports nothing for 30 s when the other end has gone, so make room before that. */
    val mayBeReplaced: Boolean
        get() = !connected &&
            System.currentTimeMillis() - startedAt > MeshConnectionTracker.CONNECTION_RETRY_DELAY
}

/** The outgoing connections under way, no more than one for each peer. */
internal class BluetoothConnectAttempts {
    private val attempts = mutableListOf<BluetoothConnectAttempt>() // guarded by itself

    fun isConnecting(address: String, peerID: String?): Boolean = synchronized(attempts) {
        attempts.any { it.isFor(address, peerID) && !it.mayBeReplaced }
    }

    private fun BluetoothConnectAttempt.isFor(address: String, peerID: String?): Boolean =
        this.address == address || (peerID != null && this.peerID == peerID)

    /** Registers a new attempt in place of expired ones, or returns null while one is under way. */
    fun beginAttempt(address: String, peerID: String?): BluetoothConnectAttempt? {
        val attempt = BluetoothConnectAttempt(address, peerID)
        val replaced = synchronized(attempts) {
            val same = attempts.filter { it.isFor(address, peerID) }
            if (same.any { !it.mayBeReplaced }) return null
            attempts.removeAll(same)
            attempts.add(attempt)
            same.mapNotNull { it.gatt }
        }
        replaced.forEach(::abandon)
        return attempt
    }

    fun endAttempt(attempt: BluetoothConnectAttempt) {
        synchronized(attempts) { attempts.remove(attempt) }
    }

    fun setGatt(attempt: BluetoothConnectAttempt, gatt: BluetoothGatt) {
        synchronized(attempts) { attempt.gatt = gatt }
    }

    fun abandon(gatt: BluetoothGatt) {
        try {
            gatt.disconnect()
            gatt.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error abandoning connection attempt: ${e.message}")
        }
    }

    fun abandonAll() {
        val abandoned = synchronized(attempts) {
            attempts.mapNotNull { it.gatt }.also { attempts.clear() }
        }
        abandoned.forEach(::abandon)
    }

    private companion object {
        const val TAG = "BluetoothConnectAttempts"
    }
}
