package com.bitchat.android.ui.composer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.Path
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.ComposerIconSize
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.ui.people.isEstablishedSession
import com.bitchat.android.ui.people.isFailedSession
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import kotlinx.coroutines.delay

/** Who gets what is typed, and how far it goes. Every kind of message field has one. */
internal enum class ReachKind {
    /** Everyone on the mesh around us. */
    Nearby,

    /** Everyone nearby, and beyond over the mesh bridge. */
    Bridged,
    LocationChannel,

    /** A classic #channel, which the bridge does not carry. */
    Channel,
    PersonNearby,
    PersonOverInternet,

    /** Not reachable at all: the message waits. */
    PersonAway,

    /** The secure session failed, so the message waits. */
    PersonUnprotected,
    Group,
    PlacePost,
    PlaceReply,
    Notice,
    UrgentNotice;

    /** Everyone on the internet can read it, which is what the solid purple disc stands for. */
    val isPublicOnInternet: Boolean
        get() = this == Bridged || this == LocationChannel || this == PlacePost || this == PlaceReply

    val isAlert: Boolean get() = this == PersonUnprotected || this == UrgentNotice

    /** Kinds that share a glyph keep it when one turns into the other. */
    internal val glyph: ReachGlyph
        get() = when (this) {
            Nearby -> ReachGlyph.RadioTower
            Bridged -> ReachGlyph.Mesh
            LocationChannel -> ReachGlyph.Globe
            Channel -> ReachGlyph.Hash
            PersonNearby, PersonOverInternet, PersonUnprotected -> ReachGlyph.Padlock
            PersonAway -> ReachGlyph.Clock
            Group -> ReachGlyph.Users
            PlacePost -> ReachGlyph.PlaceFeed
            PlaceReply -> ReachGlyph.Reply
            Notice, UrgentNotice -> ReachGlyph.Megaphone
        }
}

internal enum class ReachGlyph { RadioTower, Mesh, Globe, Hash, Padlock, Clock, Users, PlaceFeed, Reply, Megaphone }

/** [kind] with the words that its button shows on a tap and speaks: who, and how. */
@Immutable
internal data class ComposerReach(
    val kind: ReachKind,
    val title: String,
    val detail: String? = null
)

/**
 * How a private message to one person goes, as `MessageRouter` routes it: over the mesh only once the
 * secure session stands, and until then over Nostr if that works right now ([canFallBackToNostr]).
 */
internal fun personReach(
    isConnected: Boolean,
    isReachedOverNostr: Boolean,
    sessionState: String?,
    canFallBackToNostr: Boolean
): ReachKind = when {
    isReachedOverNostr -> ReachKind.PersonOverInternet
    canFallBackToNostr && !(isConnected && isEstablishedSession(sessionState)) -> ReachKind.PersonOverInternet
    isFailedSession(sessionState) -> ReachKind.PersonUnprotected
    isConnected -> ReachKind.PersonNearby
    else -> ReachKind.PersonAway
}

/**
 * [reach], except that the way back from the internet to the mesh has to last a moment first.
 * Someone at the edge of radio range would make the button flicker, and until then it is better to
 * name the longer way than one that is too short. Everything else shows at once.
 */
@Composable
internal fun rememberSteadyReach(conversation: String, reach: ComposerReach): ComposerReach {
    var shown by remember(conversation) { mutableStateOf(reach) }
    val isHeld = shown.kind == ReachKind.PersonOverInternet && reach.kind == ReachKind.PersonNearby
    if (!isHeld && shown != reach) shown = reach
    LaunchedEffect(conversation, isHeld, reach) {
        if (isHeld) {
            delay(SteadyMs)
            shown = reach
        }
    }
    return shown
}

private const val SteadyMs = 1_000L

/**
 * The disc at the start of a message field: who gets the message and how far it goes. Solid purple
 * is public on the internet, a purple padlock private over it, grey stays nearby or in the group,
 * and red needs attention. An icon alone cannot explain that, so a tap says it in words. In the
 * nearby chat with the bridge on, the same tap offers the choice ([onNearbyOnlyChange]).
 */
