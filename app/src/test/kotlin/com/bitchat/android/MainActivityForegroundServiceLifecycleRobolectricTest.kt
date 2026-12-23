package com.bitchat.android

import android.Manifest
import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.bitchat.android.service.ForegroundServiceStartRetry
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.MeshServicePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 34], application = Application::class)
class MainActivityForegroundServiceLifecycleRobolectricTest {

    @Test
    fun `pending foreground request runs on initial start and subsequent restart`() {
        val app = RuntimeEnvironment.getApplication()
        MeshServicePreferences.init(app)
        MeshServicePreferences.setBackgroundEnabled(true)
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )

        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = registry
        }
        registry = LifecycleRegistry(owner)
        val retry = ForegroundServiceStartRetry(registry) {
            MeshForegroundService.start(app)
        }
        registry.addObserver(retry)

        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        assertEquals(Lifecycle.State.CREATED, registry.currentState)
        retry.requestStart()
        assertTrue(retry.isPending)

        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(Lifecycle.State.STARTED, registry.currentState)
        assertFalse("A real lifecycle start must consume the pending retry", retry.isPending)
        assertEquals(MeshForegroundService.ACTION_START, shadowOf(app).nextStartedService?.action)

        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(Lifecycle.State.CREATED, registry.currentState)
        retry.requestStart()
        assertTrue(retry.isPending)

        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(Lifecycle.State.STARTED, registry.currentState)
        assertFalse("A later lifecycle start must also retry", retry.isPending)
        assertEquals(MeshForegroundService.ACTION_START, shadowOf(app).nextStartedService?.action)

        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}
