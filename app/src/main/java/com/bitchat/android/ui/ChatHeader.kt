package com.bitchat.android.ui

import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.ui.text.TextStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.PaperSansFamily
import com.bitchat.android.ui.theme.PaperType
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.ui.theme.BitchatFontFamily
import androidx.annotation.DrawableRes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.RowScope
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.QuickTapSlop
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.IslandTarget
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.placefeed.PlaceSubtitle
import com.bitchat.android.ui.placefeed.placeOf
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Header components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

/** Height of the chat top bar: the one all pages use, so 44.dp tap targets fit properly. */
val ChatHeaderHeight = PageHeaderHeight

/**
 * The single visible glyph size used by every icon in the top bar.
 *
 * The Figma header pairs 16 px icons with compact labels. At our 17sp header scale, 19dp preserves
 * that icon-to-cap-height relationship without affecting the surrounding 44dp touch targets.
 */
internal val HeaderIconSize = 19.dp

/**
 * Text size for the top bar's titles.
 *
 * A step up from the 15.sp body scale. The bar is the app's primary status readout and was
 * noticeably harder to read than the messages below it; the extra point costs nothing because
 * the bar's height is driven by [HeaderTapTarget], not by the text.
 */
private val HeaderTextSize = 17.sp

/** Header titles: sans, semibold. Names come in any script, so no letter spacing. */
private val HeaderTitleStyle = TextStyle(
    fontFamily = PaperSansFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = HeaderTextSize,
    lineHeight = 22.sp,
)

/** Counts in the header cluster: machine values, so mono. */
private val HeaderCountStyle = TextStyle(
    fontFamily = BitchatFontFamily,
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    lineHeight = 16.sp,
)

/** Minimum tap target for every interactive element in the header. */
private val HeaderTapTarget = 44.dp

/** What a [BackButton] takes too. */
private val HeaderButtonTarget = 48.dp

/** Between a title's mark and its name. */
private val HeaderGlyphGap = 8.dp

/** Around a title, inside its tap target. */
private val HeaderTitleInset = 6.dp

/** Corner radius for the header's tappable label+icon clusters. */
private val HeaderClusterShape = RoundedCornerShape(8.dp)

/**
 * Edge insets for the bar.
 *
 * Asymmetric because the leading glyph sits in a 44.dp tap target whose padding already supplies
 * some optical inset, while the trailing action's does the same on the other side.
 */
internal val HeaderInsetStart = 12.dp
internal val HeaderInsetEnd = 8.dp

/**
 * A header action: the paper disc of [BackButton] and every other header button, for content that
 * is more than a single glyph.
 */
