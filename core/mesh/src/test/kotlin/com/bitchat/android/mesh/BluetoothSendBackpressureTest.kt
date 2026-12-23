package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import com.bitchat.android.mesh.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.BluetoothConnectionTracker.DeviceConnection
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Bulk traffic waits for a link's queue to drain, so live traffic never queues behind much of it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class BluetoothSendBackpressureTest {
    private val scope = TestScope()
    private val tracker = BluetoothConnectionTracker(scope, mock())
    private val broadcaster = BluetoothPacketBroadcaster(scope, tracker, null, "0011223344556677")

    @After
    fun tearDown() {
        broadcaster.shutdown()
        tracker.stop()
    }

    @Test
    fun `a peer without a link holds nothing up`() {
        val waiting = scope.launch { broadcaster.awaitSendRoom(PEER, packet(0)) }
        scope.runCurrent()
        assertTrue(waiting.isCompleted)
    }

    @Test
    fun `bulk traffic is paced by the frames it needs even when the link looks idle`() {
        connect()
        assertEquals(100L, timeUntilRoomFor(packet(0)))
        assertEquals(300L, timeUntilRoomFor(packet(0, size = 1_200)))
    }

    @Test
    fun `a backlog holds bulk traffic until enough of it is sent`() {
        connect()
        send(40)
        val waiting = scope.launch { broadcaster.awaitSendRoom(PEER, packet(0)) }

        scope.advanceTimeBy(1_000L)
        repeat(30) { completeOne() }
        assertFalse(waiting.isCompleted)
        repeat(5) { completeOne() }
        assertTrue(waiting.isCompleted)
    }

    @Test
    fun `losing the link releases whoever waits for it`() {
        connect()
        send(40)
        val waiting = scope.launch { broadcaster.awaitSendRoom(PEER, packet(0)) }
        scope.advanceTimeBy(1_000L)
        assertFalse(waiting.isCompleted)

        tracker.removeConnections(ConnectionRole.CLIENT)
        broadcaster.onLinkDisconnected(ADDRESS, LINK)
        scope.runCurrent()
        assertTrue(waiting.isCompleted)
    }

    private fun timeUntilRoomFor(packet: BitchatPacket): Long {
        val start = scope.currentTime
        scope.launch { broadcaster.awaitSendRoom(PEER, packet) }
        scope.advanceUntilIdle()
        return scope.currentTime - start
    }

    // Random, because the encoder compresses anything regular.
    private fun packet(id: Int, size: Int = 1) =
        BitchatPacket(MessageType.MESSAGE.value, 1u, "0011223344556677", Random(id).nextBytes(size))

    @Suppress("DEPRECATION")
    private fun connect() {
        val device = mock<BluetoothDevice> { on { address } doReturn ADDRESS }
        val gatt = mock<BluetoothGatt> { on { writeCharacteristic(any()) } doReturn true }
        tracker.addDeviceConnection(
            ADDRESS,
            DeviceConnection(
                device = device,
                gatt = gatt,
                characteristic = mock(),
                role = ConnectionRole.CLIENT,
                linkID = LINK,
                observedPeerID = PEER
            )
        )
    }

    private fun send(count: Int) = repeat(count) {
        assertTrue(broadcaster.sendPacketToPeer(RoutedPacket(packet(it)), PEER, null, null))
    }

    private fun completeOne() {
        broadcaster.onGattClientWriteComplete(ADDRESS, LINK, BluetoothGatt.GATT_SUCCESS)
        scope.runCurrent()
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:01"
        const val LINK = "link-1"
        const val PEER = "1111111111111111"
    }
}
