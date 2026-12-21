package com.bitchat.android.ui.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.diagnostics.ConnectedDevice
import com.bitchat.android.diagnostics.ConnectionType
import com.bitchat.android.diagnostics.DebugScanResult
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.ui.SettingsToggleRow
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.placefeed.PlaceFeedChoiceBar
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.wifiaware.WifiAwareController

/** What the mesh looks like right now: who is there, who we hold a link to, and what flows. */
internal fun LazyListScope.debugMeshTab(
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService,
    graphState: MeshGraphState,
    traffic: TrafficHistory,
    connectedDevices: List<ConnectedDevice>,
    scanResults: List<DebugScanResult>,
    knownPeerByAddress: Map<String, String>,
    knownNicknames: Map<String, String>,
    text: DebugMeshText
) {
    item(key = "topology") {
        DebugSectionHeader(stringResource(R.string.debug_topology))
        TopologyCard(graphState, meshService.myPeerID, connectedDevices)
    }

    item(key = "devices_header") {
        DebugSectionHeader(stringResource(R.string.debug_connected_devices))
    }
    debugCardItems(
        keyPrefix = "device",
        items = connectedDevices,
        // A peer can hold both server and client links at the same BLE address.
        key = { "${it.deviceAddress}:${it.connectionType}" },
        emptyText = text.noDevices
    ) { index, device ->
        if (index > 0) DeviceDivider()
        ConnectedDeviceRow(device) { meshService.connectionManager.disconnectAddress(device.deviceAddress) }
    }

    item(key = "traffic") {
        DebugSectionHeader(stringResource(R.string.debug_traffic))
        TrafficCard(manager, traffic, connectedDevices, knownPeerByAddress, knownNicknames)
    }

    item(key = "scan_header") {
        DebugSectionHeader(stringResource(R.string.debug_recent_scan_results))
    }
    debugCardItems(
        keyPrefix = "scan",
        items = scanResults,
        key = { it.deviceAddress },
        emptyText = text.noScanResults
    ) { index, result ->
        if (index > 0) DeviceDivider()
        ScanResultRow(result) { meshService.connectionManager.connectToAddress(result.deviceAddress) }
    }
}

/** Strings needed while building the list, where resources cannot be read. */
internal class DebugMeshText(val noDevices: String, val noScanResults: String)

/**
 * Advertisements arrive constantly and each one moves its device to the end of the manager's
 * list. A fixed order keeps the row under the finger where it is: known peers first, then by
 * address.
 */
internal fun List<DebugScanResult>.inStableOrder(): List<DebugScanResult> =
    asReversed()
        .distinctBy { it.deviceAddress }
        .sortedWith(compareBy({ it.peerID == null }, { it.deviceAddress }))

@Composable
private fun DeviceDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 40.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@Composable
private fun TopologyCard(
    graphState: MeshGraphState,
    localPeerID: String,
    connectedDevices: List<ConnectedDevice>
) {
    val snapshot by remember { MeshGraphService.getInstance() }.graphState.collectAsStateWithLifecycle()
    val wifiAwareConnected by WifiAwareController.connectedPeers.collectAsStateWithLifecycle()
    val wifiAwarePeerIDs = remember(wifiAwareConnected) { wifiAwareConnected.keys.toSet() }
    // Signal strength changes every second; only the set of linked peers matters here.
    val blePeerIDs = connectedDevices.mapNotNull { it.peerID }.toSet()
    val summary = stringResource(R.string.debug_topology_summary, snapshot.nodes.size, snapshot.edges.size)
    val colorOf = meshNodeColor(localPeerID)

    DebugCard {
        if (snapshot.nodes.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp),
                contentAlignment = Alignment.Center
            ) {
                DebugCaption(
                    text = stringResource(R.string.debug_topology_empty),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(24.dp)
                )
            }
            return@DebugCard
        }
        MeshGraph(
            state = graphState,
            nodes = snapshot.nodes,
            edges = snapshot.edges,
            wifiAwarePeerIDs = wifiAwarePeerIDs,
            blePeerIDs = blePeerIDs,
            localPeerID = localPeerID,
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .semantics { contentDescription = summary }
        )
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        DebugCaption(
            text = summary,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = SheetRowHorizontal, end = SheetRowHorizontal, top = 12.dp)
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = SheetRowHorizontal, end = SheetRowHorizontal, top = 8.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            snapshot.nodes.forEach { node ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(colorOf(node.peerID), CircleShape)
                    )
                    DebugCaption(
                        listOfNotNull(node.nickname?.takeIf { it.isNotBlank() }, node.peerID.take(8))
                            .joinToString(" ")
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectedDeviceRow(device: ConnectedDevice, onDisconnect: () -> Unit) {
    val role = stringResource(
        if (device.connectionType == ConnectionType.GATT_SERVER) R.string.debug_role_server
        else R.string.debug_role_client
    )
    // Resource whitespace is trimmed, so the suffix arrives without its leading space.
    val direct = if (device.isDirectConnection) " " + stringResource(R.string.debug_direct_suffix).trim() else ""
    DebugDeviceRow(
        dotColor = deviceColor(device.peerID),
        title = device.nickname?.takeIf { it.isNotBlank() }
            ?: device.peerID
            ?: stringResource(R.string.unknown),
        subtitle = listOfNotNull(
            device.peerID.takeIf { !device.nickname.isNullOrBlank() },
            addressAndSignal(device.deviceAddress, device.rssi),
            "$role$direct"
        ).joinToString("\n"),
        actionLabel = stringResource(R.string.debug_disconnect),
        actionColor = MaterialTheme.colorScheme.error,
        onAction = onDisconnect
    )
}

@Composable
private fun ScanResultRow(result: DebugScanResult, onConnect: () -> Unit) {
    DebugDeviceRow(
        dotColor = deviceColor(result.peerID),
        title = result.peerID ?: result.deviceName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown),
        subtitle = addressAndSignal(result.deviceAddress, result.rssi),
        actionLabel = stringResource(R.string.debug_connect),
        onAction = onConnect
    )
}

