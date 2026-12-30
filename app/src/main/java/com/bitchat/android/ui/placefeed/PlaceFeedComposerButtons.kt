package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

internal val ComposerIconSize = 22.dp

/** A 48.dp touch target around a 36.dp disc, the composer's action geometry; bare when transparent. */
@Composable
internal fun ComposerDisc(
    container: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.size(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(container, CircleShape)
                .semantics { contentDescription?.let { this.contentDescription = it } },
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

/** Send: a bare arrow while there is nothing to send, on an ink disc once armed or sending. */
@Composable
internal fun SendButton(
    enabled: Boolean,
    onClick: () -> Unit,
    isSending: Boolean = false,
    isMining: Boolean = false
) {
    val palette = LocalPaperPalette.current
    val label = when {
        isMining -> stringResource(R.string.place_feed_mining)
        isSending -> stringResource(R.string.place_feed_sending)
        else -> stringResource(R.string.place_feed_send)
    }
    val armed = enabled || isSending
    val container by animatePaperColorAsState(
        targetValue = if (armed) palette.action else palette.action.copy(alpha = 0f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedSendFill"
    )
    val tint by animatePaperColorAsState(
        targetValue = if (armed) palette.onAction else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedSendGlyph"
    )
    ComposerDisc(
        container = container,
        contentDescription = label,
        modifier = Modifier.pressScaleClickable(onClick = onClick, enabled = enabled, onClickLabel = label)
    ) {
        PaperSwap(isSending, alignment = Alignment.Center) { isBusy ->
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tint,
                    trackColor = Color.Transparent
                )
            } else {
                Icon(
                    imageVector = PaperIcons.ArrowUp,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(ComposerIconSize)
                )
            }
        }
    }
}