@Composable
private fun HeaderIconButton(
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
 * Tor health for location-channel header glyphs.
 *
 * Status colours are heavily muted (blended into [normal]) so they read as a soft signal
 * rather than an alarm. Connecting / not-yet-running also drives the progress arc.
 */
internal data class TorConnectionVisual(
    val tint: Color,
    /** True while Tor is enabled but not connected — drives the progress arc. */
    val isProgress: Boolean,
)

@Composable
internal fun rememberTorConnectionVisual(normal: Color): TorConnectionVisual {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme
    val torStatus by remember { ArtiTorManager.getInstance() }.statusFlow.collectAsState()

    // ~28% of the loud accent mixed into the base tint keeps the hue without intensity.
    val mutedConnecting = lerp(normal, palette.accentOrange, 0.28f)
    val mutedFailed = lerp(normal, colorScheme.error, 0.30f)

    val target = when {
        torStatus.mode == TorMode.OFF -> TorConnectionVisual(normal, isProgress = false)
        torStatus.isConnected -> TorConnectionVisual(normal, isProgress = false)
        torStatus.running && torStatus.state != ArtiTorManager.TorState.ERROR ->
            TorConnectionVisual(mutedConnecting, isProgress = true)
        else -> TorConnectionVisual(mutedFailed, isProgress = true)
    }

    val animatedTint by animatePaperColorAsState(
        targetValue = target.tint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "torConnectionTint"
    )
    return TorConnectionVisual(tint = animatedTint, isProgress = target.isProgress)
}

/**
 * Header glyph with a connection state. While [isProgress] the glyph breathes softly inside a thin
 * turning arc; the arc is drawn past the icon's bounds, so layout never shifts. Its strength
 * cross-fades, so starting and stopping never pops.
 */
@Composable
internal fun TorAwareHeaderIcon(
    imageVector: ImageVector,
    tint: Color,
    isProgress: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) = TorAwareHeaderIcon(
    painter = rememberVectorPainter(imageVector),
    tint = tint,
    isProgress = isProgress,
    contentDescription = contentDescription,
    modifier = modifier,
)

/** Painter-resource counterpart used by the extracted Figma SVG family. */
@Composable
internal fun TorAwareHeaderIcon(
    painter: Painter,
    tint: Color,
    isProgress: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val progressFade by animateFloatAsState(
        targetValue = if (isProgress) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "headerProgressFade"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(HeaderIconSize)
    ) {
        val glyphAlpha = if (progressFade > 0.01f) {
            val transition = rememberInfiniteTransition(label = "headerProgress")
            val turn = transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 1600, easing = LinearEasing)),
                label = "headerProgressTurn"
            )
            val breath = transition.animateFloat(
                initialValue = 0.6f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "headerProgressBreath"
            )
            Canvas(
                Modifier
                    .requiredSize(HeaderIconSize + 12.dp)
                    .graphicsLayer {
                        rotationZ = turn.value
                        alpha = progressFade
                    }
            ) {
                val stroke = 1.5.dp.toPx()
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            breath
        } else {
            null
        }
        Icon(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier
                .size(HeaderIconSize)
                .graphicsLayer {
                    // Idle = solid; in progress = breathing opacity, lerped by [progressFade].
                    alpha = 1f - progressFade * (1f - (glyphAlpha?.value ?: 1f))
                },
            tint = tint
        )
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


@Composable
fun ChatHeaderContent(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    onBackClick: () -> Unit,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit,
    onPeopleClick: () -> Unit,
    onGamesClick: (() -> Unit)? = null,
    gamesHasBadge: Boolean = false
) {
    PaperSwap(currentChannel) { channel ->
        if (channel != null) {
            ChannelHeader(
                channel = channel,
                onBackClick = onBackClick,
                onMessagesClick = onMessagesClick,
                viewModel = viewModel
            )
        } else {
            MainHeader(
                nickname = nickname,
                onProfileClick = onProfileClick,
                avatarTaps = avatarTaps,
                onMessagesClick = onMessagesClick,
                onLocationChannelsClick = onLocationChannelsClick,
                onPeopleClick = onPeopleClick,
                onGamesClick = onGamesClick,
                gamesHasBadge = gamesHasBadge,
                viewModel = viewModel
            )
        }
    }
}



@Composable
private fun ChannelHeader(
    channel: String,
    onBackClick: () -> Unit,
    onMessagesClick: () -> Unit,
    viewModel: ChatViewModel
) {
    // Classic #channels open full screen like private chats, so they use a leading BackButton.
    ConversationHeader(
        navigation = { BackButton(onClick = onBackClick, modifier = Modifier.padding(end = 2.dp)) },
        leading = {
            Icon(
                imageVector = PaperIcons.Hash,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = LocalPaperPalette.current.ink
            )
        },
        hasLeadingGlyph = true,
        // The mark in front of it is its `#`.
        title = channel.removePrefix("#"),
        actions = {
            PaperIsland { MessagesAction(mark = rememberMessagesMark(viewModel), onClick = onMessagesClick) }
        }
    )
}

/**
 * Where you are, who is there and who wrote to you: your avatar, the current channel, and an island
 * with the people and your messages. The avatar opens the profile at once; two more quick taps on
 * the same spot start the emergency wipe ([QuickTaps]).
 */
@Composable
private fun MainHeader(
    nickname: String,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onMessagesClick: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    onPeopleClick: () -> Unit,
    onGamesClick: (() -> Unit)? = null,
    gamesHasBadge: Boolean = false,
    viewModel: ChatViewModel
) {
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val place = rememberPlace(selectedChannel)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Taller only where large text needs it for the place under the geohash.
            .heightIn(min = ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AvatarButton(nickname = nickname, taps = avatarTaps, onClick = onProfileClick)
        // The channel is measured last, so its name yields before the island moves.
        Box(modifier = Modifier.weight(1f)) {
            ChannelButton(place = place, onClick = onLocationChannelsClick)
        }
        if (place == null && onGamesClick != null) {
            GamesHeaderButton(hasBadge = gamesHasBadge, onClick = onGamesClick)
            Spacer(Modifier.width(4.dp))
        }
        HeaderIsland(
            people = rememberHeaderPeople(viewModel, isLocationChannel = place != null),
            mark = rememberMessagesMark(viewModel),
            onPeopleClick = onPeopleClick,
            onMessagesClick = onMessagesClick
        )
    }
}

@Composable
private fun GamesHeaderButton(hasBadge: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    HeaderIconButton(
        onClick = onClick,
        contentDescription = "Open Games"
    ) {
        Box {
            Icon(
                imageVector = PaperIcons.Gamepad,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = if (hasBadge) palette.accentGreen else palette.ink
            )
            PaperReveal(
                visible = hasBadge,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp),
                style = PaperRevealStyle.Overlay
            ) { PaperDot(color = palette.accentGreen, size = 7.dp) }
        }
    }
}

