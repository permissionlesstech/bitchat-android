package com.bitchat.watch.ui.setup

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.AlertDialogContent
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.watch.MainActivity
import com.bitchat.watch.ui.FormEdgeButton
import com.bitchat.watch.ui.WearFormScreen
import com.bitchat.watch.ui.formHeader
import com.bitchat.android.ui.theme.LocalBitchatPalette

@Composable
fun NotificationPermissionScreen(onResult: (Boolean) -> Unit, onSkip: () -> Unit) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onResult(granted)
        }

    // Two choices of equal weight: the Wear confirmation layout (✕ / ✓) fits both on one
    // screen without scrolling, where a stacked "Not now" pushed the primary action off.
    // The dialog layout brings its own top spacing; the app clock would sit on its icon.
    ScreenScaffold(timeText = {}) {
        AlertDialogContent(
            confirmButton = {
                AlertDialogDefaults.ConfirmButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            onResult(true)
                        }
                    }
                )
            },
            title = { Text("DM alerts") },
            dismissButton = { AlertDialogDefaults.DismissButton(onClick = onSkip) },
            icon = {
                Icon(
                    imageVector = Icons.Filled.Notifications,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            text = { Text("Know when someone writes") },
        )
    }
}

@Composable
fun PermissionRequestScreen(onGranted: () -> Unit) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            onGranted()
        }

    WearFormScreen(
        edgeButton = {
            FormEdgeButton(
                label = "Allow",
                onClick = { launcher.launch(MainActivity.requiredPermissions().toTypedArray()) }
            )
        }
    ) {
        formHeader(
            title = "bitchat",
            body = "Mesh chat over Bluetooth",
            icon = Icons.Filled.Bluetooth,
        )
    }
}

@Composable
fun BluetoothEnableScreen(onEnabled: () -> Unit) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            onEnabled()
        }
    val warning = LocalBitchatPalette.current.accentOrange

    WearFormScreen(
        edgeButton = {
            FormEdgeButton(
                label = "Turn on",
                onClick = { launcher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            )
        }
    ) {
        formHeader(
            title = "Bluetooth off",
            body = "Needed to mesh",
            icon = Icons.Filled.BluetoothDisabled,
            iconTint = warning,
        )
    }
}
