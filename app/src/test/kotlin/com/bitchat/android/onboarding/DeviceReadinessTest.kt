package com.bitchat.android.onboarding

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceReadinessTest {

    @Test
    fun `bluetooth and location statuses reflect live system state`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val readiness = DeviceReadiness(app)

        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(false)
        assertEquals(BluetoothStatus.DISABLED, readiness.checkBluetoothStatus())
        shadowOf(adapter).setEnabled(true)
        assertEquals(BluetoothStatus.ENABLED, readiness.checkBluetoothStatus())

        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        shadowOf(locationManager).setLocationEnabled(false)
        assertEquals(LocationStatus.DISABLED, readiness.checkLocationStatus())
        shadowOf(locationManager).setLocationEnabled(true)
        assertEquals(LocationStatus.ENABLED, readiness.checkLocationStatus())
    }
}
