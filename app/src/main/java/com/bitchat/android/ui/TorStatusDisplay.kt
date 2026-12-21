package com.bitchat.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.net.ArtiTorManager.TorState
import com.bitchat.android.net.ArtiTorManager.TorStatus
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.theme.LocalBitchatPalette

/** One word and one color for the Tor connection, the same on every surface that shows it. */
@Immutable
internal data class TorStatusDisplay(val label: String, val color: Color)

@Composable
internal fun torStatusDisplay(status: TorStatus): TorStatusDisplay {
    val colorScheme = MaterialTheme.colorScheme
    val progress = LocalBitchatPalette.current.accentOrange
    return when {
        status.mode == TorMode.OFF ->
            TorStatusDisplay(stringResource(R.string.place_feed_tor_off), colorScheme.error)
        status.state == TorState.ERROR ->
            TorStatusDisplay(stringResource(R.string.tor_status_failed), colorScheme.error)
        status.running && status.bootstrapPercent >= 100 ->
            TorStatusDisplay(stringResource(R.string.place_feed_tor_connected), colorScheme.primary)
        status.running ->
            TorStatusDisplay(
                stringResource(R.string.place_feed_tor_connecting, status.bootstrapPercent),
                progress
            )
        else -> TorStatusDisplay(stringResource(R.string.place_feed_tor_starting), progress)
    }
}
