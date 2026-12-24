package com.bitchat.android.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothStatusCodes
import android.os.Build
import android.os.DeadObjectException
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.LinkedList

/**
 * The packets waiting on each link, sent one at a time and tried again while the link lasts.
 *
 * A queue belongs to one link generation in one direction, so nothing meant for a link that has
 * gone can reach the one that took its place.
 */
internal class BluetoothLinkSendQueue(
    private val connectionScope: CoroutineScope,
    private val connectionTracker: BluetoothConnectionTracker,
    private val onDeadLink: ((deviceAddress: String, linkID: String) -> Unit)?
) {
    private enum class SendDirection { CLIENT_WRITE, SERVER_NOTIFICATION }

    private data class SendKey(
        val deviceAddress: String,
        val linkID: String,
        val direction: SendDirection
    )

    private data class PendingSend(
        val data: ByteArray,
        val device: BluetoothDevice,
        val gatt: BluetoothGatt? = null,
        val gattServer: BluetoothGattServer? = null,
        val characteristic: BluetoothGattCharacteristic,
        var callbackFailures: Int = 0,
        var startRetries: Int = 0,
        /** Live media only: a send still queued past this instant is stale and dropped (0 = none). */
        val deadlineNs: Long = 0L
    ) {
        val isLive: Boolean get() = deadlineNs != 0L
    }

    private class LinkSendState {
        val pending = LinkedList<PendingSend>()
        var pendingBytes = 0
        var pendingLiveSends = 0
        var inFlight = false
        var retryScheduled = false

        /** Number of [pending] sends, for [backlogOf]. Zero once the link's queue is dropped. */
        val backlog = MutableStateFlow(0)
    }

    private val sendLock = Any()
    @Volatile var expiredLiveSends: Int = 0
        private set
    private val sendStates = mutableMapOf<SendKey, LinkSendState>()

    /** Drops a link's queue. Call with [sendLock] held. */
    private fun dropSendState(key: SendKey) {
        sendStates.remove(key)?.backlog?.value = 0
    }

    /** Number of sends waiting on [link], or null when it has no queue. */
    fun backlogOf(link: BluetoothConnectionTracker.DeviceConnection): StateFlow<Int>? {
        val direction = if (link.isClient) SendDirection.CLIENT_WRITE else SendDirection.SERVER_NOTIFICATION
        val key = SendKey(link.device.address, link.linkID, direction)
        return synchronized(sendLock) { sendStates[key]?.backlog }
    }

    private enum class StartOutcome { ACCEPTED, RETRYABLE_FAILURE, FATAL_FAILURE }

    private fun Throwable.isDeadObject(): Boolean =
        this is DeadObjectException || cause is DeadObjectException

    /**
     * Send data to a single subscribed server link (server->client)
     */
    fun notifyDeviceConn(
        deviceConn: BluetoothConnectionTracker.DeviceConnection,
        data: ByteArray,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?,
        deadlineNs: Long = 0L
    ): Boolean {
        val server = gattServer ?: return false
        val char = characteristic ?: return false
        if (deviceConn.isClient || !deviceConn.isSubscribed) return false
        return enqueueSend(
            SendKey(deviceConn.device.address, deviceConn.linkID, SendDirection.SERVER_NOTIFICATION),
            PendingSend(data, deviceConn.device, gattServer = server, characteristic = char, deadlineNs = deadlineNs)
        )
    }

    /**
     * Send data to a single device (client->server)
     */
    fun writeToDeviceConn(
        deviceConn: BluetoothConnectionTracker.DeviceConnection, 
        data: ByteArray,
        deadlineNs: Long = 0L
    ): Boolean {
        val gatt = deviceConn.gatt ?: return false
        val char = deviceConn.characteristic ?: return false
        return enqueueSend(
            SendKey(deviceConn.device.address, deviceConn.linkID, SendDirection.CLIENT_WRITE),
            PendingSend(data, deviceConn.device, gatt = gatt, characteristic = char, deadlineNs = deadlineNs)
        )
    }

    /** Length of the longest queue. */
    fun deepestBacklog(): Int = synchronized(sendLock) {
        sendStates.values.maxOfOrNull { it.pending.size } ?: 0
    }

    /**
     * Android permits only one outstanding GATT operation per link. Queueing here mirrors the
     * readiness-driven iOS transport and prevents later voice frames from overwriting an operation
     * that the controller has not completed yet.
     */
    private fun enqueueSend(key: SendKey, request: PendingSend): Boolean {
        val startNow = synchronized(sendLock) {
            val state = sendStates.getOrPut(key, ::LinkSendState)
            if (request.isLive && state.pendingLiveSends >= MAX_PENDING_LIVE_SENDS_PER_LINK) {
                expiredLiveSends++
                return false
            }
            if (
                state.pending.size >= MAX_PENDING_SENDS_PER_LINK ||
                state.pendingBytes + request.data.size > MAX_PENDING_BYTES_PER_LINK
            ) {
                Log.w(TAG, "BLE send queue full for ${key.direction}; rejecting ${request.data.size} bytes")
                return false
            }
            if (request.isLive) {
                state.pending.addLast(request)
                state.pendingLiveSends++
            } else if (state.pendingLiveSends == 0) {
                state.pending.addLast(request)
            } else {
                // Prioritize non-live traffic (chat, Noise handshakes, ANNOUNCE, control) ahead of
                // queued live media while keeping any in-flight head untouched and preserving FIFO
                // order among non-live packets.
                val iter = state.pending.listIterator()
                if (state.inFlight && iter.hasNext()) {
                    iter.next()
                }
                while (iter.hasNext()) {
                    if (iter.next().isLive) {
                        iter.previous()
                        break
                    }
                }
                iter.add(request)
            }
            state.pendingBytes += request.data.size
            state.backlog.value = state.pending.size
            if (!state.inFlight && !state.retryScheduled) {
                state.inFlight = true
                true
            } else {
                false
            }
        }
        return if (startNow) startHead(key) else true
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission", "ObsoleteSdkInt")
    private fun startHead(key: SendKey): Boolean {
        val request = synchronized(sendLock) {
            val state = sendStates[key] ?: return false
            // Live frames that waited past their deadline would only arrive stale: drop them so
            // the queue (and the stream's latency) drains instead of growing.
            val now = System.nanoTime()
            while (true) {
                val head = state.pending.peekFirst() ?: break
                if (head.deadlineNs == 0L || now <= head.deadlineNs) break
                state.pending.removeFirst()
                state.pendingBytes -= head.data.size
                if (head.isLive) state.pendingLiveSends--
                expiredLiveSends++
            }
            state.backlog.value = state.pending.size
            if (state.pending.isEmpty()) {
                state.inFlight = false
                dropSendState(key)
                return false
            }
            state.pending.peekFirst()
        } ?: return false
        val outcome = try {
            val accepted = when (key.direction) {
                SendDirection.CLIENT_WRITE -> {
                    val gatt = request.gatt
                    if (gatt == null) {
                        false
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(
                            request.characteristic,
                            request.data,
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        request.characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        request.characteristic.value = request.data
                        gatt.writeCharacteristic(request.characteristic)
                    }
                }
                SendDirection.SERVER_NOTIFICATION -> {
                    val server = request.gattServer
                    if (server == null) {
                        false
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        server.notifyCharacteristicChanged(
                            request.device,
                            request.characteristic,
                            false,
                            request.data
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        request.characteristic.value = request.data
                        server.notifyCharacteristicChanged(request.device, request.characteristic, false)
                    }
                }
            }
            if (accepted) StartOutcome.ACCEPTED else StartOutcome.RETRYABLE_FAILURE
        } catch (error: Throwable) {
            if (error.isDeadObject()) {
                Log.w(TAG, "BLE ${key.direction} binder dead; dropping pending sends: ${error.message}")
                StartOutcome.FATAL_FAILURE
            } else if (error is Exception) {
                Log.w(TAG, "BLE ${key.direction} failed to start: ${error.message}")
                StartOutcome.RETRYABLE_FAILURE
            } else {
                throw error
            }
        }
        return when (outcome) {
            StartOutcome.ACCEPTED -> true
            StartOutcome.RETRYABLE_FAILURE -> rejectStart(key)
            StartOutcome.FATAL_FAILURE -> {
                synchronized(sendLock) { dropSendState(key) }
                onDeadLink?.invoke(key.deviceAddress, key.linkID)
                false
            }
        }
    }

    private fun isLinkStillConnected(key: SendKey): Boolean {
        val current = connectionTracker.getDeviceConnection(key.deviceAddress, key.linkID) ?: return false
        return when (key.direction) {
            SendDirection.CLIENT_WRITE -> current.isClient && current.isReady
            SendDirection.SERVER_NOTIFICATION -> !current.isClient && current.isSubscribed
        }
    }

    private fun rejectStart(key: SendKey): Boolean {
        val linkAlive = isLinkStillConnected(key)
        var nextDelayMs = SEND_RETRY_DELAY_MS
        val schedule = synchronized(sendLock) {
            val state = sendStates[key] ?: return false
            state.inFlight = false
            val head = state.pending.peekFirst() ?: run {
                dropSendState(key)
                return false
            }
            if (!linkAlive) {
                Log.d(TAG, "BLE ${key.direction} link disconnected or replaced; clearing ${state.pending.size} pending sends")
                dropSendState(key)
                return false
            }
            head.startRetries++
            if (state.retryScheduled) {
                false
            } else {
                // Bounded exponential backoff (15ms -> 30ms -> 60ms -> 120ms -> 250ms) so transient
                // GATT busy never spins CPU and accepted file transfers are never silently dropped
                // while this link generation remains connected.
                val shift = (head.startRetries - 1).coerceAtMost(4)
                nextDelayMs = (SEND_RETRY_DELAY_MS shl shift).coerceAtMost(MAX_START_RETRY_DELAY_MS)
                state.retryScheduled = true
                true
            }
        }
        if (schedule) {
            connectionScope.launch {
                delay(nextDelayMs)
                val stillConnected = isLinkStillConnected(key)
                val retry = synchronized(sendLock) {
                    val state = sendStates[key] ?: return@synchronized false
                    state.retryScheduled = false
                    if (!stillConnected) {
                        dropSendState(key)
                        false
                    } else if (!state.inFlight && state.pending.isNotEmpty()) {
                        state.inFlight = true
                        true
                    } else false
                }
                if (retry) startHead(key)
            }
        }
        return linkAlive
    }

    fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) {
        completeSend(SendKey(deviceAddress, linkID, SendDirection.CLIENT_WRITE), status)
    }

    fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) {
        if (linkID == null) return
        completeSend(SendKey(deviceAddress, linkID, SendDirection.SERVER_NOTIFICATION), status)
    }

    private fun completeSend(key: SendKey, status: Int) {
        var retry = false
        val startNext = synchronized(sendLock) {
            val state = sendStates[key] ?: return
            val head = state.pending.peekFirst() ?: run {
                dropSendState(key)
                return
            }
            state.inFlight = false
            if (status != BluetoothGatt.GATT_SUCCESS && head.callbackFailures < MAX_CALLBACK_RETRIES) {
                head.callbackFailures++
                retry = true
                false
            } else {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "BLE ${key.direction} failed with status $status after retries")
                }
                state.pending.removeFirst()
                state.pendingBytes -= head.data.size
                if (head.isLive) state.pendingLiveSends--
                state.backlog.value = state.pending.size
                if (state.pending.isEmpty()) {
                    dropSendState(key)
                    false
                } else {
                    state.inFlight = true
                    true
                }
            }
        }
        if (retry) {
            rejectStart(key)
        } else if (startNext) {
            if (isLinkStillConnected(key)) {
                startHead(key)
            } else {
                synchronized(sendLock) { dropSendState(key) }
            }
        }
    }

    fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
        synchronized(sendLock) {
            dropSendState(SendKey(deviceAddress, linkID, SendDirection.SERVER_NOTIFICATION))
        }
    }

    fun onLinkDisconnected(deviceAddress: String, linkID: String?) {
        synchronized(sendLock) {
            sendStates.keys
                .filter { it.deviceAddress == deviceAddress && (linkID == null || it.linkID == linkID) }
                .forEach(::dropSendState)
        }
    }

    fun dropAll() {
        synchronized(sendLock) { sendStates.keys.toList().forEach(::dropSendState) }
    }

    companion object {
        private const val TAG = "BluetoothLinkSendQueue"
        private const val MAX_PENDING_SENDS_PER_LINK = 256
        /** Conservative per-link cap for queued live media so chat/Noise/control never starve. */
        const val MAX_PENDING_LIVE_SENDS_PER_LINK = 32
        private const val MAX_PENDING_BYTES_PER_LINK = 1_048_576
        private const val SEND_RETRY_DELAY_MS = 15L
        private const val MAX_START_RETRY_DELAY_MS = 250L
        private const val MAX_CALLBACK_RETRIES = 3
    }
}
