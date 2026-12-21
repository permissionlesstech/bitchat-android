package com.bitchat.android.ui.debug

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.diagnostics.ConnectedDevice
import com.bitchat.android.diagnostics.ConnectionType
import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.onboarding.PermissionManager
import com.bitchat.android.sync.GCSFilter
import com.bitchat.android.ui.SettingsToggleRow
import com.bitchat.android.ui.SheetCardDivider
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.wifiaware.WifiAwareController
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** How this device talks: transports, Bluetooth roles and limits, and packet sync. */
internal fun LazyListScope.debugRadioTab(
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService,
    connectedDevices: List<ConnectedDevice>
) {
    item(key = "transports") {
        DebugSectionHeader(stringResource(R.string.debug_transports))
        TransportsCard(manager)
    }
    item(key = "wifi_aware") { WifiAwareSection(manager) }
    item(key = "bluetooth") {
        DebugSectionHeader(stringResource(R.string.debug_bluetooth_roles))
        BluetoothCard(manager, meshService, connectedDevices)
        DebugFootnote(stringResource(R.string.debug_roles_hint))
    }
    item(key = "sync") {
        DebugSectionHeader(stringResource(R.string.debug_sync_settings))
        SyncCard(manager)
    }
}

@Composable
private fun TransportsCard(manager: DebugSettingsManager) {
    val bleEnabled by manager.bleEnabled.collectAsStateWithLifecycle()
    val wifiAwareEnabled by manager.wifiAwareEnabled.collectAsStateWithLifecycle()
    val supported by WifiAwareController.supported.collectAsStateWithLifecycle()
    val available by WifiAwareController.available.collectAsStateWithLifecycle()
    val running by WifiAwareController.running.collectAsStateWithLifecycle()
    val enableWifiAware = rememberEnableWifiAware(manager)

    DebugCard {
        SettingsToggleRow(
            icon = Icons.Filled.Bluetooth,
            title = "Bluetooth",
            subtitle = stringResource(R.string.debug_transport_ble_desc),
            checked = bleEnabled,
            onCheckedChange = manager::setBleEnabled
        )
        SheetCardDivider()
        SettingsToggleRow(
            icon = Icons.Filled.Wifi,
            title = "Wi‑Fi Aware",
            subtitle = stringResource(
                when {
                    !supported -> R.string.debug_wifi_aware_unsupported
                    running -> R.string.debug_wifi_aware_running
                    !available -> R.string.debug_wifi_aware_unavailable
                    else -> R.string.debug_wifi_aware_stopped
                }
            ),
            checked = wifiAwareEnabled && supported,
            enabled = supported,
            onCheckedChange = { on -> if (on) enableWifiAware() else manager.setWifiAwareEnabled(false) }
        )
    }
    val supportStatus by WifiAwareController.supportStatus.collectAsStateWithLifecycle()
    if (!supported) supportStatus?.reason?.let { DebugFootnote("Wi‑Fi Aware: $it") }
}

/** Hidden on devices without Wi-Fi Aware, where none of it can do anything. */
@Composable
private fun WifiAwareSection(manager: DebugSettingsManager) {
    val supported by WifiAwareController.supported.collectAsStateWithLifecycle()
    if (!supported) return

    val running by WifiAwareController.running.collectAsStateWithLifecycle()
    val verbose by manager.wifiAwareVerbose.collectAsStateWithLifecycle()
    val discovered by manager.wifiAwareDiscovered.collectAsStateWithLifecycle()
    val connected by manager.wifiAwareConnected.collectAsStateWithLifecycle()

    DebugSectionHeader(
        label = "Wi‑Fi Aware",
        actionLabel = stringResource(R.string.debug_wifi_aware_announce),
        actionEnabled = running,
        onAction = { WifiAwareController.getService()?.sendBroadcastAnnounce() }
    )
    DebugCard {
        SettingsToggleRow(
            icon = Icons.AutoMirrored.Filled.Article,
            title = stringResource(R.string.debug_wifi_aware_verbose),
            subtitle = null,
            checked = verbose,
            onCheckedChange = manager::setWifiAwareVerbose
        )
        SheetCardDivider(startInset = SheetRowHorizontal)
        DebugValueRow(stringResource(R.string.debug_wifi_aware_discovered), discovered.size.toString())
        discovered.entries.take(MAX_WIFI_AWARE_ROWS).forEach { (peerID, nickname) ->
            WifiAwarePeer(if (nickname.isBlank()) peerID else "$nickname ${peerID.take(8)}")
        }
        SheetCardDivider(startInset = SheetRowHorizontal)
        DebugValueRow(stringResource(R.string.debug_wifi_aware_connected), connected.size.toString())
        connected.entries.take(MAX_WIFI_AWARE_ROWS).forEach { (peerID, address) ->
            WifiAwarePeer("${peerID.take(8)} $address")
        }
    }
}

private const val MAX_WIFI_AWARE_ROWS = 50

@Composable
private fun WifiAwarePeer(text: String) {
    DebugCaption(text, Modifier.padding(start = SheetRowHorizontal, end = SheetRowHorizontal, bottom = 8.dp))
}

