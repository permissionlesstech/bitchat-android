package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection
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
import org.mockito.kotlin.doAnswer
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
    private val broadcaster = BluetoothPacketBroadcaster(scope, tracker, FragmentManager(), "0011223344556677")
    private val writtenAt = mutableListOf<Long>()

    @After
    fun tearDown() {
        broadcaster.shutdown()
        tracker.stop()
    }

    @Test
    fun `a peer without a link holds nothing up`() {
        val sending = scope.launch { assertFalse(broadcaster.sendBulkToPeer(packet(0))) }
        scope.runCurrent()
        assertTrue(sending.isCompleted)
    }

    @Test
    fun `every frame of a large packet takes its turn, also on an idle link`() {
        connect(completeWrites = true)

        val sending = scope.launch { assertTrue(broadcaster.sendBulkToPeer(packet(0, size = 1_200))) }
        scope.advanceUntilIdle()

        assertTrue(sending.isCompleted)
        assertTrue("fragments: ${writtenAt.size}", writtenAt.size >= 3)
        assertEquals(writtenAt.indices.map { (it + 1) * 100L }, writtenAt)
    }

    @Test
    fun `a backlog holds bulk traffic until enough of it is sent`() {
        connect()
        send(40)
        val sending = scope.launch { broadcaster.sendBulkToPeer(packet(0)) }

        scope.advanceTimeBy(1_000L)
        repeat(30) { completeOne() }
        assertFalse(sending.isCompleted)
        repeat(5) { completeOne() }
        assertTrue(sending.isCompleted)
    }

    @Test
    fun `losing the link releases whoever waits for it`() {
        connect()
        send(40)
        val sending = scope.launch { broadcaster.sendBulkToPeer(packet(0, size = 1_200)) }
        scope.advanceTimeBy(1_000L)
        assertFalse(sending.isCompleted)

        tracker.removeConnections(ConnectionRole.CLIENT)
        broadcaster.onLinkDisconnected(ADDRESS, LINK)
        scope.runCurrent()
        assertTrue(sending.isCompleted)
    }

    @Test
    fun `whoever gives up on a large packet stops the rest of it`() {
        connect(completeWrites = true)
        val sending = scope.launch { broadcaster.sendBulkToPeer(packet(0, size = 5_000)) }
        scope.advanceTimeBy(250L)

        sending.cancel()
        scope.advanceUntilIdle()

        assertEquals(listOf(100L, 200L), writtenAt)
    }

    private suspend fun BluetoothPacketBroadcaster.sendBulkToPeer(packet: BitchatPacket) =
        sendBulkToPeer(RoutedPacket(packet), PEER, null, null)

    // Random, because the encoder compresses anything regular.
    private fun packet(id: Int, size: Int = 1) =
        BitchatPacket(MessageType.MESSAGE.value, 1u, "0011223344556677", Random(id).nextBytes(size))

    @Suppress("DEPRECATION")
    private fun connect(completeWrites: Boolean = false) {
        val device = mock<BluetoothDevice> { on { address } doReturn ADDRESS }
        val gatt = mock<BluetoothGatt> {
            on { writeCharacteristic(any()) } doAnswer {
                writtenAt += scope.currentTime
                if (completeWrites) scope.launch { reportWritten() }
                true
            }
        }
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

    private fun reportWritten() =
        broadcaster.onGattClientWriteComplete(ADDRESS, LINK, BluetoothGatt.GATT_SUCCESS)

    private fun completeOne() {
        reportWritten()
        scope.runCurrent()
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:01"
        const val LINK = "link-1"
        const val PEER = "1111111111111111"
    }
}
