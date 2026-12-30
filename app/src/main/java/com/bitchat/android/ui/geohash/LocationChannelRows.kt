package com.bitchat.android.ui.geohash

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.AnimatedCountLabel
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.animatePaperColorAsState

/** Everything on the page lines up at the screen margin. */
internal val ChannelSectionModifier = Modifier
    .fillMaxWidth()
    .padding(horizontal = PaperSpacing.Screen)

/** For every card but the first: the gap above it comes and goes with the card. */
internal val ChannelSectionBelowModifier = Modifier
    .padding(top = PaperSpacing.Group)
    .then(ChannelSectionModifier)

/** Width of a row's leading mark (radio or glyph), matching [PaperRowIcon]. */
private val ChannelLeadingSize = PaperRowIconSlot

/** Divider inset under a channel row's text, after the radio. */
internal val ChannelDividerInset = PaperRowIconInset

@Composable
internal fun LocationChannelDivider() {
    PaperDivider(startInset = ChannelDividerInset)
}

/** A channel: a radio, its name, the place it covers and, when there are any, its people. */
@Composable
internal fun LocationChannelRow(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    participantCount: Int,
    titleIsGeohash: Boolean = false,
    trailingContent: (@Composable (() -> Unit))? = null,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .padding(
                start = PaperSpacing.Card,
                end = if (trailingContent != null) 4.dp else PaperSpacing.Card,
                top = 12.dp,
                bottom = 12.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(ChannelLeadingSize),
            contentAlignment = Alignment.Center
        ) {
            ChannelRadio(selected = isSelected)
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = if (titleIsGeohash) {
                        PaperType.monoValue.copy(fontSize = 16.sp)
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Zero often means that nobody has been heard yet, so only people are counted.
                PaperReveal(participantCount.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
                    AnimatedCountLabel(
                        count = count,
                        text = pluralStringResource(R.plurals.people_count, count, count),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentGreen,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(4.dp))
            trailingContent()
        }
    }
}

/** Radio mark for a channel row: a hairline ring, or solid ink with a paper centre when active. */
@Composable
private fun ChannelRadio(selected: Boolean) {
    val palette = LocalPaperPalette.current
    val fill by animatePaperColorAsState(
        targetValue = if (selected) palette.action else Color.Transparent,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "channelRadioFill"
    )
    val ring by animatePaperColorAsState(
        targetValue = if (selected) palette.action else palette.inkFaint.copy(alpha = 0.6f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "channelRadioRing"
    )
    Box(
        modifier = Modifier
            .size(20.dp)
            .border(1.5.dp, ring, CircleShape)
            .background(fill, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        val dot by animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "channelRadioDot"
        )
        Box(
            modifier = Modifier
                .size(7.dp)
                .graphicsLayer {
                    scaleX = dot
                    scaleY = dot
                    alpha = dot
                }
                .background(palette.onAction, CircleShape)
        )
    }
}

@Composable
internal fun ChannelShareButton(
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = PaperIcons.Share,
            contentDescription = stringResource(R.string.channel_share_action),
            tint = palette.inkFaint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
internal fun ChannelBookmarkButton(
    bookmarked: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        PaperSwap(bookmarked) { isFilled ->
            Icon(
                painter = painterResource(
                    if (isFilled) {
                        R.drawable.ic_spec_bookmark_filled
                    } else {
                        R.drawable.ic_spec_bookmark_outline
                    }
                ),
                contentDescription = stringResource(
                    if (isFilled) R.string.cd_remove_bookmark else R.string.cd_add_bookmark
                ),
                tint = if (isFilled) palette.ink else palette.inkFaint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