@Composable
private fun AvatarButton(nickname: String, taps: QuickTaps, onClick: () -> Unit) {
    val label = stringResource(R.string.profile_title)
    val slop = with(LocalDensity.current) { QuickTapSlop.toPx() }
    // A plain holder: where the button is only matters once it is tapped.
    val spot = remember { arrayOf(Rect.Zero) }
    Box(
        modifier = Modifier
            .size(HeaderTapTarget)
            .onGloballyPositioned { spot[0] = it.boundsInRoot() }
            .pressScaleClickable(
                onClick = {
                    taps.start(spot[0].inflate(slop), SystemClock.uptimeMillis())
                    onClick()
                },
                role = Role.Button
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        OwnAvatar(name = nickname, size = 32.dp)
    }
}

/** Who can read what is written in the current channel, without us. */
internal data class HeaderPeople(
    val here: Int,
    /** On another mesh, reached over the bridge. */
    val acrossTheBridge: Int = 0
) {
    val total: Int get() = here + acrossTheBridge
}

@Composable
private fun rememberHeaderPeople(viewModel: ChatViewModel, isLocationChannel: Boolean): HeaderPeople {
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    return if (isLocationChannel) {
        HeaderPeople(here = geohashPeople.size)
    } else {
        HeaderPeople(
            here = connectedPeers.count { it != viewModel.myPeerID },
            acrossTheBridge = bridgeUiState.participants.size
        )
    }
}

/** The people of the current channel and our messages, side by side on one surface. */
@Composable
internal fun HeaderIsland(
    people: HeaderPeople,
    mark: MessagesMark,
    onPeopleClick: () -> Unit,
    onMessagesClick: () -> Unit
) {
    PaperIsland {
        PeopleAction(people = people, onClick = onPeopleClick)
        MessagesAction(mark = mark, onClick = onMessagesClick)
    }
}

/** The walkie-talkie and the crew radar of a group, side by side on one surface. */
@Composable
internal fun GroupHeaderIsland(
    /** Someone in the group asks for help. */
    isAlerting: Boolean,
    onWalkieTalkieClick: () -> Unit,
    onCrewRadarClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PaperIsland(modifier) {
        PaperIslandAction(
            icon = PaperIcons.Radio,
            contentDescription = stringResource(R.string.cd_open_walkie),
            onClick = onWalkieTalkieClick
        )
        CrewRadarAction(isAlerting = isAlerting, onClick = onCrewRadarClick)
    }
}

/** Red with a dot while someone asks for help. */
@Composable
private fun CrewRadarAction(isAlerting: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val description = stringResource(R.string.cd_crew_radar)
    val tint by animatePaperColorAsState(
        if (isAlerting) palette.accentRed else palette.ink,
        tween(BitchatMotion.STANDARD_MS),
        "crewRadarTint"
    )
    Box(
        modifier = Modifier
            .size(IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box {
            Icon(
                imageVector = PaperIcons.Radar,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = tint
            )
            PaperReveal(
                visible = isAlerting,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp),
                style = PaperRevealStyle.Overlay
            ) { PaperDot(color = palette.accentRed, size = 7.dp) }
        }
    }
}

/** How many people are here, and after a `+` in the colour of the bridge how many are across it. */
@Composable
private fun PeopleAction(people: HeaderPeople, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val tint by animatePaperColorAsState(
        targetValue = if (people.here > 0) palette.accentGreen else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "peopleTint"
    )
    val count = pluralStringResource(R.plurals.people_count, people.total, people.total)
    val description = if (people.acrossTheBridge > 0) {
        "$count, ${stringResource(R.string.cd_bridged_peers, people.acrossTheBridge)}"
    } else {
        count
    }
    Row(
        modifier = Modifier
            .height(IslandTarget)
            .widthIn(min = IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .clearAndSetSemantics { contentDescription = description }
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = PaperIcons.Users,
            contentDescription = null,
            modifier = Modifier.size(HeaderIconSize),
            tint = tint
        )
        // The gap before the second count belongs to it, to come and go with it.
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedCount(count = people.here, style = HeaderCountStyle, color = tint)
            PaperReveal(
                people.acrossTheBridge.takeIf { it > 0 },
                style = PaperRevealStyle.Inline
            ) { count ->
                AnimatedCount(
                    count = count,
                    modifier = Modifier.padding(start = 6.dp),
                    style = HeaderCountStyle,
                    color = palette.accentPurple,
                    prefix = "+"
                )
            }
        }
    }
}

