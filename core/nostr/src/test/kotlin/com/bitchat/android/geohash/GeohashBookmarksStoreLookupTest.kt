package com.bitchat.android.geohash

import android.app.Application
import android.content.Context
import android.location.Address
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.identity.scope.IdentityTeardown
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every geohash and place name here is synthetic: the geohashes decode to open sea at the origin. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GeohashBookmarksStoreLookupTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = application.getSharedPreferences("geohash_prefs", Context.MODE_PRIVATE)
    private val teardown = IdentityTeardown()

    private fun address(place: String) = Address(Locale.ROOT).apply {
        locality = place
        adminArea = place
    }

    @Test
    fun `a cancelled lookup asks for no further place`() {
        val lookups = AtomicInteger()
        val never = CompletableDeferred<List<Address>>()
        val suspendingGeocoder = object : GeocoderProvider {
            override suspend fun getFromLocation(
                latitude: Double,
                longitude: Double,
                maxResults: Int,
                liveLocationToken: Long?,
            ): List<Address> {
                lookups.incrementAndGet()
                return never.await()
            }
        }
        val store = GeohashBookmarksStore(application, UnconfinedTestDispatcher(), teardown) { suspendingGeocoder }
        // Two characters: the name is put together from up to five lookups.
        store.add("s0")
        assertEquals(1, lookups.get())

        // Cancels the store's scope, and the lookup with it.
        teardown.runAll()

        assertEquals(1, lookups.get())
        assertEquals(emptyMap<String, String>(), store.bookmarkNames.value)
    }

    @Test
    fun `a resolved name is stored`() {
        val store = GeohashBookmarksStore(application, UnconfinedTestDispatcher(), teardown) {
            object : GeocoderProvider {
                override suspend fun getFromLocation(
                    latitude: Double,
                    longitude: Double,
                    maxResults: Int,
                    liveLocationToken: Long?,
                ): List<Address> = listOf(address("Synthetic Town"))
            }
        }

        store.add("s0000")

        assertEquals(mapOf("s0000" to "Synthetic Town"), store.bookmarkNames.value)
        assertTrue(prefs.getString("locationChannel.bookmarkNames", "")!!.contains("Synthetic Town"))
    }
}
