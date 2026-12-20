package com.bitchat.android.onboarding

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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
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

    // Onboarding steps settle into one another instead of cutting. Keyed by step, so a loading
    // flag changing within one step updates in place rather than fading.
    AnimatedContent(
        targetState = uiState,
        transitionSpec = {
            fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) togetherWith
                fadeOut(tween(BitchatMotion.EMPHASIZED_MS))
        },
        contentKey = { it::class },
        label = "onboardingStep"
    ) { state ->
        when (state) {
            OnboardingUiState.Checking,
            OnboardingUiState.PermissionRequesting -> {
                InitializingScreen(modifier = modifier)
            }
            is OnboardingUiState.BluetoothCheck -> {
                BluetoothCheckScreen(
                    modifier = modifier,
                    status = state.status,
                    onEnableBluetooth = { viewModel.onAction(OnboardingAction.EnableBluetooth) },
                    onRetry = { viewModel.onAction(OnboardingAction.RetryBluetooth) },
                    onSkip = { viewModel.onAction(OnboardingAction.SkipBluetooth) },
                    isLoading = state.isLoading
                )
            }
            is OnboardingUiState.LocationCheck -> {
                LocationCheckScreen(
                    modifier = modifier,
                    status = state.status,
                    onEnableLocation = { viewModel.onAction(OnboardingAction.EnableLocation) },
                    onRetry = { viewModel.onAction(OnboardingAction.RetryLocation) },
                    isLoading = state.isLoading
                )
            }
            is OnboardingUiState.BatteryOptimization -> {
                BatteryOptimizationScreen(
                    modifier = modifier,
                    status = state.status,
                    onDisableBatteryOptimization = {
                        viewModel.onAction(OnboardingAction.DisableBatteryOptimization)
                    },
                    onRetry = { viewModel.onAction(OnboardingAction.RetryBatteryOptimization) },
                    onSkip = { viewModel.onAction(OnboardingAction.SkipBatteryOptimization) },
                    isLoading = state.isLoading
                )
            }
            is OnboardingUiState.PermissionExplanation -> {
                PermissionExplanationScreen(
                    modifier = modifier,
                    permissionCategories = state.categories,
                    onContinue = { viewModel.onAction(OnboardingAction.ContinuePermissions) }
                )
            }
            OnboardingUiState.BackgroundLocation -> {
                BackgroundLocationPermissionScreen(
                    modifier = modifier,
                    onContinue = { viewModel.onAction(OnboardingAction.ContinueBackgroundLocation) },
                    onRetry = { viewModel.onAction(OnboardingAction.RetryBackgroundLocation) },
                    onSkip = { viewModel.onAction(OnboardingAction.SkipBackgroundLocation) }
                )
            }
            is OnboardingUiState.Error -> {
                InitializationErrorScreen(
                    modifier = modifier,
                    errorMessage = state.message,
                    onRetry = { viewModel.onAction(OnboardingAction.RetryFromError) },
                    onOpenSettings = { viewModel.onAction(OnboardingAction.OpenAppSettings) }
                )
            }
        }
    }
}
