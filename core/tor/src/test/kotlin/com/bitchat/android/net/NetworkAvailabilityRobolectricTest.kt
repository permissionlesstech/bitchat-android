package com.bitchat.android.net

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NetworkAvailabilityRobolectricTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val connectivityManager =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val connectivity = shadowOf(connectivityManager)
    private val internet = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    @Test
    fun `follows the default network and stops watching afterwards`() = runTest {
        connectivity.setNetworkCapabilities(connectivityManager.activeNetwork, internet)
        val seen = mutableListOf<Boolean>()
        val watching = launch(UnconfinedTestDispatcher(testScheduler)) {
            networkAvailability(application).toList(seen)
        }
        val network = ShadowNetwork.newInstance(7)
        callbacks().forEach { it.onLost(network) }
        callbacks().forEach { it.onCapabilitiesChanged(network, internet) }
        assertEquals(listOf(true, false, true), seen)

        watching.cancel()
        testScheduler.runCurrent()
        assertTrue(callbacks().isEmpty())
    }

    @Test
    fun `reports no network when the app starts without one`() = runTest {
        connectivity.setActiveNetworkInfo(null)
        val seen = mutableListOf<Boolean>()
        val watching = launch(UnconfinedTestDispatcher(testScheduler)) {
            networkAvailability(application).toList(seen)
        }
        assertEquals(listOf(false), seen)
        watching.cancel()
    }

    private fun callbacks(): List<ConnectivityManager.NetworkCallback> =
        connectivity.networkCallbacks.toList()
}
