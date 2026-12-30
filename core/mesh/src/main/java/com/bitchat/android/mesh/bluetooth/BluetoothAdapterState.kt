package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/**
 * Whether the phone's Bluetooth is on. Android discards every GATT server, connection, scan and
 * advertisement when it goes off, so [session] changes each time it comes on: anything opened in
 * an earlier session is dead, even if the "off" in between was never delivered.
 */
internal data class BluetoothAdapterState(val isOn: Boolean, val session: Long)

/** Current and future states of this adapter. Only the latest one matters, so older ones may be skipped. */
internal fun BluetoothAdapter.states(context: Context): Flow<BluetoothAdapterState> = callbackFlow {
    val lock = Any()
    var session = 0L
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Turning on and turning off count as off: the stack accepts no work in either.
            val isOn = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) ==
                BluetoothAdapter.STATE_ON
            synchronized(lock) {
                if (isOn) session++
                trySend(BluetoothAdapterState(isOn, session))
            }
        }
    }
    // Register before reading, so no change can fall between the two.
    synchronized(lock) {
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        trySend(BluetoothAdapterState(isEnabled, session))
    }
    awaitClose { context.unregisterReceiver(receiver) }
}.buffer(Channel.CONFLATED)