/** What waits behind the messages button. */
internal enum class MessagesMark { NONE, UNREAD, ALERT }

/**
 * Someone asking for help in a group outranks everything until it ends, also in a muted group.
 * Apart from that muted conversations stay quiet.
 */
internal fun messagesMark(
    conversations: List<ConversationSummary>,
    joinedChannels: Set<String>,
    unreadChannelMessages: Map<String, Int>
): MessagesMark = when {
    conversations.any { it.crewAlerts.isNotEmpty() } -> MessagesMark.ALERT
    conversations.any { !it.isMuted && (it.unreadCount > 0 || it.isNewGroup) } ||
        joinedChannels.any { (unreadChannelMessages[it] ?: 0) > 0 } -> MessagesMark.UNREAD
    else -> MessagesMark.NONE
}

@Composable
private fun rememberMessagesMark(viewModel: ChatViewModel): MessagesMark {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    return messagesMark(conversations, joinedChannels, unreadChannelMessages)
}

@Composable
private fun MessagesAction(mark: MessagesMark, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val description = stringResource(
        when (mark) {
            MessagesMark.ALERT -> R.string.cd_messages_alert
            MessagesMark.UNREAD -> R.string.cd_messages_unread
            MessagesMark.NONE -> R.string.messages_title
        }
    )
    Box(
        modifier = Modifier
            .size(IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box {
            Icon(
                imageVector = PaperIcons.MessagesSquare,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.ink
            )
            // The ring in the colour of the island keeps the dot apart from the strokes it sits on.
            androidx.compose.animation.AnimatedVisibility(
                visible = mark == MessagesMark.UNREAD,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(tween(BitchatMotion.STANDARD_MS)),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(tween(BitchatMotion.QUICK_MS)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(palette.card, CircleShape)
                        .padding(2.dp)
                        .background(palette.accentOrange, CircleShape)
                )
            }
            PaperReveal(
                visible = mark == MessagesMark.ALERT,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-7).dp),
                style = PaperRevealStyle.Overlay
            ) { AlertMark() }
        }
    }
}

