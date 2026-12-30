package com.bitchat.android.ui.chat

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.core.ui.rememberPressScale
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * A header action: the paper disc of [BackButton] and every other header button, for content that
 * is more than a single glyph.
 */
@Composable
internal fun HeaderIconButton(
    onClick: () -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .size(HeaderButtonTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription?.let { this.contentDescription = it } },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .paperSurface(LocalPaperPalette.current, CircleShape, elevation = PaperElevation.Raised),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

/**
 * Reachability glyph for a conversation, drawn from the same spec set the main header uses.
 *
 * Mirrors the main header's channel button: a globe for anything reached over the internet, the
 * range mark for the local mesh, and the more specific transport glyph when we know it.
 */
@DrawableRes
internal fun conversationTransportIcon(
    isReachedOverInternet: Boolean,
    isWifiAware: Boolean,
    isDirect: Boolean
): Int = when {
    isReachedOverInternet -> R.drawable.ic_spec_globe
    isWifiAware -> R.drawable.ic_spec_wifi
    isDirect -> R.drawable.ic_spec_bluetooth
    else -> R.drawable.ic_spec_routed
}

/**
 * The shared chrome for a conversation header — private chats and channels alike.
 *
 * Deliberately built from the same tokens as [MainHeader] rather than from `TopAppBar`: identical
 * height, identical 12/8.dp edge insets, the leading glyph in a [HeaderTapTarget]-sized slot so it
 * lands exactly where our avatar does, and the same [HeaderTextSize]. Anything less and the header visibly shifts as you
 * move between the main timeline and a conversation.
 *
 * Actions are right-aligned and unweighted, so a long title yields space to them rather than
 * pushing them off screen.
 */
@Composable
fun ConversationHeader(
    title: String,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens what stands behind the conversation: a person's profile or the group. */
    onTitleClick: (() -> Unit)? = null,
    /** Says where [onTitleClick] leads, for screen readers. */
    onTitleClickLabel: String? = null,
    /** [leading] is a bare mark, which stands as close to its title as in [MainHeader], not an avatar. */
    hasLeadingGlyph: Boolean = false,
    /** A back control placed before the leading glyph, for a conversation shown as a page. */
    navigation: (@Composable () -> Unit)? = null,
    /**
     * A quiet second line under the title, such as a group's member count. It stays readable on
     * a narrow screen, where it would be the first thing cut from a single long title.
     */
    subtitle: String? = null,
    /** Set side by side. A gap goes inside the action it belongs to, to come and go with it. */
    actions: @Composable RowScope.() -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = modifier
            .fillMaxWidth()
            // Taller only where large text needs it for its two lines.
            .heightIn(min = ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            navigation?.invoke()

            // The avatar and the name are one target, which reaches to the actions: a short name
            // would otherwise be a small thing to hit.
            val interactionSource = remember { MutableInteractionSource() }
            val pressScale = rememberPressScale(interactionSource)
            Row(
                modifier = if (onTitleClick != null) {
                    Modifier
                        .weight(1f)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClickLabel = onTitleClickLabel,
                            role = Role.Button,
                            onClick = onTitleClick
                        )
                        .wrapContentWidth(Alignment.Start)
                        .scale(pressScale)
                } else {
                    Modifier
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasLeadingGlyph) {
                    Box(modifier = Modifier.padding(start = HeaderTitleInset)) { leading() }
                } else {
                    Box(modifier = Modifier.size(HeaderTapTarget), contentAlignment = Alignment.Center) {
                        leading()
                    }
                }
                Column(
                    modifier = Modifier.padding(
                        start = if (hasLeadingGlyph) HeaderGlyphGap else HeaderTitleInset,
                        top = 4.dp,
                        end = HeaderTitleInset,
                        bottom = 4.dp
                    )
                ) {
                    PaperSwap(title) { shown ->
                        Text(
                            text = shown,
                            style = HeaderTitleStyle,
                            color = LocalPaperPalette.current.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    PaperReveal(subtitle) { line ->
                        PaperSwap(line) { shown ->
                            Text(
                                text = shown,
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                                color = LocalPaperPalette.current.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            content = actions
        )
    }
}

/** An action slot in a [ConversationHeader], matching the main header's icon buttons. */
@Composable
fun ConversationHeaderAction(
    onClick: () -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) = HeaderIconButton(
    onClick = onClick,
    contentDescription = contentDescription,
    modifier = modifier,
    content = content
)
