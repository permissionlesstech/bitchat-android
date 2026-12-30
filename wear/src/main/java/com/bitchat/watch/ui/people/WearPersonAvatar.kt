package com.bitchat.watch.ui.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.model.avatarInitial
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.avatarWash
import com.bitchat.watch.R
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.theme.ChatVisualTokens

/**
 * A person, as in the phone's lists: their initial on a disc washed in their own hue. The favourite
 * star sits at the top end and the verified seal at the top start.
 */
@Composable
internal fun WearPersonAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    isFavorite: Boolean = false,
    isVerified: Boolean = false,
) {
    val palette = LocalPaperPalette.current
    val initial = remember(name) { avatarInitial(name) }
    // Tied to the disc rather than to the font scale, which would push it out of the avatar.
    val fontSize = with(LocalDensity.current) { (size * 0.42f).toSp() }
    Box(
        modifier = modifier.size(size).background(avatarWash(color, palette), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            style = ChatVisualTokens.SenderStyle.copy(fontSize = fontSize, lineHeight = fontSize),
            color = color,
            maxLines = 1,
            // A picture, not text: the name stands next to it.
            modifier = Modifier.clearAndSetSemantics {},
        )
        WearReveal(isFavorite, Modifier.align(Alignment.TopEnd), PaperRevealStyle.Overlay) {
            AvatarMark {
                Icon(
                    painter = painterResource(R.drawable.ic_spec_star_filled),
                    contentDescription = "Favorite",
                    tint = palette.accentOrange,
                    modifier = Modifier.size(9.dp),
                )
            }
        }
        WearReveal(isVerified, Modifier.align(Alignment.TopStart), PaperRevealStyle.Overlay) {
            AvatarMark {
                Icon(
                    imageVector = Icons.Filled.Verified,
                    contentDescription = "Verified",
                    tint = palette.accentGreen,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}

/** A status mark on a patch of the card, so that it stands clear of the disc. */
@Composable
private fun AvatarMark(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.size(13.dp).background(LocalPaperPalette.current.card, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
