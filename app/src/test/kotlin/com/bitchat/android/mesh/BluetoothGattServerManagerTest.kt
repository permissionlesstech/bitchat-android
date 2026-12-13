package com.bitchat.android.mesh

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BluetoothGattServerManagerTest {
    @Test
    fun `descriptor writes answer stale requests without changing subscriptions`() = runTest {
        val advertiser = mock<BluetoothLeAdvertiser>()
        val adapter = mock<BluetoothAdapter> {
            on { isEnabled } doReturn true
            on { bluetoothLeAdvertiser } doReturn advertiser
        }
        val bluetooth = mock<BluetoothManager> { on { this.adapter } doReturn adapter }
        val context = mock<Context> {
            on { getSystemService(Context.BLUETOOTH_SERVICE) } doReturn bluetooth
        }
        val permissions = mock<BluetoothPermissionManager> { on { hasBluetoothPermissions() } doReturn true }
        val power = mock<PowerManager>()
        val tracker = BluetoothConnectionTracker(this, power)
        val server = mock<BluetoothGattServer>()
        whenever(bluetooth.openGattServer(eq(context), any())).thenReturn(server)
        val manager = BluetoothGattServerManager(context, this, tracker, permissions, power, null, "test-peer")
        assertTrue(manager.start())
        advanceUntilIdle()
        val captured = argumentCaptor<BluetoothGattServerCallback>()
        verify(bluetooth).openGattServer(eq(context), captured.capture())
        val callback = captured.firstValue
        val device = mock<BluetoothDevice> { on { address } doReturn "test-device" }
        val descriptor = checkNotNull(manager.getCharacteristic()?.getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID))
        clearInvocations(server)

        fun subscribe(requestId: Int, responseNeeded: Boolean = true) {
            callback.onDescriptorWriteRequest(
                device, requestId, descriptor, false, responseNeeded, 0, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            )
        }

        // No server link yet. An ATT request still needs a terminal response.
        subscribe(1)
        verify(server).sendResponse(device, 1, BluetoothGatt.GATT_FAILURE, 0, null)
        assertTrue(tracker.getSubscribedDevices().isEmpty())

        callback.onConnectionStateChange(device, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        subscribe(2)
        verify(server).sendResponse(device, 2, BluetoothGatt.GATT_SUCCESS, 0, null)
        assertEquals(listOf(device), tracker.getSubscribedDevices())

        // A client-role connection replaced the server link at this address.
        tracker.addDeviceConnection(device.address, BluetoothConnectionTracker.DeviceConnection(device, isClient = true))
        subscribe(3)
        subscribe(4, responseNeeded = false)
        verify(server).sendResponse(device, 3, BluetoothGatt.GATT_FAILURE, 0, null)
        verifyNoMoreInteractions(server)
        assertTrue(tracker.getSubscribedDevices().isEmpty())
        manager.stop()
    }
}
