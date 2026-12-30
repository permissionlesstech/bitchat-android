package com.bitchat.android.onboarding

import com.bitchat.android.R
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.rootRouteFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeReadinessSource(
    var nearby: NearbyStatus = NearbyStatus.READY,
    var notificationsMissing: Boolean = true,
    var batteryOptimized: Boolean = true,
    var backgroundPossible: Boolean = true
) : ReadinessSource {
    override fun nearbyStatus() = nearby
    override fun needsNotificationPermission() = notificationsMissing
    override fun areNotificationsOff() = notificationsMissing
    override fun isBatteryOptimized() = batteryOptimized
    override fun canRunInBackground() = backgroundPossible
    override fun radioChanges(): Flow<Unit> = MutableSharedFlow()
}

/** Records what the gate asks of the mesh. */
internal class FakeMesh {
    val calls = mutableListOf<String>()
}

internal fun testGate(
    readiness: ReadinessSource,
    scope: CoroutineScope,
    mesh: FakeMesh = FakeMesh(),
    postInitDelayMs: Long = 0L,
    attachForegroundDelegate: () -> Unit = {},
    performInit: suspend () -> Unit = { mesh.calls += "init" }
) = AppStartupGate(
    readiness = readiness,
    scope = scope,
    syncLocationPermissions = {},
    startWifiAwareIfPossible = {},
    performInit = performInit,
    startMesh = { mesh.calls += "start" },
    postInitDelayMs = postInitDelayMs,
    attachForegroundDelegate = attachForegroundDelegate
).apply { setForegroundServiceRequester { mesh.calls += "service" } }

@OptIn(ExperimentalCoroutinesApi::class)
class AppStartupGateTest {

    @Test
    fun `a fresh install opens straight into chat with nothing granted`() = runTest {
        val gate = testGate(FakeReadinessSource(nearby = NearbyStatus.NEEDS_PERMISSION), this)
        assertEquals(ChatRoute, rootRouteFor(gate.phase.value))

        gate.startIfNeeded()
        runCurrent()

        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(ChatRoute, rootRouteFor(gate.phase.value))
        assertEquals(NearbyStatus.NEEDS_PERMISSION, gate.nearby.value)
    }

    @Test
    fun `startup runs once across activity recreation`() = runTest {
        val mesh = FakeMesh()
        val gate = testGate(FakeReadinessSource(), this, mesh)

        gate.startIfNeeded()
        gate.startIfNeeded()
        runCurrent()

        assertEquals(listOf("init", "service"), mesh.calls)
    }

    @Test
    fun `granting the permission mid-session brings the mesh and its service up`() = runTest {
        val mesh = FakeMesh()
        val readiness = FakeReadinessSource(nearby = NearbyStatus.NEEDS_PERMISSION)
        val gate = testGate(readiness, this, mesh)
        gate.startIfNeeded()
        runCurrent()
        mesh.calls.clear()

        readiness.nearby = NearbyStatus.READY
        gate.refreshNearby()
        gate.refreshNearby()

        assertEquals(NearbyStatus.READY, gate.nearby.value)
        assertEquals(listOf("start", "service"), mesh.calls)
    }

    @Test
    fun `turning bluetooth off keeps the user in chat and turning it on restarts the mesh`() = runTest {
        val mesh = FakeMesh()
        val readiness = FakeReadinessSource()
        val gate = testGate(readiness, this, mesh)
        gate.startIfNeeded()
        runCurrent()
        mesh.calls.clear()

        readiness.nearby = NearbyStatus.BLUETOOTH_OFF
        gate.onRadiosChanged()
        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(NearbyStatus.BLUETOOTH_OFF, gate.nearby.value)

        // The mesh follows the radio itself, so turning it off must not stop what it was asked for.
        assertTrue(mesh.calls.isEmpty())

        readiness.nearby = NearbyStatus.READY
        gate.onRadiosChanged()
        assertEquals(listOf("start", "service"), mesh.calls)
    }

    @Test
    fun `a grant that lands during initialization still starts the mesh`() = runTest {
        val mesh = FakeMesh()
        val readiness = FakeReadinessSource(nearby = NearbyStatus.NEEDS_PERMISSION)
        val gate = testGate(readiness, backgroundScope, mesh, postInitDelayMs = 300L)
        gate.startIfNeeded()
        runCurrent()
        mesh.calls.clear()

        readiness.nearby = NearbyStatus.READY
        gate.refreshNearby()
        assertTrue(mesh.calls.isEmpty())

        advanceTimeBy(301L)
        assertEquals(listOf("start", "service"), mesh.calls)
    }

    @Test
    fun `only a failed start leaves chat, and retry recovers`() = runTest {
        var fail = true
        val gate = testGate(FakeReadinessSource(), this, performInit = { if (fail) error("simulated init boom") })
        gate.startIfNeeded()
        runCurrent()
        assertEquals(AppPhase.INIT_FAILED, gate.phase.value)
        assertEquals(R.string.startup_error_failed, gate.initError.value)

        fail = false
        gate.retry()
        // The error screen stays up while the retry runs, rather than flashing chat.
        assertEquals(AppPhase.INIT_FAILED, gate.phase.value)
        assertTrue(gate.retrying.value)
        runCurrent()
        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(null, gate.initError.value)
        assertEquals(false, gate.retrying.value)
    }

    @Test
    fun `a failed retry stays on the error screen with the new error`() = runTest {
        var attempt = 0
        val gate = testGate(FakeReadinessSource(), this, performInit = { error("boom ${++attempt}") })
        gate.startIfNeeded()
        runCurrent()

        gate.retry()
        runCurrent()
        assertEquals(AppPhase.INIT_FAILED, gate.phase.value)
        assertEquals(false, gate.retrying.value)
        assertEquals(R.string.startup_error_failed, gate.initError.value)
    }

    @Test
    fun `foreground delegate is not attached while paused during initialization`() = runTest {
        var attached = 0
        val gate = testGate(
            FakeReadinessSource(), backgroundScope,
            postInitDelayMs = 300L, attachForegroundDelegate = { attached++ }
        )
        gate.onPaused()
        gate.startIfNeeded()
        advanceTimeBy(400L)

        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(0, attached)
    }
}