/**
 * Onboarding asks for the Wi-Fi Aware permissions only when the toggle is already on, and it is
 * off by default, so switching it on here has to request them or the controller never starts.
 */
@Composable
private fun rememberEnableWifiAware(manager: DebugSettingsManager): () -> Unit {
    val context = LocalContext.current
    val permissions = remember { PermissionManager(context).wifiAwarePermissions() }

    fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Check live state, not the result map: permissions already held were not requested.
        // Only NEARBY_WIFI_DEVICES blocks startup; the other is defensive.
        val nearby = Manifest.permission.NEARBY_WIFI_DEVICES
        if (nearby !in permissions || isGranted(nearby)) {
            manager.setWifiAwareEnabled(true)
        } else {
            manager.addDebugMessage(
                DebugMessage.SystemMessage("Wi‑Fi Aware needs the Nearby devices permission")
            )
        }
    }
    return {
        val missing = permissions.filterNot(::isGranted)
        if (missing.isEmpty()) manager.setWifiAwareEnabled(true) else launcher.launch(missing.toTypedArray())
    }
}

@Composable
private fun BluetoothCard(
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService,
    connectedDevices: List<ConnectedDevice>
) {
    val serverEnabled by manager.gattServerEnabled.collectAsStateWithLifecycle()
    val clientEnabled by manager.gattClientEnabled.collectAsStateWithLifecycle()
    val maxOverall by manager.maxConnectionsOverall.collectAsStateWithLifecycle()
    val maxServer by manager.maxServerConnections.collectAsStateWithLifecycle()
    val maxClient by manager.maxClientConnections.collectAsStateWithLifecycle()
    val serverCount = connectedDevices.count { it.connectionType == ConnectionType.GATT_SERVER }
    val scope = rememberCoroutineScope()
    val connections = meshService.connectionManager

    DebugCard {
        SettingsToggleRow(
            icon = Icons.AutoMirrored.Filled.CallReceived,
            title = stringResource(R.string.debug_gatt_server),
            subtitle = stringResource(R.string.debug_connections_fmt, serverCount, maxServer),
            checked = serverEnabled,
            onCheckedChange = { on ->
                manager.setGattServerEnabled(on)
                scope.launch { if (on) connections.startServer() else connections.stopServer() }
            }
        )
        SheetCardDivider()
        SettingsToggleRow(
            icon = Icons.AutoMirrored.Filled.CallMade,
            title = stringResource(R.string.debug_gatt_client),
            subtitle = stringResource(
                R.string.debug_connections_fmt, connectedDevices.size - serverCount, maxClient
            ),
            checked = clientEnabled,
            onCheckedChange = { on ->
                manager.setGattClientEnabled(on)
                scope.launch { if (on) connections.startClient() else connections.stopClient() }
            }
        )
        SheetCardDivider()
        ConnectionLimit(R.string.debug_max_server, maxServer, manager::setMaxServerConnections)
        ConnectionLimit(R.string.debug_max_client, maxClient, manager::setMaxClientConnections)
        ConnectionLimit(R.string.debug_max_overall, maxOverall, manager::setMaxConnectionsOverall)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ConnectionLimit(labelRes: Int, value: Int, onCommit: (Int) -> Unit) {
    DebugSlider(
        label = { stringResource(labelRes) },
        value = value,
        range = 1..32,
        valueText = { it.toString() },
        onCommit = onCommit
    )
}

@Composable
private fun SyncCard(manager: DebugSettingsManager) {
    val capacity by manager.seenPacketCapacity.collectAsStateWithLifecycle()
    val maxBytes by manager.gcsMaxBytes.collectAsStateWithLifecycle()
    val falsePositivePercent by manager.gcsFprPercent.collectAsStateWithLifecycle()
    val p = remember(falsePositivePercent) { GCSFilter.deriveP(falsePositivePercent / 100.0) }
    val maxElements = remember(maxBytes, p) { GCSFilter.estimateMaxElementsForSize(maxBytes, p) }

    DebugCard {
        DebugSlider(
            label = { stringResource(R.string.debug_max_packets_per_sync_fmt, it) },
            value = capacity,
            range = 10..1000,
            step = 10,
            onCommit = manager::setSeenPacketCapacity
        )
        DebugSlider(
            label = { stringResource(R.string.debug_max_gcs_filter_size_fmt, it) },
            value = maxBytes,
            range = 128..1024,
            step = 16,
            onCommit = manager::setGcsMaxBytes
        )
        // Tenths of a percent.
        DebugSlider(
            label = { stringResource(R.string.debug_target_fpr_fmt, it / 10.0) },
            value = (falsePositivePercent * 10).roundToInt(),
            range = 1..50,
            onCommit = { manager.setGcsFprPercent(it / 10.0) }
        )
        DebugCaption(
            text = stringResource(R.string.debug_derived_p_fmt, p.toString(), maxElements.toString()),
            modifier = Modifier.padding(horizontal = SheetRowHorizontal, vertical = 12.dp)
        )
    }
}
