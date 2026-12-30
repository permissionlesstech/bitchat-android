package com.bitchat.android.hotspot

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log

/** Keeps the processor and the Wi-Fi radio awake while the hotspot runs. */
internal class HotspotRadioLocks(private val context: Context) {
    private companion object {
        const val TAG = "HotspotMgr"
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    /**
     * Acquire WakeLock and WifiLock to keep hotspot active.
     */
    fun acquire() {
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "BitChat:HotspotWakeLock"
            )
            wakeLock?.acquire(30 * 60 * 1000L)

            val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val lockType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            } else {
                android.net.wifi.WifiManager.WIFI_MODE_FULL
            }
            wifiLock = wifiManager.createWifiLock(lockType, "BitChat:HotspotWifiLock")
            wifiLock?.acquire()

            Log.d(TAG, "Acquired WakeLock and WifiLock")
        } catch (e: Exception) {
            Log.e(TAG, "Error acquiring locks", e)
        }
    }

    /**
     * Release WakeLock and WifiLock.
     */
    fun release() {
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                }
            }
            wakeLock = null

            wifiLock?.let {
                if (it.isHeld) {
                    it.release()
                }
            }
            wifiLock = null

            Log.d(TAG, "Released WakeLock and WifiLock")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing locks", e)
        }
    }
}
