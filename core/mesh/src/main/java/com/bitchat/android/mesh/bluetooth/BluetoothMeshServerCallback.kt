package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.os.Build
import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps track of who is connected to our GATT server and passes on what they write.
 *
 * It belongs to the server of one [run] and does nothing once that has ended. Android calls in on
 * its binder threads.
 */
@Suppress("DEPRECATION")
internal class BluetoothMeshServerCallback(
    private val run: CoroutineScope,
    private val connectionTracker: BluetoothConnectionTracker,
    private val bluetoothAdapter: BluetoothAdapter?,
    private val delegate: BluetoothConnectionManagerDelegate?,
    private val gattServer: () -> BluetoothGattServer?
) : BluetoothGattServerCallback() {
    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (!run.isActive) return

        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> onConnected(device)
            BluetoothProfile.STATE_DISCONNECTED -> {
                Log.i(TAG, "Disconnected from ${device.address} (server)")
                val removed = connectionTracker.removeServerConnection(device.address)
                // Notify delegate about device disconnection using ONLY this link's observed peer
                delegate?.onDeviceDisconnected(device, removed?.linkID, removed?.observedPeerID)
            }
        }
    }

    private fun onConnected(device: BluetoothDevice) {
        Log.i(TAG, "Connected to ${device.address} (server)")
        val linkID = UUID.randomUUID().toString()

        // Get best available RSSI (scan RSSI for server connections)
        val rssi = connectionTracker.getBestRSSI(device.address) ?: Int.MIN_VALUE

        val deviceConn = BluetoothConnectionTracker.DeviceConnection(
            device = device,
            rssi = rssi,
            role = BluetoothConnectionTracker.ConnectionRole.SERVER,
            linkID = linkID
        )
        connectionTracker.addDeviceConnection(device.address, deviceConn)?.let {
            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
        }
        if (!run.isActive) {
            // Stopped meanwhile: the cleanup may already have passed this link by.
            connectionTracker.removeDeviceConnectionIfCurrent(device.address, linkID)
            return
        }
        preferFastPhy(device)
        reportConnectedAfter(1000, device, linkID)
    }

    private fun preferFastPhy(device: BluetoothDevice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
        ) {
            runCatching {
                gattServer()?.setPreferredPhy(
                    device,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED
                )
            }
        }
    }

    private fun reportConnectedAfter(delayMs: Long, device: BluetoothDevice, linkID: String) {
        run.launch {
            delay(delayMs)
            if (connectionTracker.isLinkCurrent(device.address, linkID)) {
                delegate?.onDeviceConnected(device, linkID, isClient = false)
            }
        }
    }

    override fun onServiceAdded(status: Int, service: BluetoothGattService) {
        if (!run.isActive) return

        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.e(TAG, "Server: Failed to add service: ${service.uuid}, status: $status")
        }
    }

    override fun onCharacteristicWriteRequest(
        device: BluetoothDevice,
        requestId: Int,
        characteristic: BluetoothGattCharacteristic,
        preparedWrite: Boolean,
        responseNeeded: Boolean,
        offset: Int,
        value: ByteArray
    ) {
        if (!run.isActive) return

        if (characteristic.uuid == AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) {
            val linkID = connectionTracker.getServerLinkID(device.address)
            if (linkID == null) {
                Log.d(TAG, "Server: Dropping packet from stale connection ${device.address}")
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                return
            }
            val packet = BitchatPacket.fromBinaryData(value)
            if (packet != null) {
                val peerID = packet.senderID.toHexString(8)
                delegate?.onPacketReceived(packet, peerID, device, linkID)
            } else {
                Log.d(TAG, "Server: Failed to parse packet from ${device.address}, size: ${value.size} bytes")
            }

            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS)
        }
    }

    override fun onDescriptorWriteRequest(
        device: BluetoothDevice,
        requestId: Int,
        descriptor: BluetoothGattDescriptor,
        preparedWrite: Boolean,
        responseNeeded: Boolean,
        offset: Int,
        value: ByteArray
    ) {
        if (!run.isActive) return

        var linkID = connectionTracker.getServerLinkID(device.address)
        if (linkID == null) {
            Log.d(TAG, "Server: Dropping descriptor write from stale connection ${device.address}")
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_FAILURE)
            return
        }

        if (BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE.contentEquals(value)) {
            // Subscribing again on the same radio link is what a restarted peer looks like.
            if (connectionTracker.getDeviceConnection(device.address, linkID)?.isSubscribed == true) {
                connectionTracker.renewServerConnection(device.address, subscribed = true)?.let {
                    delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                }
                linkID = connectionTracker.getServerLinkID(device.address) ?: return
            }
            if (connectionTracker.setServerSubscribedIfCurrent(device.address, linkID, subscribed = true)) {
                reportConnectedAfter(100, device, linkID)
            }
        } else if (BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE.contentEquals(value)) {
            if (connectionTracker.setServerSubscribedIfCurrent(device.address, linkID, subscribed = false)) {
                delegate?.onServerLinkUnsubscribed(device.address, linkID)
            }
        }

        if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS)
    }

    private fun respond(device: BluetoothDevice, requestId: Int, status: Int) {
        gattServer()?.sendResponse(device, requestId, status, 0, null)
    }

    override fun onNotificationSent(device: BluetoothDevice, status: Int) {
        if (!run.isActive) return
        delegate?.onGattServerNotificationComplete(
            device.address,
            connectionTracker.getServerLinkID(device.address),
            status
        )
    }

    private companion object {
        const val TAG = "BluetoothMeshServerCallback"
    }
}