/** Bigger than the unread dot and with a `!`, so that it is not only the colour that differs. */
@Composable
private fun AlertMark() {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(palette.card, CircleShape)
            .padding(2.dp)
            .background(palette.accentRed, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(width = 2.dp, height = 8.dp)) {
            val stroke = size.width
            drawLine(
                color = palette.onAccentRed,
                start = Offset(stroke / 2, stroke / 2),
                end = Offset(stroke / 2, size.height * 0.55f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawCircle(palette.onAccentRed, radius = stroke / 2, center = Offset(stroke / 2, size.height - stroke / 2))
        }
    }
}

/** Geohashes in the header are machine values, so mono. */
private val HeaderGeohashStyle = PaperType.monoValue.copy(
    fontWeight = FontWeight.SemiBold,
    fontSize = 16.sp,
    lineHeight = 22.sp,
    // `#u4pr` reads left to right in every language.
    textDirection = TextDirection.Ltr,
)

/** The place behind [channel], with its name if that is known. Null for the mesh. */
@Composable
private fun rememberPlace(channel: ChannelID?): PlaceFeedTarget? {
    val context = LocalContext.current
    val locationManager = remember(context) { LocationChannelManager.getInstance(context) }
    val locationNames by locationManager.locationNames.collectAsStateWithLifecycle()
    val bookmarkNames by remember(context) { GeohashBookmarksStore.getInstance(context) }
        .bookmarkNames.collectAsStateWithLifecycle()
    return remember(channel, locationNames, bookmarkNames) {
        (channel as? ChannelID.Location)?.let {
            placeOf(it.channel, locationManager, locationNames, bookmarkNames)
        }
    }
}

/** The current channel, the mesh where [place] is null. Opens the list of channels. */
@Composable
internal fun ChannelButton(place: PlaceFeedTarget?, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(
                onClick = onClick,
                onClickLabel = stringResource(R.string.cd_open_location_channels),
                role = Role.Button
            )
            .heightIn(min = HeaderTapTarget)
            .padding(horizontal = HeaderTitleInset)
    ) {
        PaperSwap(
            state = place,
            alignment = Alignment.CenterStart,
            contentKey = { it?.geohash }
        ) { shown -> ChannelName(shown) }
    }
}

/** The mark and name of the mesh or of a location channel, whose [place] stands below it as in Place Feed. */
@Composable
private fun ChannelName(place: PlaceFeedTarget?) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HeaderGlyphGap)
    ) {
        if (place != null) {
            // Location channels run over the internet, so their globe carries the state of Tor.
            val torVisual = rememberTorConnectionVisual(normal = palette.ink)
            TorAwareHeaderIcon(
                imageVector = PaperIcons.Globe,
                tint = torVisual.tint,
                isProgress = torVisual.isProgress,
                contentDescription = null
            )
        } else {
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.ink
            )
        }
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (place != null) "#${place.geohash}" else stringResource(R.string.section_nearby),
                    style = if (place != null) HeaderGeohashStyle else HeaderTitleStyle,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Right after the name, as in Place Feed: there are others to choose from.
                Icon(
                    imageVector = PaperIcons.ChevronDown,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(18.dp)
                )
            }
            // The name is looked up, so it can arrive while the channel is open.
            PaperReveal(place?.locationName?.takeIf { it.isNotBlank() }) { name -> PlaceSubtitle(name) }
        }
    }
}
