package com.bitchat.android.onboarding

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PermissionRequesterTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var now = 0L
    private var asked = 0

    private fun requester(permissions: List<String> = LocationPermission, anyOf: Boolean = true) =
        PermissionRequester(activity, permissions, anyOf) { now }.apply { launch = { asked++ } }

    private fun setRationale(shown: Boolean) = LocationPermission.forEach {
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(it, shown)
    }

    /** Android's dialog comes up, and the user takes their time. */
    private fun PermissionRequester.requestAndAnswer(rationaleAfter: Boolean): Boolean {
        request()
        now += 5_000
        setRationale(rationaleAfter)
        return onResult()
    }

    /** Android refuses without showing anything. */
    private fun PermissionRequester.requestAndHearNothing(tookMs: Long = 100): Boolean {
        request()
        now += tookMs
        return onResult()
    }

    private fun openedSettings(): String? = shadowOf(activity).nextStartedActivity?.action

    @Test
    fun `approximate location is enough to go on, and can still be made precise`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertTrue(requester().isGranted)
        assertFalse(requester(PreciseLocationPermission, anyOf = false).isGranted)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertTrue(requester(PreciseLocationPermission, anyOf = false).isGranted)
    }

    @Test
    fun `a refused extra permission neither blocks nor sends to settings when the required ones are granted`() {
        val nearby = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        val requester = PermissionRequester(
            activity, nearby, required = listOf(Manifest.permission.BLUETOOTH_SCAN)
        ) { now }.apply { launch = { asked++ } }
        assertTrue(requester.isGranted)

        // Answered fast, as if Android had shown nothing for the extra one.
        assertTrue(requester.requestAndHearNothing())
        assertFalse(requester.isBlocked)
        assertNull(openedSettings())
    }

    @Test
    fun `requests for overlapping permissions remember their blocks apart`() {
        val wifiAwareLike = PermissionRequester(activity, LocationPermission, anyOf = false) { now }
            .apply { launch = { asked++ } }
        assertFalse(wifiAwareLike.requestAndHearNothing())
        assertTrue(wifiAwareLike.isBlocked)

        assertFalse(requester().isBlocked)
    }

    @Test
    fun `a second no is final, and is remembered until the permission is granted`() {
        val requester = requester()
        assertTrue(requester.requestAndAnswer(rationaleAfter = true))
        assertTrue(requester.wasDenied)
        assertFalse(requester.isBlocked)
        assertTrue(requester.requestAndAnswer(rationaleAfter = false))
        assertTrue(requester.isBlocked)
        // They have just said no: settings wait for the next tap.
        assertNull(openedSettings())

        assertTrue(requester().isBlocked)
        // Refusing location says nothing about upgrading it later.
        assertFalse(requester(PreciseLocationPermission, anyOf = false).isBlocked)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(requester().isBlocked)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(requester().isBlocked)
    }

    @Test
    fun `when Android shows nothing the same tap opens settings`() {
        val requester = requester()
        // Refused in an earlier version, or in settings: nothing we know of.
        assertFalse(requester.isBlocked)
        assertFalse(requester.requestAndHearNothing())
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, openedSettings())
        assertTrue(requester.isBlocked)

        assertFalse(requester.requestAndHearNothing())
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, openedSettings())
    }

    @Test
    fun `closing the dialog without an answer is not a final no`() {
        val requester = requester()
        assertTrue(requester.requestAndAnswer(rationaleAfter = false))
        assertFalse(requester.isBlocked)
        assertNull(openedSettings())
    }

    @Test
    fun `a slow device reaches settings with the second tap`() {
        val requester = requester()
        requester.requestAndHearNothing(tookMs = 3_000)
        assertNull(openedSettings())
        requester.requestAndHearNothing(tookMs = 3_000)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, openedSettings())
    }

    @Test
    fun `android is asked again once settings let it show the dialog`() {
        val requester = requester()
        requester.requestAndHearNothing()
        openedSettings()

        // "Ask every time" was picked in settings, which nothing tells the app.
        requester.onResume()
        requester.requestAndAnswer(rationaleAfter = true)
        assertEquals(2, asked)
        assertNull(openedSettings())
        assertFalse(requester.isBlocked)
    }

    @Test
    fun `tapping twice asks once`() {
        val requester = requester()
        requester.request()
        requester.request()
        assertEquals(1, asked)

        // A request Android dropped is no answer either.
        assertTrue(requester.onResult(answered = false))
        assertFalse(requester.isBlocked)
        assertNull(openedSettings())
        requester.request()
        assertEquals(2, asked)
    }

    @Test
    fun `notifications have a settings screen of their own`() {
        requester(NotificationPermission, anyOf = false).requestAndHearNothing()
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, openedSettings())
    }

    @Test
    @Config(sdk = [32])
    fun `before Android 13 notifications go straight to settings`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        val requester = requester(NotificationPermission, anyOf = false)
        assertTrue(requester.isBlocked)
        requester.request()
        assertEquals(0, asked)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, openedSettings())
    }
}
