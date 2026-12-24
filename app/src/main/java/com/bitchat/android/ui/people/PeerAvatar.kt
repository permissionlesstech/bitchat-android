package com.bitchat.android.ui.people

import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandIn
import androidx.compose.animation.shrinkOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.AnimatedCountLabel
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import com.bitchat.android.ui.theme.colorForPeer
import java.text.BreakIterator

internal val PeerAvatarBadgeSize = 18.dp
internal val PeerAvatarSize = 44.dp
private val PeerAvatarDiscSize = 40.dp
private val PeerAvatarStarSize = 17.dp
private val PeerAvatarVerifiedSize = 17.dp
private val GroupAvatarShape = RoundedCornerShape(percent = 30)
private const val MOSAIC_MEMBERS = 4
private const val MAX_MARK_SCALE = 1.5f

/**
 * A peer's avatar: a soft paper disc washed in the peer's identity hue with their initial set in
 * that hue. Offline peers drop to a plain sunken disc so they read as inactive at a glance.
 *
 * Status marks sit on small card-coloured buttons around the disc: the transport [badge] at the
 * bottom end, a favourite star at the top end and the verified seal at the top start. They grow with
 * the avatar up to [MAX_MARK_SCALE].
 */
@Composable
internal fun PeerAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = PeerAvatarSize,
    isFavorite: Boolean = false,
    theyFavoritedUs: Boolean = false,
    isVerified: Boolean = false,
    isOffline: Boolean = false,
    badge: (@Composable () -> Unit)? = null
) {
    val palette = LocalPaperPalette.current
    // Offline peers render their badges without accent colours, matching the greyed avatar.
    val starTint = if (isOffline) palette.inkFaint else palette.accentOrange
    val verifiedTint = if (isOffline) palette.inkFaint else palette.accentGreen
    val discColor by animatePaperColorAsState(
        if (isOffline) palette.sunken else avatarWash(color, palette),
        tween(BitchatMotion.STANDARD_MS),
        "avatarDisc"
    )
    val initialColor by animatePaperColorAsState(
        if (isOffline) palette.inkFaint else color,
        tween(BitchatMotion.STANDARD_MS),
        "avatarInitial"
    )

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        val discSize = size - (PeerAvatarSize - PeerAvatarDiscSize)
        Box(
            modifier = Modifier
                .size(discSize)
                .background(discColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            AvatarInitial(name = name, color = initialColor, size = discSize)
        }

        val density = LocalDensity.current
        val markScale = (size / PeerAvatarSize).coerceAtMost(MAX_MARK_SCALE)
        CompositionLocalProvider(
            LocalDensity provides Density(density.density * markScale, density.fontScale)
        ) {
            PaperReveal(badge, Modifier.align(Alignment.BottomEnd), PaperRevealStyle.Overlay) { shown ->
                AvatarMark(size = PeerAvatarBadgeSize) { shown() }
            }

            PaperReveal(
                value = isFavorite.takeIf { isFavorite || theyFavoritedUs },
                modifier = Modifier.align(Alignment.TopEnd),
                style = PaperRevealStyle.Overlay
            ) { isFilled ->
                AvatarMark(size = PeerAvatarStarSize) {
                    Icon(
                        painter = painterResource(
                            if (isFilled) R.drawable.ic_spec_star_filled else R.drawable.ic_spec_star
                        ),
                        contentDescription = stringResource(
                            if (isFilled) R.string.cd_favorite else R.string.cd_favorited_you
                        ),
                        modifier = Modifier.size(11.dp),
                        tint = starTint
                    )
                }
            }

            PaperReveal(isVerified, Modifier.align(Alignment.TopStart), PaperRevealStyle.Overlay) {
                AvatarMark(size = PeerAvatarVerifiedSize) {
                    Icon(
                        imageVector = Icons.Filled.Verified,
                        contentDescription = stringResource(R.string.fingerprint_verified_label),
                        modifier = Modifier.size(13.dp),
                        tint = verifiedTint
                    )
                }
            }
        }
    }
}

/** Your own avatar: a plain disc in the orange that marks you everywhere, without status marks. */
@Composable
internal fun OwnAvatar(name: String, size: Dp, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = modifier
            .size(size)
            .background(avatarWash(palette.accentOrange, palette), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        AvatarInitial(name = name, color = palette.accentOrange, size = size)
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
    size: Dp = PeerAvatarDiscSize
) {
    PaperSwap(
        state = members.take(MOSAIC_MEMBERS).takeIf { it.size >= 2 },
        modifier = modifier.size(size),
        // Another palette recolours the same faces, which is no reason to fade.
        contentKey = { faces -> faces?.map(AvatarMember::name) }
    ) { faces ->
        if (faces != null) GroupMosaic(faces, size) else GroupInitial(name, color, size)
    }
}

@Composable
private fun GroupInitial(name: String, color: Color, size: Dp) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .background(avatarWash(color, palette), GroupAvatarShape),
        contentAlignment = Alignment.Center
    ) {
        if (name.isBlank()) {
            Icon(
                imageVector = PaperIcons.Users,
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
private fun GroupMosaic(members: List<AvatarMember>, size: Dp) {
    val palette = LocalPaperPalette.current
    val gap = size / 24
    Column(
        modifier = Modifier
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
                            .background(avatarWash(member.color, palette)),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarInitial(member.name, member.color, size * 0.6f)
                    }
                }
            }
        }
    }
}

