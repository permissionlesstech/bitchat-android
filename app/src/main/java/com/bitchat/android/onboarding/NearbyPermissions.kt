package com.bitchat.android.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.wifiaware.WifiAwareSupport

/** Runtime permissions of the nearby transports. Everything else is asked for where it is used. */
object NearbyPermissions {

    /** Android 12+ scans without location, because the manifest declares `neverForLocation`. */
    val scanNeedsLocation: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S

    private val location = listOf(
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_FINE_LOCATION
    )

    @SuppressLint("InlinedApi")
    fun bluetooth(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            location
        }

    /**
     * Runtime permissions for the Wi‑Fi Aware transport. Android 12 and older gate its discovery
     * on location; the newer permissions are version-gated because requesting an unknown one comes
     * back permanently denied.
     *
     * ACCESS_LOCAL_NETWORK is defensive: Android 17 gates local network access, and the
     * transport reaches peers over link-local IPv6 sockets. It is granted separately from
     * NEARBY_WIFI_DEVICES but shares its permission group, so the two prompt only once.
     */
    @SuppressLint("InlinedApi")
    fun wifiAware(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            addAll(location)
        }
        // API 37 == Android 17; no named VERSION_CODES constant is available yet.
        if (sdkInt >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    val wifiAwareNeedsLocation: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    /** What Wi-Fi Aware cannot start without. */
    fun wifiAwareRequired(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        wifiAware(sdkInt) - Manifest.permission.ACCESS_LOCAL_NETWORK

    fun wifiAwareGranted(context: Context): Boolean = wifiAwareRequired().all { context.isGranted(it) }

    /** What one tap on "Turn on" asks for: Bluetooth, plus Wi‑Fi Aware when that is switched on. */
    fun toRequest(context: Context): List<String> {
        val wifiAwareInUse = runCatching {
            DebugPreferenceManager.getWifiAwareEnabled(false) && WifiAwareSupport.isSupported(context)
        }.getOrDefault(false)
        return (bluetooth() + if (wifiAwareInUse) wifiAware() else emptyList()).distinct()
    }

    fun bluetoothGranted(context: Context): Boolean = bluetooth().all { context.isGranted(it) }
}

internal fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
