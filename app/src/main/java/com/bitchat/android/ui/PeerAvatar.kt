package com.bitchat.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import java.text.BreakIterator

/** Avatar next to a conversation, which carries two lines of text. */
internal val ConversationAvatarSize = 48.dp

/** Avatar next to a person in a dense list. */
internal val PersonAvatarSize = 40.dp

private val AvatarBadgeSize = 20.dp
private val GroupAvatarShape = RoundedCornerShape(percent = 30)
private const val AVATAR_TINT_ALPHA = 0.22f
private const val MOSAIC_MEMBERS = 4

/** One person: the initial of [name] on a disc tinted with their identity [color]. */
@Composable
internal fun PeerAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = PersonAvatarSize,
    badge: (@Composable () -> Unit)? = null
) {
    TintedAvatar(color, size, CircleShape, modifier, badge) {
        AvatarInitial(name = name, color = color, size = size)
    }
}

/** One member in the mosaic of a group. */
@Immutable
internal data class AvatarMember(val name: String, val color: Color)

/**
 * A private group: a mosaic of its [members], of whom the first four fit. Its rounded square sets
 * it apart from people wherever the two are mixed. With fewer than two members it shows the initial
 * of [name], and a people glyph while that is blank.
 */
@Composable
internal fun GroupAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    members: List<AvatarMember> = emptyList(),
    size: Dp = ConversationAvatarSize
) {
    if (members.size >= 2) {
        GroupMosaic(members.take(MOSAIC_MEMBERS), size, modifier)
        return
    }
    TintedAvatar(color, size, GroupAvatarShape, modifier) {
        if (name.isBlank()) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_people),
                contentDescription = null,
                modifier = Modifier.size(size * 0.45f),
                tint = color
            )
        } else {
            AvatarInitial(name = name, color = color, size = size)
        }
    }
}

/** Two members side by side, a third across the bottom, or four in a square. */
@Composable
private fun GroupMosaic(members: List<AvatarMember>, size: Dp, modifier: Modifier) {
    val gap = size / 48
    Column(
        modifier = modifier
            .size(size)
            .clip(GroupAvatarShape),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        members.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(gap)
            ) {
                row.forEach { member ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(member.color.copy(alpha = AVATAR_TINT_ALPHA)),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarInitial(member.name, member.color, size * 0.55f)
                    }
                }
            }
        }
    }
}

@Composable
private fun TintedAvatar(
    color: Color,
    size: Dp,
    shape: Shape,
    modifier: Modifier,
    badge: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .background(color.copy(alpha = AVATAR_TINT_ALPHA), shape),
            contentAlignment = Alignment.Center,
            content = content
        )
        if (badge != null) {
            // Filled with the page color, so the badge looks cut out of the avatar.
            Box(
                modifier = Modifier
                    .align(BadgeAlignment)
                    .size(AvatarBadgeSize)
                    .background(MaterialTheme.colorScheme.background, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                badge()
            }
        }
    }
}

@Composable
private fun AvatarInitial(name: String, color: Color, size: Dp) {
    val initial = remember(name) { avatarInitial(name) }
    // Tied to the disc rather than to the font scale, which would push it out of the avatar.
    val fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }
    Text(
        text = initial,
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = fontSize,
        lineHeight = fontSize,
        color = color,
        maxLines = 1
    )
}

/**
 * Who stands for a group in its avatar. We come last, because the others tell more about which
 * group it is, and in the color that marks us everywhere else.
 */
internal fun groupAvatarMembers(
    members: List<GroupMember>,
    myFingerprint: String,
    palette: BitchatPalette
): List<AvatarMember> {
    val (own, others) = members.partition { it.fingerprint == myFingerprint }
    return others.map { AvatarMember(it.nickname, groupMemberColor(it.fingerprint, palette)) } +
        own.map { AvatarMember(it.nickname, palette.accentOrange) }
}

/** As in the group's chat, where people are known by the same short ID. */
internal fun groupMemberColor(fingerprint: String, palette: BitchatPalette): Color =
    colorForPeer(PeerIdentity.mesh(fingerprint.take(16)), palette)

/** The first character as people see it, so that a leading emoji stays whole. */
internal fun avatarInitial(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "#"
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(trimmed)
    boundaries.first()
    val end = boundaries.next()
    return trimmed.substring(0, if (end == BreakIterator.DONE) trimmed.length else end).uppercase()
}

/** Bottom end, slightly outside the avatar so that the badge covers less of it. */
private val BadgeAlignment = BiasAlignment(1.25f, 1.25f)