@Composable
internal fun ComposerReachButton(
    reach: ComposerReach,
    modifier: Modifier = Modifier,
    onNearbyOnlyChange: ((Boolean) -> Unit)? = null
) {
    val palette = LocalPaperPalette.current
    val kind = reach.kind
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var isMenuOpen by remember { mutableStateOf(false) }
    val description = when {
        kind == ReachKind.Bridged -> stringResource(R.string.cd_bridge_scope_bridged)
        kind == ReachKind.Nearby -> stringResource(R.string.cd_bridge_scope_nearby_only)
        else -> listOfNotNull(reach.title, reach.detail).joinToString(", ")
    }
    Box(modifier) {
        ComposerActionSurface(
            isActive = kind.isPublicOnInternet || kind.isAlert,
            isPressed = isPressed,
            activeColor = if (kind.isAlert) palette.accentRed else palette.accentPurple,
            restingColor = palette.sunken,
            contentDescription = description,
            modifier = Modifier
                .clickable(
                    interactionSource = interactionSource,
                    // The disc dips under the finger, like every other button in the composer.
                    indication = null,
                    role = Role.Button
                ) { isMenuOpen = true }
                .then(
                    // Losing the secure session is worth saying. The other changes come and go.
                    if (kind == ReachKind.PersonUnprotected) {
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    } else Modifier
                )
        ) { ReachIcon(kind) }
        if (onNearbyOnlyChange != null && (kind == ReachKind.Nearby || kind == ReachKind.Bridged)) {
            val nearbyOnly = kind == ReachKind.Nearby
            PaperDropdownMenu(
                expanded = isMenuOpen,
                onDismissRequest = { isMenuOpen = false },
                actions = listOf(
                    PaperMenuAction(
                        title = stringResource(R.string.about_mesh_bridge_title),
                        description = stringResource(R.string.bridge_scope_bridged_hint),
                        icon = PaperIcons.Mesh,
                        isSelected = !nearbyOnly,
                        onClick = { onNearbyOnlyChange(false) }
                    ),
                    PaperMenuAction(
                        title = stringResource(R.string.bridge_scope_nearby_only),
                        icon = PaperIcons.RadioTower,
                        isSelected = nearbyOnly,
                        onClick = { onNearbyOnlyChange(true) }
                    )
                )
            )
        } else {
            PaperDropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                Column(Modifier.widthIn(max = 300.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(reach.title, style = MaterialTheme.typography.bodyLarge, color = palette.ink)
                    reach.detail?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
                    }
                }
            }
        }
    }
}

/**
 * The glyph. A new one springs in as the old one is almost gone, so the two never lie on top of
 * each other. A glyph that stays only changes its colour, and the padlock its shackle.
 */
@Composable
private fun ReachIcon(kind: ReachKind) {
    AnimatedContent(
        targetState = kind,
        contentKey = { it.glyph },
        contentAlignment = Alignment.Center,
        transitionSpec = {
            (
                fadeIn(tween(GlyphInMs, delayMillis = GlyphInDelayMs)) +
                    scaleIn(spring(dampingRatio = 0.62f, stiffness = 700f), initialScale = GlyphScale)
            ).togetherWith(
                fadeOut(tween(GlyphOutMs)) + scaleOut(tween(GlyphOutMs), targetScale = GlyphScale)
            ) using SizeTransform(clip = false)
        },
        label = "composerReach"
    ) { shown ->
        val palette = LocalPaperPalette.current
        // Of the kind it stands for: the glyph on its way out does not take the next one's colour.
        val tint by animatePaperColorAsState(
            targetValue = when {
                shown.isAlert -> palette.onAccentRed
                shown.isPublicOnInternet -> palette.onAccentPurple
                shown == ReachKind.PersonOverInternet -> palette.accentPurple
                else -> palette.inkMuted
            },
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "composerReachTint"
        )
        val size = Modifier.size(ComposerIconSize)
        when (shown.glyph) {
            ReachGlyph.Padlock -> Padlock(isOpen = shown == ReachKind.PersonUnprotected, tint = tint, modifier = size)
            ReachGlyph.PlaceFeed ->
                Icon(painterResource(R.drawable.ic_spec_place_feed), contentDescription = null, tint = tint, modifier = size)
            else -> Icon(shown.glyph.vector, contentDescription = null, tint = tint, modifier = size)
        }
    }
}

private val ReachGlyph.vector: ImageVector
    get() = when (this) {
        ReachGlyph.RadioTower -> PaperIcons.RadioTower
        ReachGlyph.Mesh -> PaperIcons.Mesh
        ReachGlyph.Globe -> PaperIcons.Globe
        ReachGlyph.Hash -> PaperIcons.Hash
        ReachGlyph.Clock -> PaperIcons.Clock
        ReachGlyph.Users -> PaperIcons.Users
        ReachGlyph.Reply -> PaperIcons.Reply
        ReachGlyph.Megaphone -> PaperIcons.Megaphone
        ReachGlyph.Padlock, ReachGlyph.PlaceFeed -> error("$name is drawn on its own")
    }

/** [PaperIcons.Lock], whose shackle springs loose: `LockOpen` is the same outline, cut short. */
@Composable
private fun Padlock(isOpen: Boolean, tint: Color, modifier: Modifier = Modifier) {
    val shackleEnd by animateFloatAsState(
        targetValue = if (isOpen) OpenShackleEnd else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 700f),
        label = "shackle"
    )
    val lock = PaperIcons.Lock
    val painter = rememberVectorPainter(
        defaultWidth = lock.defaultWidth,
        defaultHeight = lock.defaultHeight,
        viewportWidth = lock.viewportWidth,
        viewportHeight = lock.viewportHeight,
        autoMirror = false
    ) { _, _ ->
        lock.root.filterIsInstance<VectorPath>().forEachIndexed { index, path ->
            Path(
                pathData = path.pathData,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = path.strokeLineWidth,
                strokeLineCap = path.strokeLineCap,
                strokeLineJoin = path.strokeLineJoin,
                trimPathEnd = if (index == ShacklePath) shackleEnd.coerceAtMost(1f) else 1f
            )
        }
    }
    Icon(painter, contentDescription = null, tint = tint, modifier = modifier)
}

private const val ShacklePath = 1
private const val OpenShackleEnd = 0.79f
private const val GlyphScale = 0.6f
private const val GlyphOutMs = 90
private const val GlyphInMs = 100

/** When the old glyph is down to 40%. */
private const val GlyphInDelayMs = 54
