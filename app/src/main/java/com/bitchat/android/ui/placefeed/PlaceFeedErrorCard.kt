package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperDot
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.annotation.StringRes
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The last failure: a small white card with a red dot, never a red slab. */
@Composable
internal fun PlaceFeedErrorCard(error: PlaceFeedError?, onDismiss: () -> Unit) {
    val palette = LocalPaperPalette.current
    // Keeps its words while it folds away.
    var shown by remember { mutableStateOf(error) }
    if (error != null) shown = error
    AnimatedVisibility(
        visible = error != null,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 10.dp, bottom = 2.dp)
                .paperCard(shape = PaperShapes.CardSmall)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PaperDot(color = palette.accentRed)
            Text(
                text = shown?.let { stringResource(it.text) }.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = palette.ink,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.dismiss),
                onClick = onDismiss,
                iconSize = 16.dp,
                flat = true,
                tint = palette.inkMuted
            )
        }
    }
}

@get:StringRes
internal val PlaceFeedError.text: Int
    get() = when (this) {
        PlaceFeedError.NO_RELAYS -> R.string.place_feed_no_relays_title
        PlaceFeedError.NOT_POSTED -> R.string.place_feed_error_not_posted
        PlaceFeedError.POW_TIMED_OUT -> R.string.place_feed_error_pow
        PlaceFeedError.REACTION_FAILED -> R.string.place_feed_error_reaction
        PlaceFeedError.NOT_DELETED -> R.string.place_feed_error_not_deleted
    }
