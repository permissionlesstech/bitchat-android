package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.ParcelUuid
import android.util.Log
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Advertises the mesh and our peer ID, so that others find us and recognize us at a new address. */
internal class BluetoothMeshAdvertiser(
    private val bluetoothAdapter: BluetoothAdapter?,
    private val powerManager: PowerManager,
    private val myPeerID: String,
    private val retryDelay: (attempt: Int) -> Long
) {
    /**
     * Advertise until cancelled, starting over whenever the power mode asks for other settings.
     *
     * Android keeps one advertisement per callback, and only that callback can stop it. A single
     * coroutine therefore owns the current one and always stops it before the next can start:
     * a forgotten advertisement would lead peers to us at a second address, even with the mesh off.
     */
    suspend fun advertise() {
        powerManager.profile.map { it.mode }.distinctUntilChanged().collectLatest { mode ->
            delay(ADVERTISE_SETTLE_MS)
            var attempt = 0
            while (advertiseUntilFailure(mode)) {
                val delayMs = retryDelay(++attempt)
                Log.w(TAG, "Retrying advertising in ${delayMs}ms (attempt $attempt)")
                delay(delayMs)
            }
        }
    }

    /**
     * Advertise until the stack refuses or the caller is cancelled. Returns whether to try again.
     */
    private suspend fun advertiseUntilFailure(mode: PowerManager.PowerMode): Boolean {
        // While Bluetooth is not ready, Android also says that advertising is not supported.
        if (bluetoothAdapter == null || (bluetoothAdapter.isEnabled && !bluetoothAdapter.isMultipleAdvertisementSupported)) {
            Log.w(TAG, "Not advertising: not available on this device")
            return false
        }
        val advertiser = bluetoothAdapter.bluetoothLeAdvertiser ?: return true

        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID))
            .setIncludeTxPowerLevel(false)
            .setIncludeDeviceName(false)
            .build()
            
        // Add stable identity (first 8 bytes of peerID) to Scan Response
        // This allows scanners to deduplicate devices even if MAC address rotates
        val peerIDBytes = try {
            myPeerID.chunked(2).map { it.toInt(16).toByte() }.toByteArray().take(8).toByteArray()
        } catch (e: Exception) {
            ByteArray(0)
        }
        
        val scanResponse = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID), peerIDBytes)
            .setIncludeTxPowerLevel(false)
            .setIncludeDeviceName(false)
            .build()

        val failure = CompletableDeferred<Int>()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "Advertising started (power mode: $mode)")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.e(TAG, "Advertising failed: $errorCode")
                failure.complete(errorCode)
            }
        }

        return try {
            advertiser.startAdvertising(powerManager.getAdvertiseSettings(), data, scanResponse, callback)
            when (failure.await()) {
                AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE,
                AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> false
                else -> true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.e(TAG, "Not allowed to advertise: ${e.message}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not start advertising: ${e.message}")
            true
        } finally {
            try {
                advertiser.stopAdvertising(callback)
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping advertising: ${e.message}")
            }
        }
    }

    private companion object {
        const val TAG = "BluetoothMeshAdvertiser"
        const val ADVERTISE_SETTLE_MS = 300L  // lets the server, or a mode change, settle
    }
}
