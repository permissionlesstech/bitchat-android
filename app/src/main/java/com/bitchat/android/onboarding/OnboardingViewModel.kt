package com.bitchat.android.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface OnboardingUiState {
    data object Checking : OnboardingUiState
    data object Welcome : OnboardingUiState
    data class BluetoothCheck(val status: BluetoothStatus, val isLoading: Boolean = false) : OnboardingUiState
    data class LocationCheck(val status: LocationStatus, val isLoading: Boolean = false) : OnboardingUiState
    data class BatteryOptimization(val status: BatteryOptimizationStatus, val isLoading: Boolean = false) : OnboardingUiState
    data class PermissionExplanation(val categories: List<PermissionCategory>) : OnboardingUiState
    data class PermissionRequesting(val categories: List<PermissionCategory>) : OnboardingUiState
    data object BackgroundLocation : OnboardingUiState
    data class Error(val message: String) : OnboardingUiState
}

sealed interface OnboardingAction {
    data object Resumed : OnboardingAction

    /** The welcome was finished, or skipped with no [nickname]. */
    data class WelcomeFinished(val nickname: String?) : OnboardingAction

    data object EnableBluetooth : OnboardingAction
    data object SkipBluetooth : OnboardingAction
    data class BluetoothEnableResult(val enabled: Boolean) : OnboardingAction

    data object EnableLocation : OnboardingAction
    data object LocationSettingsReturned : OnboardingAction

    data object DisableBatteryOptimization : OnboardingAction
    data object SkipBatteryOptimization : OnboardingAction
    data object BatterySettingsReturned : OnboardingAction

    data object ContinuePermissions : OnboardingAction
    data class PermissionsResult(val results: Map<String, Boolean>) : OnboardingAction

    data object ContinueBackgroundLocation : OnboardingAction
    data object SkipBackgroundLocation : OnboardingAction
    data class BackgroundLocationResult(val granted: Boolean) : OnboardingAction

    data object RetryFromError : OnboardingAction
    data object OpenAppSettings : OnboardingAction
    data object AppSettingsReturned : OnboardingAction

    data class SystemRadioChanged(val event: SystemEvent) : OnboardingAction
}

sealed interface OnboardingEffect {
    data object RequestEnableBluetooth : OnboardingEffect
    data object OpenLocationSettings : OnboardingEffect
    data object RequestDisableBatteryOptimization : OnboardingEffect
    data class RequestPermissions(val permissions: List<String>) : OnboardingEffect
    data class RequestBackgroundLocation(val permission: String) : OnboardingEffect
    data object OpenAppSettings : OnboardingEffect
}

/** Saves the name chosen in the welcome, before the mesh starts and announces it. */
fun interface NicknameSaver {
    fun save(nickname: String)
}

