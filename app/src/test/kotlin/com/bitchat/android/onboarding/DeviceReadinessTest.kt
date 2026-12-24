package com.bitchat.android.onboarding

import android.app.Application
import android.bluetooth.BluetoothManager
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeviceReadinessTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val readiness = DeviceReadiness(app)

    private fun setRadios(bluetooth: Boolean, location: Boolean) {
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(bluetooth)
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(location)
    }

    private fun grantBluetooth() =
        shadowOf(app).grantPermissions(*NearbyPermissions.bluetooth().toTypedArray())

    @Test
    @Config(sdk = [35])
    fun `nearby chat follows permission and radio, and ignores location`() {
        setRadios(bluetooth = false, location = false)
        assertEquals(NearbyStatus.NEEDS_PERMISSION, readiness.nearbyStatus())
        grantBluetooth()
        assertEquals(NearbyStatus.BLUETOOTH_OFF, readiness.nearbyStatus())
        setRadios(bluetooth = true, location = false)
        assertEquals(NearbyStatus.READY, readiness.nearbyStatus())
    }
}
