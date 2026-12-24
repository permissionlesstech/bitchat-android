package com.bitchat.android.onboarding

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.animation.EnterExitState
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * Composable host for the onboarding flow. Connects [OnboardingViewModel] effects to Android
 * Activity result launchers and renders the current [OnboardingUiState].
 */
@SuppressLint("BatteryLife")
@Composable
fun OnboardingRouteContent(
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onAction(OnboardingAction.BluetoothEnableResult(result.resultCode == Activity.RESULT_OK))
    }

    val locationSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onAction(OnboardingAction.LocationSettingsReturned)
    }

    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onAction(OnboardingAction.BatterySettingsReturned)
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.onAction(OnboardingAction.PermissionsResult(results))
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAction(OnboardingAction.BackgroundLocationResult(granted))
    }

    val appSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onAction(OnboardingAction.AppSettingsReturned)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                OnboardingEffect.RequestEnableBluetooth -> {
                    runCatching {
                        bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    }.onFailure {
                        viewModel.onAction(OnboardingAction.BluetoothEnableResult(false))
                    }
                }
                OnboardingEffect.OpenLocationSettings -> {
                    runCatching {
                        locationSettingsLauncher.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }.onFailure {
                        viewModel.onAction(OnboardingAction.LocationSettingsReturned)
                    }
                }
                OnboardingEffect.RequestDisableBatteryOptimization -> {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                    } else {
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    }
                    runCatching {
                        batteryLauncher.launch(intent)
                    }.onFailure {
                        runCatching {
                            batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }.onFailure {
                            viewModel.onAction(OnboardingAction.BatterySettingsReturned)
                        }
                    }
                }
                is OnboardingEffect.RequestPermissions -> {
                    permissionsLauncher.launch(effect.permissions.toTypedArray())
                }
                is OnboardingEffect.RequestBackgroundLocation -> {
                    backgroundLocationLauncher.launch(effect.permission)
                }
                OnboardingEffect.OpenAppSettings -> {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    runCatching { appSettingsLauncher.launch(intent) }
                }
            }
        }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onAction(OnboardingAction.Resumed)
        onPauseOrDispose {}
    }

    BitchatScreenContainer(modifier = modifier) {
        // Steps settle into one another instead of cutting; within a step the content updates in
        // place, so a loading button or a freshly granted permission does not fade the screen.
        AnimatedContent(
            targetState = uiState,
            transitionSpec = {
                fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) togetherWith
                    fadeOut(tween(BitchatMotion.EMPHASIZED_MS))
            },
            contentKey = { it.stepKey },
            label = "onboardingStep"
        ) { state ->
            // A step that is fading out has been answered. Another tap on it would bring it back.
            val isLeaving = transition.targetState == EnterExitState.PostExit
            val contentModifier = Modifier.fillMaxSize().ignoreTouches(isLeaving)
            when (state) {
                OnboardingUiState.Checking -> {
                    InitializingScreen(modifier = contentModifier)
                }
                is OnboardingUiState.BluetoothCheck -> {
                    BluetoothCheckScreen(
                        modifier = contentModifier,
                        status = state.status,
                        onEnableBluetooth = { viewModel.onAction(OnboardingAction.EnableBluetooth) },
                        onSkip = { viewModel.onAction(OnboardingAction.SkipBluetooth) },
                        isLoading = state.isLoading
                    )
                }
                is OnboardingUiState.LocationCheck -> {
                    LocationCheckScreen(
                        modifier = contentModifier,
                        status = state.status,
                        onEnableLocation = { viewModel.onAction(OnboardingAction.EnableLocation) },
                        onSkip = { viewModel.onAction(OnboardingAction.SkipLocation) },
                        isLoading = state.isLoading
                    )
                }
                is OnboardingUiState.BatteryOptimization -> {
                    BatteryOptimizationScreen(
                        modifier = contentModifier,
                        status = state.status,
                        onDisableBatteryOptimization = {
                            viewModel.onAction(OnboardingAction.DisableBatteryOptimization)
                        },
                        onSkip = { viewModel.onAction(OnboardingAction.SkipBatteryOptimization) },
                        isLoading = state.isLoading
                    )
                }
                is OnboardingUiState.PermissionExplanation -> {
                    PermissionExplanationScreen(
                        modifier = contentModifier,
                        permissionCategories = state.categories,
                        onContinue = { viewModel.onAction(OnboardingAction.ContinuePermissions) }
                    )
                }
                is OnboardingUiState.PermissionRequesting -> {
                    PermissionExplanationScreen(
                        modifier = contentModifier,
                        permissionCategories = state.categories,
                        onContinue = {},
                        isRequesting = true
                    )
                }
                OnboardingUiState.BackgroundLocation -> {
                    BackgroundLocationPermissionScreen(
                        modifier = contentModifier,
                        onContinue = { viewModel.onAction(OnboardingAction.ContinueBackgroundLocation) },
                        onSkip = { viewModel.onAction(OnboardingAction.SkipBackgroundLocation) }
                    )
                }
                is OnboardingUiState.Error -> {
                    InitializationErrorScreen(
                        modifier = contentModifier,
                        errorMessage = stringResource(state.message),
                        onRetry = { viewModel.onAction(OnboardingAction.RetryFromError) },
                        onOpenSettings = { viewModel.onAction(OnboardingAction.OpenAppSettings) }
                    )
                }
            }
        }
    }
}

/** Takes every touch away from the content while [ignores] is true. */
internal fun Modifier.ignoreTouches(ignores: Boolean): Modifier = if (!ignores) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

/** Asking for permissions is still the screen that explains them. */
private val OnboardingUiState.stepKey: Any
    get() = if (this is OnboardingUiState.PermissionRequesting) {
        OnboardingUiState.PermissionExplanation::class
    } else {
        this::class
    }
