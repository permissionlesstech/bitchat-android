package com.bitchat.android.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.ArtiTorManager.TorState
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Tor routing (with live status) and the mesh bridge. */
@Composable
internal fun NetworkGroup(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
    val torProvider = remember { ArtiTorManager.getInstance() }
    val torStatus by torProvider.statusFlow.collectAsState()
    val torAvailable = remember { torProvider.isTorAvailable() }
    val bridgeRuntime = remember(context) {
        com.bitchat.android.bridge.BridgeRuntime.getInstance(context)
    }
    val bridgeState by bridgeRuntime.uiState.collectAsStateWithLifecycle()

    // The preference flips before Arti reacts, so avoid flashing "off".
    val torDisplay = torStatusDisplay(
        if (torStatus.mode == TorMode.OFF) torStatus.copy(mode = TorMode.ON) else torStatus
    )

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_network),
        footer = if (!torAvailable) stringResource(R.string.tor_not_available_in_this_build) else null
    ) {
        // Tor Toggle
        PaperToggleRow(
            icon = PaperIcons.ShieldCheck,
            title = stringResource(R.string.about_tor_title),
            subtitle = stringResource(R.string.about_tor_route),
            checked = torMode.value == TorMode.ON,
            onCheckedChange = { enabled ->
                if (torAvailable) {
                    torMode.value = if (enabled) TorMode.ON else TorMode.OFF
                    TorPreferenceManager.set(context, torMode.value)
                }
            },
            enabled = torAvailable,
            statusIndicator = if (torMode.value == TorMode.ON) {
                { PaperDot(color = torDisplay.color) }
            } else null
        )
        RowDetail(torDisplay.takeIf { torMode.value == TorMode.ON }) { shown ->
            Text(
                text = shown.label.replaceFirstChar { it.titlecase(LocalConfiguration.current.locales[0]) },
                style = MaterialTheme.typography.bodySmall,
                color = if (torStatus.state == TorState.ERROR) palette.accentRed else palette.inkMuted,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .easedTextHeight()
            )
        }

        PaperDivider(startInset = PaperRowDividerInset)

        // Mesh Bridge & Internet Gateway Toggle (unified, off by default)
        PaperToggleRow(
            icon = PaperIcons.Mesh,
            title = stringResource(R.string.about_mesh_bridge_title),
            subtitle = stringResource(R.string.about_mesh_bridge_desc),
            checked = bridgeState.enabled,
            onCheckedChange = { enabled ->
                bridgeRuntime.setEnabled(enabled)
            },
            statusIndicator = if (bridgeState.enabled) {
                {
                    PaperDot(
                        color = if (bridgeState.activeCell != null) palette.accentGreen else palette.inkFaint
                    )
                }
            } else null
        )
        RowDetail(bridgeState.activeCell.orEmpty().takeIf { bridgeState.enabled }) { activeCell ->
            PaperSwap(activeCell) { cell ->
                Text(
                    text = if (cell.isEmpty()) stringResource(R.string.about_mesh_bridge_no_cell)
                        else stringResource(R.string.about_mesh_bridge_cell, cell),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }
        PaperReveal(bridgeState.enabled && bridgeState.activeCell == null) { BridgeLocationRow() }
    }
}

/** The bridge finds its cell by location, so the way to turn that on belongs next to it. */
@Composable
private fun BridgeLocationRow() {
    val context = LocalContext.current
    val locationManager = remember(context) { LocationChannelManager.getInstance(context) }
    val access = rememberPlaceFeedLocationAccess(locationManager)
    val permission by locationManager.permissionState.collectAsStateWithLifecycle()
    val isLocationOn by locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()
    PaperReveal(!isLocationOn || permission != LocationChannelManager.PermissionState.AUTHORIZED) {
        Column {
            PaperDivider(startInset = PaperRowDividerInset)
            PaperRow(
                title = stringResource(R.string.place_feed_enable_location),
                subtitle = if (access.blocker == PlaceFeedLocationBlocker.NONE) null
                    else stringResource(access.blocker.description),
                leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                trailing = { RowChevron() },
                onClick = access.request
            )
        }
    }
}
