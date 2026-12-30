package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.os.Build
import android.util.Log
import com.bitchat.android.mesh.LiveMediaLinkBoost
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Takes one outgoing GATT connection from its first contact to a link in use, and cleans up after it.
 *
 * Every connection needs an instance of its own, because all state in here is about that one
 * connection. Android calls in on its binder threads.
 */
@Suppress("DEPRECATION")
internal class BluetoothGattClientCallback(
    private val device: BluetoothDevice,
    private val rssi: Int,
    private val run: CoroutineScope,
    private val connectionScope: CoroutineScope,
    private val attempt: BluetoothConnectAttempt,
    private val attempts: BluetoothConnectAttempts,
    private val connectionTracker: BluetoothConnectionTracker,
    private val bluetoothAdapter: BluetoothAdapter?,
    private val delegate: BluetoothConnectionManagerDelegate?
) : BluetoothGattCallback() {
    private val deviceAddress = attempt.address
    private val mtuConfigured = AtomicBoolean(false)
    private val disconnected = AtomicBoolean(false)

    // Changes when the peer starts over on the same radio link.
    @Volatile private var linkID = UUID.randomUUID().toString()

    /** Registers the current link, in place of one that it follows, and looks for the mesh. */
    private fun openLink(gatt: BluetoothGatt) {
        val deviceConn = BluetoothConnectionTracker.DeviceConnection(
            device = gatt.device,
            gatt = gatt,
            rssi = rssi,
            role = BluetoothConnectionTracker.ConnectionRole.CLIENT,
            peerID = attempt.peerID, // Store the peerID discovered during scan
            linkID = linkID
        )
        connectionTracker.addDeviceConnection(deviceAddress, deviceConn)?.let {
            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
        }
        if (disconnected.get() || !run.isActive) {
            // Ended meanwhile: the cleanup may already have passed this link by.
            connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID)
                ?.let { connectionTracker.closeClientConnections(listOf(it)) }
            return
        }
        gatt.discoverServices()
    }

    /** A link that never becomes ready would keep us from trying this peer again. */
    private fun limitSetupTime(gatt: BluetoothGatt) {
        val link = linkID
        run.launch {
            delay(LINK_SETUP_TIMEOUT_MS)
            val ready = connectionTracker.getDeviceConnection(deviceAddress, link)?.isReady == true
            if (!ready && link == linkID && !disconnected.get()) {
                Log.w(TAG, "Client: $deviceAddress did not become ready in time; disconnecting")
                gatt.disconnect()
            }
        }
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            attempt.connected = true
            limitSetupTime(gatt)
            run.launch { tuneConnection(gatt) }
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            onDisconnected(gatt, status)
        }
    }

    /** Requests a larger MTU, which must be done before any data transfer, and speed for live media. */
    private suspend fun tuneConnection(gatt: BluetoothGatt) {
        delay(200) // A small delay can improve reliability of MTU request.
        if (!disconnected.get() && !mtuConfigured.get()) {
            try {
                gatt.requestMtu(517)
            } catch (e: Exception) {
                Log.w(TAG, "Error requesting MTU for $deviceAddress: ${e.message}")
                attempts.endAttempt(attempt)
                try { gatt.disconnect() } catch (_: Exception) { }
            }
        }
        // A new link has no peer yet; when only named peers are boosted the
        // periodic repeat picks it up once its peer is known.
        if (LiveMediaLinkBoost.isActive && LiveMediaLinkBoost.targets() == null && !disconnected.get()) {
            delay(300)
            if (!disconnected.get()) {
                runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
            }
        }
    }

    private fun onDisconnected(gatt: BluetoothGatt, status: Int) {
        disconnected.set(true)
        attempts.endAttempt(attempt)
        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "Disconnected from $deviceAddress with error status $status (client)")
        } else {
            Log.i(TAG, "Disconnected from $deviceAddress (client)")
        }
        // Once the run has ended, its links have already been removed and reported.
        if (run.isActive) {
            // Capture ONLY this link's observed peer atomically on removal so a stale or
            // failed client link cannot report a live server link's peer as disconnected.
            val removed = connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID)

            // Notify higher layers about device disconnection to update direct flags
            delegate?.onDeviceDisconnected(gatt.device, linkID, removed?.observedPeerID)
        }
        closeLater(gatt)
    }

    /** Closes [gatt] even if the scope is cancelled meanwhile, hence [CoroutineStart.ATOMIC]. */
    @OptIn(DelicateCoroutinesApi::class)
    private fun closeLater(gatt: BluetoothGatt) {
        connectionScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                delay(500) // CLEANUP_DELAY
            } finally {
                try {
                    gatt.close()
                } catch (e: Exception) {
                    Log.w(TAG, "Error closing GATT: ${e.message}")
                }
            }
        }
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        if (disconnected.get() || !run.isActive) return
        val deviceAddress = gatt.device.address

        if (status == BluetoothGatt.GATT_SUCCESS) {
            // Android can fire onMtuChanged twice on a shared BLE ACL (cached MTU + explicit
            // requestMtu). Register the link and start service discovery only once per GATT.
            if (!mtuConfigured.compareAndSet(false, true)) {
                Log.d(TAG, "Ignoring duplicate onMtuChanged for $deviceAddress (mtu=$mtu)")
                return
            }
            // Keep pendingConnections armed until onServicesDiscovered succeeds so
            // immediate service-discovery failures still honor retry backoff.
            preferFastPhy(gatt)
            // Start service discovery only AFTER MTU is set.
            openLink(gatt)
        } else {
            Log.w(TAG, "MTU negotiation failed for $deviceAddress with status: $status. Disconnecting.")
            attempts.endAttempt(attempt)
            gatt.disconnect()
        }
    }

    private fun preferFastPhy(gatt: BluetoothGatt) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
        ) {
            runCatching {
                gatt.setPreferredPhy(
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED
                )
            }
        }
    }

    /**
     * The peer's services changed while the radio link stayed up, as when it restarts its
     * mesh. Its new server has no subscription from us and may have lost its encryption
     * sessions, so what we knew and queued for the old one no longer holds: this is a new
     * link. If the peer has gone, discovery ends it.
     *
     * The same goes for the peer's own link to us on this radio link. Its subscription went
     * with the old app; a peer that did not restart can still write there, and hears us
     * through this link.
     */
    override fun onServiceChanged(gatt: BluetoothGatt) {
        if (disconnected.get() || !run.isActive) return
        // Nothing to replace before the first discovery, or once we are disconnecting.
        if (!connectionTracker.isLinkCurrent(deviceAddress, linkID)) return
        Log.i(TAG, "Services of $deviceAddress changed; discovering them again")
        connectionTracker.renewServerConnection(deviceAddress, subscribed = false)?.let {
            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
        }
        linkID = UUID.randomUUID().toString()
        openLink(gatt)
        limitSetupTime(gatt)
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        if (disconnected.get() || !run.isActive) return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            return giveUp(gatt, "Service discovery failed with status $status")
        }
        val service = gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)
            ?: return giveUp(gatt, "Required service not found")
        val characteristic = service.getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID)
            ?: return giveUp(gatt, "Required characteristic not found")
        if (!connectionTracker.updateDeviceConnectionIfCurrent(
                deviceAddress,
                linkID
            ) { it.copy(characteristic = characteristic) }
        ) {
            attempts.endAttempt(attempt)
            gatt.disconnect()
            return
        }

        gatt.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID)
            ?: return giveUp(gatt, "CCCD descriptor not found")
        attempts.endAttempt(attempt)
        connectionTracker.removePendingConnection(deviceAddress)

        val linkID = linkID
        run.launch { finishSetup(gatt, descriptor, linkID) }
    }

    private fun giveUp(gatt: BluetoothGatt, reason: String) {
        Log.e(TAG, "Client: $reason for $deviceAddress")
        attempts.endAttempt(attempt)
        gatt.disconnect()
    }

    /** Subscribes to the peer's packets, then reports the link [linkID] unless it was replaced. */
    private suspend fun finishSetup(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, linkID: String) {
        if (!subscribe(gatt, descriptor)) {
            Log.w(TAG, "Client: Could not subscribe to $deviceAddress")
            gatt.disconnect()
            return
        }
        delay(200)
        if (!disconnected.get() && connectionTracker.isLinkCurrent(deviceAddress, linkID)) {
            Log.i(TAG, "Connected to $deviceAddress (client)")
            delegate?.onDeviceConnected(device, linkID, isClient = true)
        }
    }

    /**
     * Ask for notifications, waiting for our turn: the stack refuses while a packet is being written.
     */
    private suspend fun subscribe(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean {
        repeat(SUBSCRIBE_ATTEMPTS) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val accepted = try {
                gatt.writeDescriptor(descriptor)
            } catch (e: Exception) {
                // Android throws here, unlike elsewhere, when its Bluetooth service has died.
                Log.w(TAG, "Client: Error subscribing: ${e.message}")
                return false
            }
            if (accepted) return true
            delay(SUBSCRIBE_RETRY_MS)
        }
        return false
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        if (disconnected.get() || !run.isActive) return
        val value = characteristic.value
        val packet = BitchatPacket.fromBinaryData(value)
        if (packet != null) {
            val peerID = packet.senderID.toHexString(8)
            delegate?.onPacketReceived(packet, peerID, gatt.device, linkID)
        } else {
            Log.d(TAG, "Failed to parse packet from ${gatt.device.address}, size: ${value.size} bytes")
        }
    }

    override fun onCharacteristicWrite(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int
    ) {
        if (disconnected.get() || !run.isActive) return
        if (characteristic.uuid == AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) {
            delegate?.onGattClientWriteComplete(gatt.device.address, linkID, status)
        }
    }

    private companion object {
        const val TAG = "BluetoothGattClientCallback"
        const val SUBSCRIBE_ATTEMPTS = 20
        const val SUBSCRIBE_RETRY_MS = 50L
        const val LINK_SETUP_TIMEOUT_MS = 20_000L
    }
}
