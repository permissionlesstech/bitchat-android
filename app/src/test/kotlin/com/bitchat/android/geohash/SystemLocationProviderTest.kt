package com.bitchat.android.geohash

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SystemLocationProviderTest {

    @After
    fun tearDown() {
        LiveLocationPrivacyGate.update(false)
    }

    @Test
    fun `requestFreshLocation on non-Looper background thread passes main Looper on API 28`() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        LiveLocationPrivacyGate.update(true)

        val mockLocationManager = mock<LocationManager>()
        whenever(mockLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)

        val contextWrapper = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCATION_SERVICE) mockLocationManager else super.getSystemService(name)
        }
        val provider = SystemLocationProvider(contextWrapper)

        val delivered = AtomicReference<Location?>()
        val callDone = CountDownLatch(1)
        val workerError = AtomicReference<Throwable?>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.execute {
                try {
                    assertNull("Worker thread must not have a Looper", Looper.myLooper())
                    provider.requestFreshLocation { loc -> delivered.set(loc) }
                } catch (t: Throwable) {
                    workerError.set(t)
                } finally {
                    callDone.countDown()
                }
            }
            assertTrue(callDone.await(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertNull("requestFreshLocation must not throw on non-Looper thread", workerError.get())

        val listenerCaptor = argumentCaptor<LocationListener>()
        val looperCaptor = argumentCaptor<Looper>()
        @Suppress("DEPRECATION")
        verify(mockLocationManager).requestSingleUpdate(
            eq(LocationManager.GPS_PROVIDER),
            listenerCaptor.capture(),
            looperCaptor.capture()
        )
        assertEquals(Looper.getMainLooper(), looperCaptor.firstValue)

        // Synthetic location callback completes cleanly.
        val syntheticLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 0.0
            longitude = 0.0
        }
        listenerCaptor.firstValue.onLocationChanged(syntheticLocation)
        assertNotNull(delivered.get())
        assertEquals(0.0, delivered.get()!!.latitude, 0.0)
        provider.cancel()
    }
}