/** An identity colour thinned to a wash on the card. */
internal fun avatarWash(color: Color, palette: PaperPalette): Color =
    color.copy(alpha = if (palette.isDark) 0.24f else 0.14f).compositeOver(palette.card)

@Composable
private fun AvatarInitial(name: String, color: Color, size: Dp) {
    val initial = remember(name) { avatarInitial(name) }
    // Tied to the disc rather than to the font scale, which would push it out of the avatar.
    val fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }
    Text(
        text = initial,
        style = MaterialTheme.typography.titleMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = fontSize,
            lineHeight = fontSize
        ),
        color = color,
        maxLines = 1,
        // A picture, not text: the name stands next to it.
        modifier = Modifier.clearAndSetSemantics {}
    )
}

/**
 * Who stands for a group in its avatar. We come last, because the others tell more about which
 * group it is, and in the orange that marks us everywhere else.
 */
internal fun groupAvatarMembers(
    members: List<GroupMember>,
    myFingerprint: String,
    palette: PaperPalette
): List<AvatarMember> {
    val (own, others) = members.partition { it.fingerprint == myFingerprint }
    return others.map { AvatarMember(it.nickname, groupMemberColor(it.fingerprint, palette)) } +
        own.map { AvatarMember(it.nickname, palette.accentOrange) }
}

/** The colour a member has in the group's chat. */
internal fun groupMemberColor(fingerprint: String, palette: PaperPalette): Color =
    colorForPeer(PeerIdentity.fingerprint(fingerprint), palette)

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

/** A small card-coloured button that holds one status glyph on the edge of an avatar. */
@Composable
private fun AvatarMark(
    size: Dp,
    content: @Composable BoxScope.() -> Unit
) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .background(palette.card, CircleShape)
            .then(
                if (palette.isDark) Modifier.border(1.dp, palette.hairline, CircleShape) else Modifier
            ),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/**
 * Unread count on a conversation, peer or channel: a small orange pill (orange is reserved for
 * things addressed to you), or a plain sunken one when [isQuiet], for muted ones. Scales and fades in and out so a badge appearing while the sheet is
 * open is noticed, and one clearing does not just blink away.
 *
 * In a row, [gap] is its distance to what stands before it: the text there then makes room for both
 * over time. Without one it lies on top of something and moves nothing.
 */
@Composable
internal fun PeerUnreadBadge(
    count: Int,
    modifier: Modifier = Modifier,
    isQuiet: Boolean = false,
    gap: Dp? = null
) {
    val palette = LocalPaperPalette.current
    // It leaves with the count it had, not with a zero.
    val held = remember { intArrayOf(count) }
    if (count > 0) held[0] = count
    val shown = if (count > 0) count else held[0]
    // The outer edge of the row; these animations do not mirror a relative one.
    val edge = if (LocalLayoutDirection.current == LayoutDirection.Rtl) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight
    AnimatedVisibility(
        visible = count > 0,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
            scaleIn(
                initialScale = 0.5f,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
            ) +
            if (gap == null) EnterTransition.None else expandIn(
                tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                expandFrom = edge,
                clip = false
            ) { IntSize(0, it.height) },
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
            scaleOut(
                targetScale = 0.5f,
                animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)
            ) +
            if (gap == null) ExitTransition.None else shrinkOut(
                tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                shrinkTowards = edge,
                clip = false
            ) { IntSize(0, it.height) },
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .padding(start = gap ?: 0.dp)
                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                .background(if (isQuiet) palette.sunken else palette.accentOrange, PaperShapes.Pill)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedCountLabel(
                count = shown,
                text = if (shown > 99) "99+" else shown.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontFamily = BitchatFontFamily,
                color = if (isQuiet) palette.inkMuted else palette.onAccentOrange
            )
        }
    }
}

/**
 * A whispered presence line under a name: a status dot and a mono label (`DIRECT BLUETOOTH`).
 *
 * Purely visual. The same facts are announced by the avatar badge or the row description, so this
 * line is hidden from accessibility services to avoid reading them twice.
 */
@Composable
internal fun PeerPresenceLabel(
    text: String,
    dotColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.clearAndSetSemantics { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PaperDot(color = dotColor, size = 6.dp)
        MonoLabel(text = text)
    }
}
