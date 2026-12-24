package com.bitchat.android.onboarding

import com.bitchat.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal class FakeReadinessSource(
    var current: Readiness = Readiness(
        isFirstTimeLaunch = false,
        bleRequired = true,
        bluetooth = BluetoothStatus.ENABLED,
        bluetoothSkipped = false,
        location = LocationStatus.ENABLED,
        locationSkipped = false,
        batteryOptimization = BatteryOptimizationStatus.DISABLED,
        batteryOptimizationSkipped = false,
        requiredPermissionsGranted = true,
        hasUnrequestedOptionalPermissions = false,
        needsBackgroundLocation = false,
        backgroundLocationGranted = true,
        backgroundLocationSkipped = false
    )
) : ReadinessSource {
    val events = MutableSharedFlow<SystemEvent>(extraBufferCapacity = 8)
    var missingRequired: List<String> = emptyList()
    var unrequestedOptional: List<String> = emptyList()
    var backgroundPermission: String? = null
    var optionalMarked = mutableListOf<String>()

    override fun snapshot(skipped: SkippedRadios): Readiness =
        current.copy(bluetoothSkipped = skipped.bluetooth, locationSkipped = skipped.location)

    override fun isFirstTimeLaunch(): Boolean = current.isFirstTimeLaunch
    override fun checkBluetoothStatus(): BluetoothStatus = current.bluetooth
    override fun checkLocationStatus(): LocationStatus = current.location
    override fun checkBatteryOptimizationStatus(): BatteryOptimizationStatus = current.batteryOptimization
    override fun isBleRequired(): Boolean = current.bleRequired
    override fun areRequiredPermissionsGranted(): Boolean = current.requiredPermissionsGranted
    override fun getMissingRequiredPermissions(): List<String> = missingRequired
    override fun getUnrequestedOptionalPermissions(): List<String> = unrequestedOptional
    override fun getBackgroundLocationPermission(): String? = backgroundPermission
    override fun markOptionalPermissionsRequested(permissions: Collection<String>) {
        optionalMarked.addAll(permissions)
        unrequestedOptional = emptyList()
        current = current.copy(hasUnrequestedOptionalPermissions = false)
    }

    override fun markOnboardingComplete() {
        current = current.copy(isFirstTimeLaunch = false)
    }

    override fun skipBatteryOptimization() {
        current = current.copy(batteryOptimizationSkipped = true)
    }

    override fun skipBackgroundLocation() {
        current = current.copy(backgroundLocationSkipped = true)
    }

    override fun observeSystemEvents(): Flow<SystemEvent> = events
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppStartupGateTest {

    @Test
    fun `ready returning user skips onboarding and initializes into READY`() = runTest {
        val readiness = FakeReadinessSource()
        var initCalls = 0
        var fgsCalls = 0
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = RadioSkipSession(),
            scope = this,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = { initCalls++ },
            postInitDelayMs = 0L
        )
        gate.setForegroundServiceRequester { fgsCalls++ }

        gate.startIfNeeded()
        // Calling startIfNeeded again (e.g. after rotation) is idempotent.
        gate.startIfNeeded()
        runCurrent()

        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(1, initCalls)
        assertEquals(1, fgsCalls)
        assertTrue(gate.takeInitCompleted())
        assertFalse(gate.takeInitCompleted())
    }

    @Test
    fun `first launch with every permission granted skips onboarding and completes it`() = runTest {
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(isFirstTimeLaunch = true)
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = RadioSkipSession(),
            scope = this,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )

        gate.startIfNeeded()
        runCurrent()

        assertEquals(AppPhase.READY, gate.phase.value)
        assertFalse(readiness.current.isFirstTimeLaunch)
    }

    @Test
    fun `init fails cleanly when required permissions are revoked and recovers on retry`() = runTest {
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(requiredPermissionsGranted = false)
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = RadioSkipSession(),
            scope = this,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )

        gate.onOnboardingReady()
        runCurrent()

        assertEquals(AppPhase.INIT_FAILED, gate.phase.value)
        assertEquals(R.string.startup_error_permissions_revoked, gate.initError.value)

        readiness.current = readiness.current.copy(requiredPermissionsGranted = true)
        gate.retry()
        runCurrent()

        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(null, gate.initError.value)
    }

    @Test
    fun `disabling bluetooth while ready returns to onboarding unless skipped`() = runTest {
        val readiness = FakeReadinessSource()
        val skipSession = RadioSkipSession()
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = this,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )

        gate.startIfNeeded()
        runCurrent()
        assertEquals(AppPhase.READY, gate.phase.value)

        readiness.current = readiness.current.copy(bluetooth = BluetoothStatus.DISABLED)
        gate.onSystemEvent(SystemEvent.BluetoothChanged(BluetoothStatus.DISABLED))
        assertEquals(AppPhase.ONBOARDING, gate.phase.value)
    }

    @Test
    fun `turning location off while ready keeps the chats open`() = runTest {
        val readiness = FakeReadinessSource()
        var wifiAwareStarts = 0
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = RadioSkipSession(),
            scope = this,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = { wifiAwareStarts++ },
            performInit = {},
            postInitDelayMs = 0L
        )
        gate.startIfNeeded()
        runCurrent()

        readiness.current = readiness.current.copy(location = LocationStatus.DISABLED)
        gate.onSystemEvent(SystemEvent.LocationChanged(LocationStatus.DISABLED))
        gate.onPaused()
        gate.onResumed()
        assertEquals(AppPhase.READY, gate.phase.value)

        val before = wifiAwareStarts
        gate.onSystemEvent(SystemEvent.LocationChanged(LocationStatus.ENABLED))
        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(before + 1, wifiAwareStarts)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `init failure while activity is stopped still transitions OnboardingViewModel to Error`() = runTest(dispatcher) {
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(bluetooth = BluetoothStatus.DISABLED)
        val skipSession = RadioSkipSession()
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = backgroundScope,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = { error("simulated init boom") },
            postInitDelayMs = 0L
        )
        gate.startIfNeeded()
        runCurrent()
        assertEquals(AppPhase.ONBOARDING, gate.phase.value)

        val vm = OnboardingViewModel(readiness, skipSession, gate)
        runCurrent()
        assertTrue(vm.uiState.value is OnboardingUiState.BluetoothCheck)

        // Enable bluetooth -> ONBOARDING advances to INITIALIZING -> throws -> INIT_FAILED.
        readiness.current = readiness.current.copy(bluetooth = BluetoothStatus.ENABLED)
        vm.onAction(OnboardingAction.Resumed)
        advanceUntilIdle()

        assertEquals(AppPhase.INIT_FAILED, gate.phase.value)
        val state = vm.uiState.value
        assertTrue("Expected Error state, got $state", state is OnboardingUiState.Error)
        assertEquals(R.string.startup_error_failed, (state as OnboardingUiState.Error).message)
    }

    @Test
    fun `radio broadcasts are suppressed while permission request dialog is open`() = runTest(dispatcher) {
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(
            isFirstTimeLaunch = true,
            requiredPermissionsGranted = false
        )
        readiness.missingRequired = listOf("android.permission.BLUETOOTH_SCAN")
        val skipSession = RadioSkipSession()
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = backgroundScope,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )
        gate.startIfNeeded()
        val vm = OnboardingViewModel(readiness, skipSession, gate)
        runCurrent()

        vm.onAction(OnboardingAction.ContinuePermissions)
        runCurrent()
        assertTrue(vm.uiState.value is OnboardingUiState.PermissionRequesting)

        // Radio event arriving mid-dialog must not clobber PermissionRequesting.
        readiness.events.tryEmit(SystemEvent.BluetoothChanged(BluetoothStatus.ENABLED))
        runCurrent()
        assertTrue(vm.uiState.value is OnboardingUiState.PermissionRequesting)
    }

    @Test
    fun `permissions changed outside the app are picked up on resume`() = runTest(dispatcher) {
        val missing = PermissionCategory(PermissionType.NEARBY_DEVICES, emptyList(), isGranted = false)
        val granted = missing.copy(isGranted = true)
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(
            isFirstTimeLaunch = true,
            requiredPermissionsGranted = false,
            permissionCategories = listOf(missing)
        )
        readiness.missingRequired = listOf("android.permission.BLUETOOTH_SCAN")
        val skipSession = RadioSkipSession()
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = backgroundScope,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )
        gate.startIfNeeded()
        val vm = OnboardingViewModel(readiness, skipSession, gate)
        runCurrent()
        assertEquals(OnboardingUiState.PermissionExplanation(listOf(missing)), vm.uiState.value)

        readiness.current = readiness.current.copy(permissionCategories = listOf(granted))
        vm.onAction(OnboardingAction.Resumed)
        assertEquals(OnboardingUiState.PermissionExplanation(listOf(granted)), vm.uiState.value)

        // Denied in the dialog, so onboarding stops on the error until settings change.
        vm.onAction(OnboardingAction.ContinuePermissions)
        vm.onAction(OnboardingAction.PermissionsResult(emptyMap()))
        vm.onAction(OnboardingAction.Resumed)
        assertTrue(vm.uiState.value is OnboardingUiState.Error)

        readiness.current = readiness.current.copy(requiredPermissionsGranted = true)
        vm.onAction(OnboardingAction.Resumed)
        runCurrent()
        assertEquals(AppPhase.READY, gate.phase.value)
    }

    @Test
    fun `AppStartupGate does not attach foreground delegate while paused during initialization`() = runTest(dispatcher) {
        val readiness = FakeReadinessSource()
        val skipSession = RadioSkipSession()
        var attachedCount = 0
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = backgroundScope,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 300L,
            attachForegroundDelegate = { attachedCount++ }
        )

        gate.onPaused()
        gate.startIfNeeded()
        testScheduler.advanceTimeBy(400L)
        runCurrent()

        assertEquals(AppPhase.READY, gate.phase.value)
        assertEquals(
            "Foreground mesh delegate must not attach while activity is backgrounded",
            0,
            attachedCount
        )
    }

    @Test
    fun `starting with location off asks once and goes on after Skip`() = runTest(dispatcher) {
        val readiness = FakeReadinessSource()
        readiness.current = readiness.current.copy(location = LocationStatus.DISABLED)
        val skipSession = RadioSkipSession()
        val gate = AppStartupGate(
            readiness = readiness,
            radioSkipSession = skipSession,
            scope = backgroundScope,
            syncLocationPermissions = {},
            startWifiAwareIfPossible = {},
            performInit = {},
            postInitDelayMs = 0L
        )
        gate.startIfNeeded()
        val vm = OnboardingViewModel(readiness, skipSession, gate)
        runCurrent()
        assertEquals(OnboardingUiState.LocationCheck(LocationStatus.DISABLED), vm.uiState.value)

        vm.onAction(OnboardingAction.SkipLocation)
        runCurrent()
        assertEquals(AppPhase.READY, gate.phase.value)
    }
}
