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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.bitchat.android.util.RtlBidiHelper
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
import androidx.compose.ui.platform.LocalDensity
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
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
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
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
                Box(modifier = Modifier.size(HeaderTapTarget), contentAlignment = Alignment.Center) {
                    leading()
                }
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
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

/** A bare glyph for the leading slot of a [ConversationHeader]. */
@Composable
fun HeaderGlyph(@DrawableRes iconRes: Int, tint: Color) {
    Icon(
        painter = painterResource(iconRes),
        contentDescription = null,
        modifier = Modifier.size(HeaderIconSize),
        tint = tint
    )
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
    onLocationChannelsClick: () -> Unit
) {
    PaperSwap(currentChannel) { channel ->
        if (channel != null) {
            ChannelHeader(
                channel = channel,
                onBackClick = onBackClick,
                onTitleClick = onMessagesClick
            )
        } else {
            MainHeader(
                nickname = nickname,
                onProfileClick = onProfileClick,
                avatarTaps = avatarTaps,
                onMessagesClick = onMessagesClick,
                onLocationChannelsClick = onLocationChannelsClick,
                viewModel = viewModel
            )
        }
    }
}



@Composable
private fun ChannelHeader(
    channel: String,
    onBackClick: () -> Unit,
    onTitleClick: () -> Unit
) {
    // Classic #channels open full screen like private chats, so they use a leading BackButton.
    ConversationHeader(
        navigation = { BackButton(onClick = onBackClick, modifier = Modifier.padding(end = 2.dp)) },
        leading = { HeaderGlyph(R.drawable.ic_spec_chat_bubbles, LocalPaperPalette.current.ink) },
        title = RtlBidiHelper.isolateLtr("#${channel.removePrefix("#")}"),
        onTitleClick = onTitleClick,
        onTitleClickLabel = stringResource(R.string.messages_title)
    )
}

/**
 * Where you are and who wrote to you: your avatar, the current channel with its people count, and
 * your messages. The avatar opens the profile at once; two more quick taps on the same spot start
 * the emergency wipe ([QuickTaps]).
 */
@Composable
private fun MainHeader(
    nickname: String,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onMessagesClick: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    viewModel: ChatViewModel
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AvatarButton(nickname = nickname, taps = avatarTaps, onClick = onProfileClick)
        // The channel is measured last, so its name yields before the messages button moves.
        Box(modifier = Modifier.weight(1f)) {
            ChannelButton(viewModel = viewModel, onClick = onLocationChannelsClick)
        }
        MessagesButton(
            mark = messagesMark(conversations, joinedChannels, unreadChannelMessages),
            onClick = onMessagesClick
        )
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
private fun MessagesButton(mark: MessagesMark, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val description = stringResource(
        when (mark) {
            MessagesMark.ALERT -> R.string.cd_messages_alert
            MessagesMark.UNREAD -> R.string.cd_messages_unread
            MessagesMark.NONE -> R.string.messages_title
        }
    )
    HeaderIconButton(onClick = onClick, contentDescription = description) {
        Box {
            Icon(
                imageVector = PaperIcons.MessagesSquare,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.ink
            )
            // The ring of paper keeps the dot apart from the strokes it sits on.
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
                        .background(palette.paper, CircleShape)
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
            .background(palette.paper, CircleShape)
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

/** The current channel and how many people are in it. Opens the list of channels. */
@Composable
private fun ChannelButton(viewModel: ChatViewModel, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()

    val geohash = (selectedChannel as? com.bitchat.android.geohash.ChannelID.Location)?.channel?.geohash
    val peopleCount = if (geohash != null) {
        geohashPeople.size
    } else {
        connectedPeers.count { it != viewModel.myPeerID }
    }
    val bridgedCount = if (geohash != null) 0 else bridgeUiState.participants.size
    val peopleTint by animatePaperColorAsState(
        targetValue = if (peopleCount > 0) palette.accentGreen else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "peopleTint"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(
                onClick = onClick,
                onClickLabel = stringResource(R.string.cd_open_location_channels),
                role = Role.Button
            )
            .height(HeaderTapTarget)
            .padding(horizontal = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f, fill = false)
        ) {
            PaperSwap(
                state = geohash,
                modifier = Modifier.weight(1f, fill = false),
                alignment = Alignment.CenterStart
            ) { shown -> ChannelName(shown) }
            // Right after the name, as in Place Feed: there are others to choose from.
            Icon(
                imageVector = PaperIcons.ChevronDown,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_people),
                contentDescription = stringResource(
                    if (geohash != null) R.string.cd_geohash_participants else R.string.cd_connected_peers
                ),
                modifier = Modifier.padding(end = 5.dp).size(16.dp),
                tint = peopleTint
            )
            AnimatedCount(count = peopleCount, style = HeaderCountStyle, color = peopleTint)
            PaperReveal(bridgedCount.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
                Row(
                    modifier = Modifier.padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = PaperIcons.Mesh,
                        contentDescription = stringResource(R.string.cd_bridged_peers, count),
                        modifier = Modifier.size(15.dp),
                        tint = palette.accentPurple
                    )
                    AnimatedCount(count = count, style = HeaderCountStyle, color = palette.accentPurple)
                }
            }
        }
    }
}

/** The mark and name of a location channel, or of the mesh where [geohash] is null. */
@Composable
private fun ChannelName(geohash: String?) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (geohash != null) {
            // Location channels run over the internet, so their globe carries the state of Tor.
            val torVisual = rememberTorConnectionVisual(normal = palette.ink)
            TorAwareHeaderIcon(
                painter = painterResource(R.drawable.ic_spec_globe),
                tint = torVisual.tint,
                isProgress = torVisual.isProgress,
                contentDescription = null
            )
        } else {
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.accentGreen
            )
        }
        Text(
            text = if (geohash != null) "#$geohash" else stringResource(R.string.section_nearby),
            style = if (geohash != null) HeaderGeohashStyle else HeaderTitleStyle,
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
