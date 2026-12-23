package com.bitchat.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.net.ArtiTorManager.TorState
import com.bitchat.android.net.ArtiTorManager.TorStatus
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.theme.LocalPaperPalette

/** One word and one color for the Tor connection, the same on every surface that shows it. */
@Immutable
internal data class TorStatusDisplay(val label: String, val color: Color)

/** Green only while Tor is actually usable, red when it is off or failed; in between is neutral. */
@Composable
internal fun torStatusDisplay(status: TorStatus): TorStatusDisplay {
    val palette = LocalPaperPalette.current
    return when {
        status.mode == TorMode.OFF ->
            TorStatusDisplay(stringResource(R.string.place_feed_tor_off), palette.accentRed)
        status.state == TorState.ERROR ->
            TorStatusDisplay(stringResource(R.string.tor_status_failed), palette.accentRed)
        status.isConnected ->
            TorStatusDisplay(stringResource(R.string.place_feed_tor_connected), palette.accentGreen)
        status.running && status.bootstrapPercent >= 100 ->
            TorStatusDisplay(stringResource(R.string.globe_connecting), palette.inkMuted)
        status.running ->
            TorStatusDisplay(
                stringResource(R.string.place_feed_tor_connecting, status.bootstrapPercent),
                palette.inkMuted
            )
        else -> TorStatusDisplay(stringResource(R.string.place_feed_tor_starting), palette.inkMuted)
    }
}
