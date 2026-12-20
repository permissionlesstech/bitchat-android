package com.bitchat.android

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.ViewModelProvider
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.onboarding.BluetoothStatus
import com.bitchat.android.onboarding.BluetoothStatusManager
import com.bitchat.android.onboarding.LocationStatus
import com.bitchat.android.onboarding.LocationStatusManager
import com.bitchat.android.onboarding.OnboardingState
import com.bitchat.android.onboarding.PermissionManager
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.MeshServicePreferences
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.debug.DebugPreferenceManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MainActivityLocalMeshLifecycleRobolectricTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        MeshServicePreferences.init(app)
        MeshServicePreferences.setBackgroundEnabled(true)
        MeshServicePreferences.setLocalMeshEnabled(true)
        DebugPreferenceManager.init(app)
        DebugPreferenceManager.setBleEnabled(true)
        DebugPreferenceManager.setWifiAwareEnabled(false)
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
    }

    @After
    fun tearDown() {
        MeshServicePreferences.setLocalMeshEnabled(true)
        MeshServicePreferences.setBackgroundEnabled(true)
        DebugPreferenceManager.setBleEnabled(true)
        DebugPreferenceManager.setWifiAwareEnabled(false)
    }

    @Test
    fun `onResume does not restart local transports when already active`() {
        withActivity { activity, viewModel, unified, _ ->
            viewModel.updateOnboardingState(OnboardingState.COMPLETE)
            viewModel.setLocalTransportsActive(true)
            shadowOf(app).clearStartedServices()

            activity.invokeOnResume()
            activity.invokeOnResume()

            verify(unified, never()).startServices()
            assertNull(shadowOf(app).nextStartedService)
            assertTrue(viewModel.isLocalTransportsActive.value)
        }
    }

    @Test
    fun `onResume starts local transports once when transitioning from paused to enabled`() {
        withActivity { activity, viewModel, unified, _ ->
            viewModel.updateOnboardingState(OnboardingState.COMPLETE)
            viewModel.setLocalTransportsActive(false)
            shadowOf(app).clearStartedServices()

            activity.invokeOnResume()

            verify(unified, times(1)).startServices()
            assertEquals(MeshForegroundService.ACTION_START, shadowOf(app).nextStartedService?.action)
            assertTrue(viewModel.isLocalTransportsActive.value)

            // Subsequent foreground resumes must not restart local transports.
            activity.invokeOnResume()

            verify(unified, times(1)).startServices()
            assertNull(shadowOf(app).nextStartedService)
        }
    }

    @Test
    fun `disabling local mesh preference pauses active transports and re-enabling starts them`() {
        withActivity { activity, viewModel, unified, mesh ->
            viewModel.updateOnboardingState(OnboardingState.COMPLETE)
            viewModel.setLocalTransportsActive(true)
            shadowOf(app).clearStartedServices()

            val handleToggle = MainActivity::class.java.getDeclaredMethod(
                "handleLocalMeshPreferenceChanged",
                Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }

            MeshServicePreferences.setLocalMeshEnabled(false)
            handleToggle.invoke(activity, false)

            assertFalse(viewModel.isLocalTransportsActive.value)
            verify(mesh).setBleTransportEnabled(false)
            assertTrue(DebugPreferenceManager.getBleEnabled())

            MeshServicePreferences.setLocalMeshEnabled(true)
            handleToggle.invoke(activity, true)

            assertTrue(viewModel.isLocalTransportsActive.value)
            verify(unified, times(1)).startServices()
            assertEquals(MeshForegroundService.ACTION_START, shadowOf(app).nextStartedService?.action)
        }
    }

    @Test
    fun `enabling local mesh without required permissions routes to permission explanation`() {
        withActivity(requiredPermissionsGranted = false) { activity, viewModel, unified, _ ->
            viewModel.updateOnboardingState(OnboardingState.COMPLETE)
            viewModel.setLocalTransportsActive(false)

            val handleToggle = MainActivity::class.java.getDeclaredMethod(
                "handleLocalMeshPreferenceChanged",
                Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }

            MeshServicePreferences.setLocalMeshEnabled(true)
            handleToggle.invoke(activity, true)

            assertEquals(OnboardingState.PERMISSION_EXPLANATION, viewModel.onboardingState.value)
            assertFalse(viewModel.isLocalTransportsActive.value)
            verify(unified, never()).startServices()
        }
    }

    private fun withActivity(
        requiredPermissionsGranted: Boolean = true,
        bluetoothStatus: BluetoothStatus = BluetoothStatus.ENABLED,
        locationStatus: LocationStatus = LocationStatus.ENABLED,
        block: (MainActivity, MainViewModel, MeshService, BluetoothMeshService) -> Unit
    ) {
        val locationChannelManagerField = LocationChannelManager::class.java
            .getDeclaredField("INSTANCE")
            .apply { isAccessible = true }
        val previousLocationChannelManager = locationChannelManagerField.get(null)
        locationChannelManagerField.set(null, mock<LocationChannelManager>())
        try {
            mockStatic(AppCompatDelegate::class.java).use { delegates ->
                val delegate = mock<AppCompatDelegate>()
                whenever(delegate.attachBaseContext2(any())).thenAnswer { it.getArgument<Context>(0) }
                delegates.`when`<AppCompatDelegate> {
                    AppCompatDelegate.create(any<Activity>(), any())
                }.thenReturn(delegate)

                val intent = Intent(app, MainActivity::class.java).putExtra("ACTION_QUIT_APP", true)
                val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create()
                val activity = controller.get()
                Activity::class.java.getDeclaredField("mFinished").apply {
                    isAccessible = true
                    setBoolean(activity, false)
                }
                val viewModel = ViewModelProvider(activity)[MainViewModel::class.java]
                val permissionManager = mock<PermissionManager> {
                    on { areRequiredPermissionsGranted() } doReturn requiredPermissionsGranted
                }
                val bluetoothManager = mock<BluetoothStatusManager> {
                    on { checkBluetoothStatus() } doReturn bluetoothStatus
                }
                val locationManager = mock<LocationStatusManager> {
                    on { checkLocationStatus() } doReturn locationStatus
                }
                val mesh = mock<BluetoothMeshService>()
                val unified = mock<MeshService>()
                val chatViewModel = mock<ChatViewModel>()

                activity.setField("permissionManager", permissionManager)
                activity.setField("bluetoothStatusManager", bluetoothManager)
                activity.setField("locationStatusManager", locationManager)
                activity.setField("meshService", mesh)
                activity.setField("unifiedMeshService", unified)
                activity.setField("chatViewModel\$delegate", lazyOf(chatViewModel))

                controller.start()
                try {
                    block(activity, viewModel, unified, mesh)
                } finally {
                    controller.stop().destroy()
                }
            }
        } finally {
            locationChannelManagerField.set(null, previousLocationChannelManager)
        }
    }

    private fun MainActivity.invokeOnResume() {
        MainActivity::class.java.getDeclaredMethod("onResume").apply {
            isAccessible = true
        }.invoke(this)
    }

    private fun Any.setField(name: String, value: Any) {
        MainActivity::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(this@setField, value)
        }
    }
}
