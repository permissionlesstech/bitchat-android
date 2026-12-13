package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothPacketBroadcasterLinkGenerationTest {

    @Suppress("DEPRECATION")
    private class QueueFixture(val client: Boolean) : AutoCloseable {
        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(scope, tracker, null, "synthetic")
        val address = "test-device"
        val device = mock<BluetoothDevice>()
        private val gatt = mock<BluetoothGatt>()
        private val server = mock<BluetoothGattServer>()
        private val characteristic = mock<BluetoothGattCharacteristic>()
        val writes = mutableListOf<ByteArray>()
        var acceptsWrite = true
        val state = BitchatPacket(
            type = MessageType.NOISE_ENCRYPTED.value, senderID = ByteArray(8) { 1 },
            recipientID = ByteArray(8) { 2 }, timestamp = 360_000_000uL,
            payload = ByteArray(142) { it.toByte() }, ttl = 1u
        )
        val presence = BitchatPacket(
            type = MessageType.ANNOUNCE_V2.value, senderID = ByteArray(8) { 3 },
            timestamp = 360_000_000uL, payload = ByteArray(76) { it.toByte() }, ttl = 1u
        )

        init {
            whenever(device.address).thenReturn(address)
            var value = byteArrayOf()
            whenever(characteristic.setValue(any<ByteArray>())).thenAnswer {
                value = it.getArgument<ByteArray>(0).copyOf()
                true
            }
            whenever(gatt.writeCharacteristic(characteristic)).thenAnswer {
                check(client)
                writes.add(value)
                acceptsWrite
            }
            whenever(server.notifyCharacteristicChanged(device, characteristic, false)).thenAnswer {
                check(!client)
                writes.add(value)
                acceptsWrite
            }
            tracker.addDeviceConnection(
                address,
                BluetoothConnectionTracker.DeviceConnection(
                    device = device, gatt = if (client) gatt else null,
                    characteristic = if (client) characteristic else null,
                    isClient = client, linkID = "current"
                )
            )
            if (!client) tracker.addSubscribedDevice(device)
        }

        fun negotiate(mtu: Int) {
            assertTrue(tracker.updateDeviceConnectionIfCurrent(address, "current") { it.copy(mtu = mtu) })
        }

        fun sendState(onComplete: (Boolean) -> Unit) =
            broadcaster.sendStateToLink(address, "current", state, server, characteristic, onComplete)

        fun send(packet: BitchatPacket) =
            broadcaster.sendPacketToLink(RoutedPacket(packet), address, "current", server, characteristic)

        fun complete(status: Int = BluetoothGatt.GATT_SUCCESS, link: String = "current") {
            if (client) broadcaster.onGattClientWriteComplete(address, link, status)
            else broadcaster.onGattServerNotificationComplete(address, link, status)
        }

        override fun close() {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `state releases the exact GATT slot to presence before ordinary traffic resumes`() {
        for (client in listOf(true, false)) QueueFixture(client).use { fixture ->
            with(fixture) {
                negotiate(185)
                val callbacks = mutableListOf<Boolean>()
                val ordinary = state.copy(type = MessageType.MESSAGE.value, payload = byteArrayOf(7))
                val m3 = state.copy(
                    type = MessageType.NOISE_HANDSHAKE.value, payload = ByteArray(64) { it.toByte() },
                    signature = ByteArray(64) { 5 }, ttl = 7u
                )
                assertTrue(send(m3))
                assertArrayEquals(m3.toBinaryData(padding = false), writes.single())
                assertFalse(sendState { callbacks.add(it) })
                complete()
                assertTrue(sendState { success ->
                    callbacks.add(success)
                    assertTrue(send(presence))
                })
                assertFalse(send(presence))
                assertTrue(send(ordinary))
                complete(link = "stale")
                assertTrue(callbacks.isEmpty())
                assertEquals(2, writes.size)
                assertArrayEquals(state.toBinaryData(padding = false), writes[1])
                complete()
                assertEquals(listOf(true), callbacks)
                assertEquals(3, writes.size)
                assertArrayEquals(presence.toBinaryData(padding = false), writes[2])
                complete()
                assertEquals(4, writes.size)
                assertArrayEquals(ordinary.toBinaryData(padding = false), writes[3])
                complete()
                assertEquals(listOf(true), callbacks)
            }
        }
    }

    @Test
    fun `direct handshake honors negotiated size and server subscription without a queued fallback`() {
        QueueFixture(false).use { fixture ->
            with(fixture) {
                val m3 = state.copy(
                    type = MessageType.NOISE_HANDSHAKE.value, payload = ByteArray(64) { it.toByte() },
                    signature = ByteArray(64) { 5 }, ttl = 7u
                )
                val frame = requireNotNull(m3.toBinaryData(padding = false))
                assertEquals(158, frame.size)
                negotiate(frame.size + 2)
                assertFalse(send(m3))
                negotiate(frame.size + 3)
                tracker.removeSubscribedDevice(device)
                assertFalse(send(m3))
                assertFalse(send(presence))
                tracker.addSubscribedDevice(device)
                assertTrue(send(m3))
                assertFalse(send(m3))
                complete()
                scope.advanceTimeBy(1_000L)
                assertArrayEquals(frame, writes.single())
            }
        }
    }

    @Test
    fun `immediate state and presence require the negotiated ATT payload on this generation`() {
        for (client in listOf(true, false)) QueueFixture(client).use { fixture ->
            with(fixture) {
                val callbacks = mutableListOf<Boolean>()
                val stateSize = requireNotNull(state.toBinaryData(padding = false)).size
                val presenceSize = requireNotNull(presence.toBinaryData(padding = false)).size
                assertFalse(sendState { callbacks.add(it) })
                assertFalse(send(presence))
                negotiate(presenceSize + 2)
                assertFalse(send(presence))
                assertTrue(writes.isEmpty())
                negotiate(presenceSize + 3)
                assertTrue(send(presence))
                complete()
                negotiate(stateSize + 2)
                assertFalse(sendState { callbacks.add(it) })
                assertEquals(1, writes.size)
                negotiate(stateSize + 3)
                assertTrue(sendState { callbacks.add(it) })
                complete()
                assertEquals(listOf(true), callbacks)
                assertEquals(2, writes.size)
            }
        }
    }

    @Test
    fun `rejected state never queues and an admitted failure completes once without retry`() {
        for (client in listOf(true, false)) QueueFixture(client).use { fixture ->
            with(fixture) {
                negotiate(185)
                val callbacks = mutableListOf<Boolean>()
                acceptsWrite = false
                assertFalse(sendState { callbacks.add(it) })
                assertTrue(callbacks.isEmpty())
                acceptsWrite = true
                assertTrue(sendState { callbacks.add(it) })
                complete(BluetoothGatt.GATT_FAILURE)
                complete()
                scope.advanceTimeBy(1_000L)
                assertEquals(listOf(false), callbacks)
                assertEquals(2, writes.size)
                assertTrue(send(presence))
            }
        }
    }

    @Test
    fun `state is aborted once on disconnect replacement or shutdown and never follows another generation`() {
        for (cause in listOf("disconnect", "replace", "shutdown")) QueueFixture(false).use { fixture ->
            with(fixture) {
                negotiate(185)
                val callbacks = mutableListOf<Boolean>()
                assertTrue(sendState { callbacks.add(it) })
                when (cause) {
                    "disconnect" -> tracker.cleanupDeviceConnectionIfCurrent(address, "current")
                    "replace" -> tracker.addDeviceConnection(
                        address, BluetoothConnectionTracker.DeviceConnection(device = device, linkID = "new", mtu = 185)
                    )
                    "shutdown" -> broadcaster.shutdown()
                }
                assertEquals(listOf(false), callbacks)
                complete()
                broadcaster.onLinkDisconnected(address, "current")
                assertFalse(sendState { callbacks.add(it) })
                assertFalse(send(presence))
                assertEquals(listOf(false), callbacks)
                assertEquals(1, writes.size)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `direct presence never queues behind traffic or retries a failed write`() {
        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(scope, tracker, null, "0102030405060708")
        val device = mock<BluetoothDevice>()
        val address = "AA:BB:CC:DD:EE:02"
        whenever(device.address).thenReturn(address)
        val gatt = mock<BluetoothGatt>()
        val writes = AtomicInteger()
        whenever(gatt.writeCharacteristic(any())).thenAnswer { writes.incrementAndGet() == 1 }
        val link = BluetoothConnectionTracker.DeviceConnection(
            device = device, gatt = gatt, characteristic = mock(), isClient = true, linkID = "link", mtu = 185
        )
        val presence = RoutedPacket(BitchatPacket(
            type = MessageType.ANNOUNCE_V2.value, senderID = ByteArray(8),
            timestamp = 360_000_000uL, payload = ByteArray(76), ttl = 1u
        ))
        fun send() = broadcaster.sendPacketToLink(presence, address, "link", null, null)
        try {
            tracker.addDeviceConnection(address, link)
            assertFalse(broadcaster.broadcastPacket(presence, null, null))
            assertTrue(send())
            assertFalse(send())
            broadcaster.onGattClientWriteComplete(address, "link", BluetoothGatt.GATT_FAILURE)
            scope.advanceTimeBy(1_000L)
            assertEquals(1, writes.get())
            assertFalse(send())
            scope.advanceTimeBy(1_000L)
            assertEquals(2, writes.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `link replacement at same address stops obsolete retries while replacement link drains`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = "0102030405060708"
        )

        val address = "AA:BB:CC:DD:EE:01"
        val device = mock<BluetoothDevice>()
        whenever(device.address).thenReturn(address)

        val oldChar = mock<BluetoothGattCharacteristic>()
        val oldGatt = mock<BluetoothGatt>()
        val oldWriteAttempts = AtomicInteger(0)
        whenever(oldGatt.writeCharacteristic(any())).thenAnswer {
            oldWriteAttempts.incrementAndGet()
            false // Reject initial write so broadcaster schedules a retry
        }

        val newChar = mock<BluetoothGattCharacteristic>()
        val newGatt = mock<BluetoothGatt>()
        val newWriteAttempts = AtomicInteger(0)
        whenever(newGatt.writeCharacteristic(any())).thenAnswer {
            newWriteAttempts.incrementAndGet()
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                BluetoothConnectionTracker.DeviceConnection(
                    device = device,
                    gatt = oldGatt,
                    characteristic = oldChar,
                    isClient = true,
                    linkID = "link-gen-1"
                )
            )

            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray("0102030405060708"),
                timestamp = 1_700_000_000_000uL,
                payload = "hello".toByteArray(),
                ttl = 5u
            )

            // Queue on link-gen-1 -> immediate write attempt fails and schedules 15ms retry
            assertTrue(
                broadcaster.sendPacketToLink(
                    routed = RoutedPacket(packet),
                    deviceAddress = address,
                    linkID = "link-gen-1",
                    gattServer = null,
                    characteristic = null
                )
            )
            assertEquals(1, oldWriteAttempts.get())

            // Replace connection at the SAME address with link-gen-2 before retry fires
            tracker.addDeviceConnection(
                address,
                BluetoothConnectionTracker.DeviceConnection(
                    device = device,
                    gatt = newGatt,
                    characteristic = newChar,
                    isClient = true,
                    linkID = "link-gen-2"
                )
            )

            // Advance well past multiple retry backoff windows: obsolete link-gen-1 must NOT retry
            scope.advanceTimeBy(1_000L)
            scope.runCurrent()
            assertEquals(
                "obsolete link generation must stop retrying once replaced at the same address",
                1,
                oldWriteAttempts.get()
            )

            // Sending on the replacement generation drains normally
            assertTrue(
                broadcaster.sendPacketToLink(
                    routed = RoutedPacket(packet),
                    deviceAddress = address,
                    linkID = "link-gen-2",
                    gattServer = null,
                    characteristic = null
                )
            )
            assertEquals(1, newWriteAttempts.get())
            broadcaster.onGattClientWriteComplete(address, "link-gen-2", BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertEquals(1, oldWriteAttempts.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }
}
