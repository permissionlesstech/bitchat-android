package com.bitchat.android.geohash

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/** Synthetic coordinates near 0°/0° only. No real location is read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], application = Application::class)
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

    @Test
    fun `requestFreshLocation races GPS and network providers so indoor network fixes do not wait on GPS`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = shadowOf(locationManager)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

        val provider = SystemLocationProvider(app, isAllowed = { true })
        var received: Location? = null
        var calls = 0
        provider.requestFreshLocation { loc ->
            calls++
            received = loc
        }

        // Both GPS and network listeners must be active simultaneously.
        @Suppress("DEPRECATION")
        assertEquals(2, shadowLm.requestLocationUpdateListeners.size)

        // Network returns an indoor fix while GPS stays silent.
        val networkFix = Location(LocationManager.NETWORK_PROVIDER).apply {
            latitude = 0.0001
            longitude = -0.0002
            accuracy = 20f
        }
        shadowLm.simulateLocation(networkFix)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, calls)
        assertNotNull(received)
        assertEquals(0.0001, received!!.latitude, 1e-6)
        assertEquals(-0.0002, received!!.longitude, 1e-6)
        // Both listeners must be cleaned up once the winning provider answered.
        @Suppress("DEPRECATION")
        assertTrue(shadowLm.requestLocationUpdateListeners.isEmpty())
    }

    @Test
    fun `requestLocationUpdates attaches to present disabled GPS provider so later enablement delivers fixes`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = shadowOf(locationManager)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

        val provider = SystemLocationProvider(app, isAllowed = { true })
        val fixes = mutableListOf<Location>()
        provider.requestLocationUpdates(10_000L, 0f) { fixes += it }

        // Enable GPS later and simulate a GPS fix; updates must arrive without re-registering.
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val gpsFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 0.0003
            longitude = -0.0004
            accuracy = 4f
        }
        shadowLm.simulateLocation(gpsFix)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, fixes.size)
        assertEquals(0.0003, fixes.single().latitude, 1e-6)

        // Network fixes also still arrive on the independent listener and removeLocationUpdates clears both.
        val networkFix = Location(LocationManager.NETWORK_PROVIDER).apply {
            latitude = 0.0005
            longitude = -0.0006
            accuracy = 15f
        }
        shadowLm.simulateLocation(networkFix)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, fixes.size)
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun `updates that save power leave the GPS alone where something else is on`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val shadowLm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        val provider = SystemLocationProvider(app, isAllowed = { true })
        val callback: (Location) -> Unit = {}

        provider.requestLocationUpdates(60_000L, 0f, savePower = true, callback)
        assertTrue(shadowLm.getLegacyLocationRequests(LocationManager.GPS_PROVIDER).isEmpty())
        assertEquals(1, shadowLm.getLegacyLocationRequests(LocationManager.NETWORK_PROVIDER).size)
        provider.removeLocationUpdates(callback)
        assertTrue(shadowLm.getLegacyLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty())

        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        provider.requestLocationUpdates(60_000L, 0f, savePower = true, callback)
        assertEquals(1, shadowLm.getLegacyLocationRequests(LocationManager.GPS_PROVIDER).size)
    }

    @Test
    fun `requestFreshLocation does not register second provider if first completes during registration`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val mockLocationManager = mock<LocationManager>()
        whenever(mockLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        whenever(mockLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)

        val immediateGpsFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 0.0002
            longitude = -0.0003
        }
        @Suppress("DEPRECATION")
        doAnswer { invocation ->
            val listener = invocation.getArgument<LocationListener>(1)
            // Simulate main-thread completion beating registration of the second provider.
            listener.onLocationChanged(immediateGpsFix)
            null
        }.whenever(mockLocationManager).requestSingleUpdate(
            eq(LocationManager.GPS_PROVIDER),
            any<LocationListener>(),
            any<Looper>()
        )

        val contextWrapper = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCATION_SERVICE) mockLocationManager else super.getSystemService(name)
        }
        val provider = SystemLocationProvider(contextWrapper, isAllowed = { true })

        var received: Location? = null
        var calls = 0
        provider.requestFreshLocation { loc ->
            calls++
            received = loc
        }

        assertEquals(1, calls)
        assertNotNull(received)
        assertEquals(0.0002, received!!.latitude, 1e-6)
        @Suppress("DEPRECATION")
        verify(mockLocationManager, never()).requestSingleUpdate(
            eq(LocationManager.NETWORK_PROVIDER),
            any<LocationListener>(),
            any<Looper>()
        )
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun `requestFreshLocation on API 30 does not query second provider after first completes`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val mockLocationManager = mock<LocationManager>()
        whenever(mockLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        whenever(mockLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)

        val immediateGpsFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 0.0004
            longitude = -0.0005
        }
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val consumer = invocation.getArgument<Consumer<Location?>>(3)
            consumer.accept(immediateGpsFix)
            null
        }.whenever(mockLocationManager).getCurrentLocation(
            eq(LocationManager.GPS_PROVIDER),
            any<CancellationSignal>(),
            any(),
            any<Consumer<Location?>>()
        )

        val contextWrapper = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCATION_SERVICE) mockLocationManager else super.getSystemService(name)
        }
        val provider = SystemLocationProvider(contextWrapper, isAllowed = { true })

        var received: Location? = null
        var calls = 0
        provider.requestFreshLocation { loc ->
            calls++
            received = loc
        }

        assertEquals(1, calls)
        assertNotNull(received)
        assertEquals(0.0004, received!!.latitude, 1e-6)
        verify(mockLocationManager, never()).getCurrentLocation(
            eq(LocationManager.NETWORK_PROVIDER),
            any<CancellationSignal>(),
            any(),
            any<Consumer<Location?>>()
        )
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun `requestFreshLocation on API 30 finishes with null when first returns null and second throws`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val mockLocationManager = mock<LocationManager>()
        whenever(mockLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        whenever(mockLocationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)

        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val consumer = invocation.getArgument<Consumer<Location?>>(3)
            consumer.accept(null)
            null
        }.whenever(mockLocationManager).getCurrentLocation(
            eq(LocationManager.GPS_PROVIDER),
            any<CancellationSignal>(),
            any(),
            any<Consumer<Location?>>()
        )
        whenever(
            mockLocationManager.getCurrentLocation(
                eq(LocationManager.NETWORK_PROVIDER),
                any<CancellationSignal>(),
                any(),
                any<Consumer<Location?>>()
            )
        ).thenThrow(SecurityException("synthetic provider error"))

        val contextWrapper = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCATION_SERVICE) mockLocationManager else super.getSystemService(name)
        }
        val provider = SystemLocationProvider(contextWrapper, isAllowed = { true })

        var calls = 0
        var received: Location? = Location(LocationManager.GPS_PROVIDER)
        provider.requestFreshLocation { loc ->
            calls++
            received = loc
        }

        assertEquals(1, calls)
        assertNull(received)
    }
}