private fun addressAndSignal(address: String, rssi: Int?): String =
    if (rssi == null) address else "$address • $rssi dBm"

@Composable
private fun deviceColor(peerID: String?) =
    if (peerID == null) LocalBitchatPalette.current.textTertiary else meshNodeColor(null)(peerID)

@Composable
private fun TrafficCard(
    manager: DebugSettingsManager,
    traffic: TrafficHistory,
    connectedDevices: List<ConnectedDevice>,
    knownPeerByAddress: Map<String, String>,
    knownNicknames: Map<String, String>
) {
    val relayEnabled by manager.packetRelayEnabled.collectAsStateWithLifecycle()
    val graph by remember { MeshGraphService.getInstance() }.graphState.collectAsStateWithLifecycle()
    var grouping by rememberSaveable { mutableStateOf(TrafficGrouping.OVERALL) }
    var highlightedKey by rememberSaveable { mutableStateOf<String?>(null) }

    val nicknames = remember(graph, connectedDevices, knownNicknames) {
        buildMap {
            graph.nodes.forEach { node ->
                node.nickname?.takeIf { it.isNotBlank() }?.let { put(node.peerID, it) }
            }
            putAll(knownNicknames)
            connectedDevices.forEach { device ->
                val peerID = device.peerID ?: return@forEach
                device.nickname?.takeIf { it.isNotBlank() }?.let { put(peerID, it) }
            }
        }
    }
    val peerByAddress = remember(connectedDevices, knownPeerByAddress) {
        buildMap {
            putAll(knownPeerByAddress)
            connectedDevices.forEach { device ->
                device.peerID?.let { put(device.deviceAddress, it) }
            }
        }
    }

    fun peerName(peerID: String): String = nicknames[peerID]?.takeIf { it.isNotBlank() } ?: peerID.take(8)
    fun nameFor(key: String): String = when (grouping) {
        TrafficGrouping.DEVICE -> peerByAddress[key]?.let { "${peerName(it)} $key" } ?: key
        else -> peerName(key)
    }

    val colorOf = meshNodeColor(null)
    DebugCard {
        SettingsToggleRow(
            icon = Icons.Filled.Hub,
            title = stringResource(R.string.debug_packet_relay),
            subtitle = stringResource(R.string.debug_packet_relay_hint),
            checked = relayEnabled,
            onCheckedChange = manager::setPacketRelayEnabled
        )
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
            PlaceFeedChoiceBar(
                options = TrafficGrouping.entries,
                selected = grouping,
                label = {
                    when (it) {
                        TrafficGrouping.OVERALL -> stringResource(R.string.debug_traffic_overall)
                        TrafficGrouping.DEVICE -> stringResource(R.string.debug_traffic_by_device)
                        TrafficGrouping.PEER -> stringResource(R.string.debug_traffic_by_peer)
                    }
                },
                onSelect = {
                    grouping = it
                    highlightedKey = null
                }
            )
        }
        listOf(
            R.string.debug_traffic_incoming to traffic.incoming,
            R.string.debug_traffic_outgoing to traffic.outgoing
        ).forEach { (titleRes, data) ->
            TrafficChart(
                title = stringResource(titleRes),
                overall = data[TrafficGrouping.OVERALL] ?: TrafficData(),
                split = if (grouping == TrafficGrouping.OVERALL) null else data[grouping] ?: TrafficData(),
                colorFor = { key -> colorOf(peerByAddress[key] ?: key) },
                nameFor = ::nameFor,
                highlightedKey = highlightedKey,
                onToggleHighlight = { key -> highlightedKey = key.takeIf { it != highlightedKey } }
            )
        }
    }
}
