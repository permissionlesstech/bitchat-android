package com.bitchat.android.core.ui

import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import kotlinx.coroutines.delay

/** [value], or the last one there was, for what goes on showing it while it leaves. */
@Composable
internal fun <T : Any> lastShown(value: T?): T? {
    val held = remember { mutableListOf<T>() }
    if (value != null) {
        held.clear()
        held += value
    }
    return held.firstOrNull()
}

/**
 * Whether [isWaiting] has gone on for longer than [patienceMs], so that no spinner turns forever.
 * A new [attempt] starts the clock again.
 */
@Composable
internal fun rememberIsTakingTooLong(isWaiting: Boolean, patienceMs: Long, attempt: Any? = null): Boolean {
    var isTooLong by remember(isWaiting, attempt) { mutableStateOf(false) }
    LaunchedEffect(isWaiting, attempt) {
        if (!isWaiting) return@LaunchedEffect
        delay(patienceMs)
        isTooLong = true
    }
    return isTooLong
}

/**
 * Whether the phone has a network with a way to the internet. Whether Android could reach its own
 * check server is left out: that server is blocked in some countries where the relays are not.
 */
@Composable
internal fun rememberIsOnline(): Boolean {
    val context = LocalContext.current.applicationContext
    val isOnline by produceState(initialValue = true, context) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@produceState
        value = manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                value = true
            }

            override fun onLost(network: Network) {
                value = false
            }
        }
        val isWatching = runCatching {
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        }.onFailure { Log.w("Waiting", "Cannot watch the network", it) }.isSuccess
        // Better to say nothing than to keep saying "offline" without being told of a change.
        if (!isWatching) value = true
        awaitDispose { if (isWatching) manager.unregisterNetworkCallback(callback) }
    }
    return isOnline
}

/**
 * Holds the place of the nearby cells or channels until there is a location. A first fix can take
 * long indoors, so after a while it says so and offers another try; the list still fills in by
 * itself when the fix comes.
 */
@Composable
internal fun LocationSearchRow(text: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    var attempt by remember { mutableIntStateOf(0) }
    val isTakingTooLong = rememberIsTakingTooLong(true, LOCATION_PATIENCE_MS, attempt)
    LocationSearchRow(
        text = text,
        isTakingTooLong = isTakingTooLong,
        onRetry = {
            attempt++
            onRetry()
        },
        modifier = modifier
    )
}

@Composable
internal fun LocationSearchRow(
    text: String,
    isTakingTooLong: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperSwap(isTakingTooLong) { hasGivenUp ->
            if (hasGivenUp) {
                PaperRowIcon(icon = PaperIcons.MapPinOff, tint = palette.accentOrange)
            } else {
                Box(modifier = Modifier.size(PaperRowIconSlot), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = palette.inkMuted,
                        trackColor = Color.Transparent
                    )
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        val messageColor by animatePaperColorAsState(
            if (isTakingTooLong) palette.ink else palette.inkMuted,
            tween(BitchatMotion.STANDARD_MS),
            "locationSearchMessage"
        )
        // One text that changes, not two that fade: a live region is only read out when it changes.
        val message: @Composable (Modifier) -> Unit = {
            Text(
                text = if (isTakingTooLong) stringResource(R.string.location_not_found_yet) else text,
                style = MaterialTheme.typography.bodyMedium,
                color = messageColor,
                modifier = it
                    .easedTextHeight()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        val retry: @Composable () -> Unit = {
            PaperButton(
                text = stringResource(R.string.try_again),
                onClick = onRetry,
                style = PaperButtonStyle.Tonal,
                compact = true
            )
        }
        if (LocalDensity.current.fontScale > 1.3f) {
            // Side by side, large text would be squeezed to a word a line.
            Column(modifier = Modifier.weight(1f)) {
                message(Modifier)
                PaperReveal(isTakingTooLong) {
                    Box(Modifier.padding(top = 8.dp)) { retry() }
                }
            }
        } else {
            message(Modifier.weight(1f))
            PaperReveal(isTakingTooLong, style = PaperRevealStyle.Inline) {
                Box(Modifier.padding(start = 14.dp)) { retry() }
            }
        }
    }
}

private const val LOCATION_PATIENCE_MS = 15_000L