/**
 * ViewModel driving the onboarding screens via a single [uiState] stream, [onAction] handler,
 * and one-shot [effects] for Activity result launchers.
 *
 * Actively observes [AppStartupGate.phase] and [AppStartupGate.initError] so an
 * `ONBOARDING -> INITIALIZING -> INIT_FAILED` transition while the Activity is stopped always
 * surfaces the error screen rather than stranding the user on a spinner.
 */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val readiness: ReadinessSource,
    private val bluetoothSkipSession: BluetoothSkipSession,
    private val startupGate: AppStartupGate,
    private val nicknameSaver: NicknameSaver
) : ViewModel() {

    private val _uiState = MutableStateFlow<OnboardingUiState>(OnboardingUiState.Checking)
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<OnboardingEffect>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val effects: SharedFlow<OnboardingEffect> = _effects.asSharedFlow()

    private var awaitingPermissionResult = false

    init {
        viewModelScope.launch {
            combine(startupGate.phase, startupGate.initError) { phase, error ->
                phase to error
            }.collect { (phase, error) ->
                when (phase) {
                    AppPhase.INIT_FAILED -> {
                        awaitingPermissionResult = false
                        _uiState.value = OnboardingUiState.Error(
                            error ?: "Initialization failed. Please try again."
                        )
                    }
                    AppPhase.ONBOARDING -> {
                        if (!awaitingPermissionResult && _uiState.value !is OnboardingUiState.Error) {
                            evaluateReadiness()
                        }
                    }
                    AppPhase.CHECKING, AppPhase.INITIALIZING -> {
                        if (!awaitingPermissionResult) {
                            _uiState.value = OnboardingUiState.Checking
                        }
                    }
                    AppPhase.READY -> Unit
                }
            }
        }

        viewModelScope.launch {
            readiness.observeSystemEvents().collect { event ->
                onAction(OnboardingAction.SystemRadioChanged(event))
            }
        }
    }

    fun onAction(action: OnboardingAction) {
        when (action) {
            OnboardingAction.Resumed -> refreshOnResume()

            is OnboardingAction.WelcomeFinished -> {
                action.nickname?.trim()?.takeIf { it.isNotEmpty() }?.let(nicknameSaver::save)
                readiness.markWelcomeSeen()
                evaluateReadiness()
            }

            OnboardingAction.EnableBluetooth -> {
                val status = readiness.checkBluetoothStatus()
                if (status == BluetoothStatus.NOT_SUPPORTED) {
                    _uiState.value = OnboardingUiState.Error(
                        "Bluetooth is not supported on this device."
                    )
                } else {
                    _uiState.value = OnboardingUiState.BluetoothCheck(status, isLoading = true)
                    _effects.tryEmit(OnboardingEffect.RequestEnableBluetooth)
                }
            }
            OnboardingAction.SkipBluetooth -> {
                bluetoothSkipSession.skip()
                evaluateReadiness()
            }
            is OnboardingAction.BluetoothEnableResult -> {
                val status = readiness.checkBluetoothStatus()
                if (action.enabled || status == BluetoothStatus.ENABLED) {
                    evaluateReadiness()
                } else if (status == BluetoothStatus.NOT_SUPPORTED) {
                    _uiState.value = OnboardingUiState.Error(
                        "Bluetooth is not supported on this device."
                    )
                } else {
                    _uiState.value = OnboardingUiState.BluetoothCheck(status, isLoading = false)
                }
            }

            OnboardingAction.EnableLocation -> {
                val status = readiness.checkLocationStatus()
                if (status == LocationStatus.NOT_AVAILABLE) {
                    _uiState.value = OnboardingUiState.Error(
                        "Location services are not available on this device."
                    )
                } else {
                    _uiState.value = OnboardingUiState.LocationCheck(status, isLoading = true)
                    _effects.tryEmit(OnboardingEffect.OpenLocationSettings)
                }
            }
            OnboardingAction.LocationSettingsReturned -> evaluateReadiness()

            OnboardingAction.DisableBatteryOptimization -> {
                val status = readiness.checkBatteryOptimizationStatus()
                _uiState.value = OnboardingUiState.BatteryOptimization(status, isLoading = true)
                _effects.tryEmit(OnboardingEffect.RequestDisableBatteryOptimization)
            }
            OnboardingAction.BatterySettingsReturned -> evaluateReadiness()
            OnboardingAction.SkipBatteryOptimization -> {
                readiness.skipBatteryOptimization()
                evaluateReadiness()
            }

            OnboardingAction.ContinuePermissions -> requestMissingPermissions()
            is OnboardingAction.PermissionsResult -> handlePermissionsResult()

            OnboardingAction.ContinueBackgroundLocation -> {
                val permission = readiness.getBackgroundLocationPermission()
                if (permission == null) {
                    evaluateReadiness()
                } else {
                    awaitingPermissionResult = true
                    _effects.tryEmit(OnboardingEffect.RequestBackgroundLocation(permission))
                }
            }
            OnboardingAction.SkipBackgroundLocation -> {
                readiness.skipBackgroundLocation()
                evaluateReadiness()
            }
            is OnboardingAction.BackgroundLocationResult -> {
                awaitingPermissionResult = false
                if (!action.granted) {
                    readiness.skipBackgroundLocation()
                }
                evaluateReadiness()
            }

            OnboardingAction.RetryFromError -> {
                awaitingPermissionResult = false
                _uiState.value = OnboardingUiState.Checking
                if (startupGate.phase.value == AppPhase.INIT_FAILED) {
                    startupGate.retry()
                } else {
                    evaluateReadiness()
                }
            }
            OnboardingAction.OpenAppSettings -> {
                _effects.tryEmit(OnboardingEffect.OpenAppSettings)
            }
            OnboardingAction.AppSettingsReturned -> {
                if (_uiState.value is OnboardingUiState.Error ||
                    _uiState.value is OnboardingUiState.PermissionExplanation ||
                    _uiState.value is OnboardingUiState.BackgroundLocation
                ) {
                    evaluateReadiness()
                }
            }

            is OnboardingAction.SystemRadioChanged -> {
                // Never yank the user off an active permission dialog or error screen.
                if (awaitingPermissionResult || _uiState.value is OnboardingUiState.Error) return
                when (val event = action.event) {
                    is SystemEvent.BluetoothChanged -> {
                        if (event.status == BluetoothStatus.ENABLED &&
                            _uiState.value is OnboardingUiState.BluetoothCheck
                        ) {
                            evaluateReadiness()
                        }
                    }
                    is SystemEvent.LocationChanged -> {
                        if (event.status == LocationStatus.ENABLED &&
                            _uiState.value is OnboardingUiState.LocationCheck
                        ) {
                            evaluateReadiness()
                        }
                    }
                }
            }
        }
    }

    /**
     * Picks up permissions and radios the user changed outside the app, so no screen needs a manual
     * "check again" button.
     */
    private fun refreshOnResume() {
        if (awaitingPermissionResult) return
        when (_uiState.value) {
            is OnboardingUiState.BluetoothCheck,
            is OnboardingUiState.LocationCheck,
            is OnboardingUiState.BatteryOptimization,
            is OnboardingUiState.PermissionExplanation,
            OnboardingUiState.BackgroundLocation -> evaluateReadiness()
            is OnboardingUiState.Error -> {
                if (startupGate.phase.value == AppPhase.ONBOARDING && readiness.areRequiredPermissionsGranted()) {
                    evaluateReadiness()
                }
            }
            OnboardingUiState.Checking,
            OnboardingUiState.Welcome,
            is OnboardingUiState.PermissionRequesting -> Unit
        }
    }

    private fun requestMissingPermissions() {
        val missingRequired = readiness.getMissingRequiredPermissions()
        val unrequestedOptional = readiness.getUnrequestedOptionalPermissions()
        val toRequest = (missingRequired + unrequestedOptional).distinct()

        if (toRequest.isEmpty()) {
            readiness.markOnboardingComplete()
            evaluateReadiness()
            return
        }

        readiness.markOptionalPermissionsRequested(unrequestedOptional)
        awaitingPermissionResult = true
        _uiState.value = OnboardingUiState.PermissionRequesting(
            readiness.snapshot(bluetoothSkipSession.isSkipped.value).permissionCategories
        )
        _effects.tryEmit(OnboardingEffect.RequestPermissions(toRequest))
    }

    private fun handlePermissionsResult() {
        awaitingPermissionResult = false
        if (readiness.areRequiredPermissionsGranted()) {
            readiness.markOnboardingComplete()
            evaluateReadiness()
        } else {
            _uiState.value = OnboardingUiState.Error(
                "bitchat needs Bluetooth and Location permissions. Allow them in Settings."
            )
        }
    }

    private fun evaluateReadiness() {
        val step = nextStep(readiness.snapshot(bluetoothSkipSession.isSkipped.value))
        when (step) {
            OnboardingStep.Welcome -> _uiState.value = OnboardingUiState.Welcome
            is OnboardingStep.BluetoothCheck ->
                _uiState.value = OnboardingUiState.BluetoothCheck(step.status, isLoading = false)
            is OnboardingStep.LocationCheck ->
                _uiState.value = OnboardingUiState.LocationCheck(step.status, isLoading = false)
            is OnboardingStep.BatteryOptimizationCheck ->
                _uiState.value = OnboardingUiState.BatteryOptimization(step.status, isLoading = false)
            is OnboardingStep.PermissionExplanation ->
                _uiState.value = OnboardingUiState.PermissionExplanation(step.categories)
            OnboardingStep.BackgroundLocationExplanation ->
                _uiState.value = OnboardingUiState.BackgroundLocation
            OnboardingStep.Ready -> {
                _uiState.value = OnboardingUiState.Checking
                startupGate.onOnboardingReady()
            }
        }
    }
}
