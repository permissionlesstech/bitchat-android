package com.bitchat.android.geohash

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.bitchat.android.services.DataManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowGeocoder

/**
 * Which channel is selected, what survives a restart, and what is revoked with location access.
 * Synthetic coordinates near 0°/0° only. No real location is read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LocationChannelManagerTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private val dataManager = DataManager(app)
    private val managers = mutableListOf<LocationChannelManager>()
    private val farAway = GeohashChannel(GeohashChannelLevel.CITY, "zzzzz")

    @Before
    fun setUp() {
        // The platform geocoder, answering nothing, so no name lookup leaves the process.
        ShadowGeocoder.setIsPresent(true)
    }

    @After
    fun tearDown() {
        managers.forEach(LocationChannelManager::cleanup)
        LiveLocationPrivacyGate.update(false)
    }

    @Test
    fun `a fresh install starts on mesh without location access`() {
        val manager = start()

        assertEquals(ChannelID.Mesh, manager.selectedChannel.value)
        assertFalse(manager.teleported.value)
        assertEquals(LocationChannelManager.PermissionState.DENIED, manager.permissionState.value)
        assertTrue(manager.availableChannels.value.isEmpty())
    }

    @Test
    fun `a manually chosen channel survives a restart without location access`() {
        start().selectManual(farAway)

        val restarted = start()

        assertEquals(ChannelID.Location(farAway), restarted.selectedChannel.value)
        assertTrue(restarted.teleported.value)
        assertTrue(restarted.canUseSelectedLocationChannel(farAway))
        assertFalse(restarted.isSelectedChannelLiveDerived(farAway))
    }

    @Test
    fun `generic selection counts as manual`() {
        val manager = start()

        manager.select(ChannelID.Location(farAway))
        assertTrue(manager.teleported.value)
        assertTrue(manager.canUseSelectedLocationChannel(farAway))

        manager.select(ChannelID.Mesh)
        assertFalse(manager.teleported.value)
        assertFalse(manager.canUseSelectedLocationChannel(farAway))
    }

    @Test
    fun `channels are computed for every level from an allowed fix`() {
        allowLocationAt(0.001, 0.001)
        val manager = start()

        manager.enableLocationChannels()

        assertEquals(
            GeohashChannelLevel.allCases().map {
                GeohashChannel(it, Geohash.encode(0.001, 0.001, it.precision))
            },
            manager.availableChannels.value
        )
        assertFalse(manager.isLoadingLocation.value)
    }

    @Test
    fun `a nearby channel needs a current fix and is derived from live location`() {
        allowLocationAt(0.001, 0.001)
        val manager = start()
        assertFalse("nothing was located yet", manager.selectNearby(farAway))

        manager.enableLocationChannels()
        val nearby = manager.availableChannels.value.first { it.level == GeohashChannelLevel.CITY }

        assertTrue(manager.selectNearby(nearby))
        assertFalse(manager.teleported.value)
        assertTrue(manager.isSelectedChannelLiveDerived(nearby))
        assertNotNull(manager.liveLocationTokenForSelectedChannel(nearby))
    }

    @Test
    fun `turning location off revokes a nearby channel and everything computed`() {
        allowLocationAt(0.001, 0.001)
        val manager = start()
        manager.enableLocationChannels()
        val nearby = manager.availableChannels.value.first { it.level == GeohashChannelLevel.CITY }
        manager.selectNearby(nearby)
        val cleared = mutableListOf<String>()
        LocationChannelManager.addLiveGeohashClearedListener { cleared += it }

        manager.disableLocationServices()

        assertEquals(ChannelID.Mesh, manager.selectedChannel.value)
        assertTrue(manager.availableChannels.value.isEmpty())
        assertTrue(nearby.geohash in cleared)
        assertNull(manager.liveLocationTokenForSelectedChannel(nearby))
        assertFalse(dataManager.isLocationServicesEnabled())
    }

    @Test
    fun `turning location off keeps a manual channel and marks it teleported`() {
        allowLocationAt(0.001, 0.001)
        val manager = start()
        manager.enableLocationChannels()
        manager.selectManual(farAway, teleported = false)
        assertFalse(manager.teleported.value)

        manager.disableLocationServices()

        assertEquals(ChannelID.Location(farAway), manager.selectedChannel.value)
        assertTrue(manager.teleported.value)
        assertTrue(manager.canUseSelectedLocationChannel(farAway))
    }

    @Test
    fun `a persisted nearby channel is dropped once location access is gone`() {
        dataManager.saveLastGeohashChannel(
            """{"mesh":false,"level":"CITY","geohash":"s0000","source":"NEARBY"}"""
        )

        assertEquals(ChannelID.Mesh, start().selectedChannel.value)
        assertEquals("""{"mesh":true}""", dataManager.loadLastGeohashChannel())
    }

    @Test
    fun `a persisted channel without a source is treated as nearby`() {
        allowLocationAt(0.001, 0.001)
        dataManager.saveLastGeohashChannel("""{"mesh":false,"level":"CITY","geohash":"s0000"}""")

        val manager = start()

        val channel = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
        assertEquals(ChannelID.Location(channel), manager.selectedChannel.value)
        assertTrue(manager.isSelectedChannelLiveDerived(channel))
    }

    @Test
    fun `unreadable persisted channels fall back to mesh`() {
        listOf("not json", """{"mesh":false,"level":"NOWHERE","geohash":"s0"}""", "{}").forEach {
            dataManager.saveLastGeohashChannel(it)
            assertEquals(it, ChannelID.Mesh, start().selectedChannel.value)
        }
    }

    @Test
    fun `the persisted form of a manual channel stays readable`() {
        start().selectManual(farAway)

        assertEquals(
            """{"mesh":false,"level":"CITY","geohash":"zzzzz","source":"MANUAL"}""",
            dataManager.loadLastGeohashChannel()
        )
    }

    /** The class is a process singleton; a new instance stands for a new process. */
    private fun start(): LocationChannelManager =
        LocationChannelManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }
            .newInstance(app)
            .also(managers::add)

    private fun allowLocationAt(latitude: Double, longitude: Double) {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        dataManager.saveLocationServicesEnabled(true)
        val locations = app.getSystemService(LocationManager::class.java)
        shadowOf(locations).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowOf(locations).setLastKnownLocation(
            LocationManager.GPS_PROVIDER,
            Location(LocationManager.GPS_PROVIDER).apply {
                this.latitude = latitude
                this.longitude = longitude
                time = System.currentTimeMillis()
                accuracy = 1f
            }
        )
    }
}
