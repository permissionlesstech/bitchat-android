package com.bitchat.android.onboarding

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyStatusTest {

    private fun status(
        bleEnabled: Boolean = true,
        permissionsGranted: Boolean = true,
        bluetoothOn: Boolean = true,
        scanNeedsLocation: Boolean = false,
        locationOn: Boolean = true
    ) = nearbyStatus(bleEnabled, permissionsGranted, bluetoothOn, scanNeedsLocation, locationOn)

    @Test
    fun `asks for the permission before the radio`() {
        assertEquals(
            NearbyStatus.NEEDS_PERMISSION,
            status(permissionsGranted = false, bluetoothOn = false)
        )
        assertEquals(NearbyStatus.BLUETOOTH_OFF, status(bluetoothOn = false))
        assertEquals(NearbyStatus.READY, status())
    }

    @Test
    fun `device location matters only where scanning depends on it`() {
        assertEquals(NearbyStatus.READY, status(scanNeedsLocation = false, locationOn = false))
        assertEquals(NearbyStatus.LOCATION_OFF, status(scanNeedsLocation = true, locationOn = false))
    }

    @Test
    fun `asks for nothing when bluetooth is not in use`() {
        assertEquals(
            NearbyStatus.READY,
            status(bleEnabled = false, permissionsGranted = false, bluetoothOn = false)
        )
    }

    @Test
    fun `android 12 and newer never ask for location to chat nearby`() {
        listOf(31, 33, 35, 37).forEach { sdk ->
            assertFalse("SDK $sdk", NearbyPermissions.bluetooth(sdk).any { "LOCATION" in it })
        }
        assertEquals(
            listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION),
            NearbyPermissions.bluetooth(30)
        )
    }

    @Test
    fun `wifi aware asks for location only where discovery depends on it`() {
        listOf(30, 31, 32).forEach { sdk ->
            assertTrue("SDK $sdk", Manifest.permission.ACCESS_FINE_LOCATION in NearbyPermissions.wifiAware(sdk))
        }
        listOf(33, 35, 37).forEach { sdk ->
            val asked = NearbyPermissions.wifiAware(sdk)
            assertTrue("SDK $sdk", Manifest.permission.NEARBY_WIFI_DEVICES in asked)
            assertFalse("SDK $sdk", asked.any { "LOCATION" in it })
        }
    }
}
