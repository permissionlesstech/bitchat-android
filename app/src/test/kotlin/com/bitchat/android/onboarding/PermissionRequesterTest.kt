package com.bitchat.android.onboarding

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PermissionRequesterTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun location() = PermissionRequester(app, LocationPermission, anyOf = true)
    private fun preciseLocation() = PermissionRequester(app, PreciseLocationPermission)

    @Test
    fun `approximate location is enough to go on, and can still be made precise`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertTrue(location().isGranted)
        assertFalse(preciseLocation().isGranted)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertTrue(preciseLocation().isGranted)
    }

    @Test
    fun `a final no is remembered until the permission is granted`() {
        location().onResult()
        assertTrue(location().isBlocked)
        // Refusing location says nothing about upgrading it later.
        assertFalse(preciseLocation().isBlocked)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(location().isBlocked)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(location().isBlocked)
    }
}
