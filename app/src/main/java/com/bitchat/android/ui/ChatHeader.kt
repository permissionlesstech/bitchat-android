package com.bitchat.android.ui

import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.ui.text.TextStyle
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.PaperSansFamily
import com.bitchat.android.ui.theme.PaperType
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.ui.theme.BitchatFontFamily
import androidx.annotation.DrawableRes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.RowScope
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.BitChatBrandButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Header components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

/** Height of the chat top bar. Taller than the old 42.dp so 44.dp tap targets fit properly. */
val ChatHeaderHeight = 52.dp

/**
 * The single visible glyph size used by every icon in the top bar.
 *
 * The Figma header pairs 16 px icons with compact labels. At our 17sp header scale, 19dp preserves
 * that icon-to-cap-height relationship without affecting the surrounding 44dp touch targets.
 */
internal val HeaderIconSize = 19.dp

/**
 * Text size for the top bar's labels: nickname, channel name, peer count.
 *
 * A step up from the 15.sp body scale. The bar is the app's primary status readout and was
 * noticeably harder to read than the messages below it; the extra point costs nothing because
 * the bar's height is driven by [HeaderTapTarget], not by the text.
 */
private val HeaderTextSize = 17.sp

/** Header titles and the nickname: sans, semibold. Names come in any script, so no letter spacing. */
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

internal enum class HeaderCrowdingMode {
    Full,
    HideJoinedChannelCount,
    IconOnlyLocationChannel,
}

/** Width a long nickname may claim before the action pill gives up its text labels for it. */
private val HeaderNicknameReserve = 120.dp

/** Everything in the main header that never yields: insets, brand mark, `/@`, and the gap. */
private val HeaderFixedWidth = 96.dp

/**
 * How much of the action pill's text to show. Narrow screens and large fonts drop it outright;
 * otherwise the joined count goes first and then the channel label, until the nickname has room.
 * The widths are measured text: [actionsWidth] is the pill without the two optional labels.
 */
internal fun headerCrowdingMode(
    availableWidth: Dp,
    fontScale: Float = 1f,
    nicknameWidth: Dp = 0.dp,
    actionsWidth: Dp = 0.dp,
    channelLabelWidth: Dp = 0.dp,
    joinedCountWidth: Dp = 0.dp,
): HeaderCrowdingMode {
    val effectiveWidth = availableWidth / fontScale.coerceAtLeast(1f)
    val nicknameNeed = minOf(nicknameWidth, HeaderNicknameReserve)
    val room = availableWidth - HeaderFixedWidth - actionsWidth
    return when {
        effectiveWidth < 360.dp || room - channelLabelWidth < nicknameNeed ->
            HeaderCrowdingMode.IconOnlyLocationChannel
        effectiveWidth < 400.dp || room - channelLabelWidth - joinedCountWidth < nicknameNeed ->
            HeaderCrowdingMode.HideJoinedChannelCount
        else -> HeaderCrowdingMode.Full
    }
}

internal fun locationChannelContentDescription(
    actionDescription: String,
    channelLabel: String,
    showLabel: Boolean,
): String = if (showLabel) {
    actionDescription
} else {
    "$channelLabel. $actionDescription"
}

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
 * A minimum-48x40 tap target wrapping a small icon.
 *
 * The old header used bare 16.dp icons with `Modifier.clickable`, which produced tap targets far
 * below the accessibility minimum and made the channel/bookmark controls genuinely hard to hit.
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
            .size(HeaderTapTarget)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick, onClickLabel = contentDescription),
        contentAlignment = Alignment.Center
    ) {
        content()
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
    /** True while Tor is enabled but not fully bootstrapped — drives the progress arc. */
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
        torStatus.running && torStatus.bootstrapPercent >= 100 ->
            TorConnectionVisual(normal, isProgress = false)
        torStatus.running -> TorConnectionVisual(mutedConnecting, isProgress = true)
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
 * Noise session status for private-chat headers.
 *
 * Same visual language as the main header's Tor-aware globe: tint cross-fades between states,
 * and a thin turning arc while the handshake is in flight. The glyph itself is the open
 * lock until a session is established (or fails), then the closed lock — both share the same
 * baseline so a [Crossfade] reads as the shackle settling shut rather than an icon swap.
 */
@Composable
fun NoiseSessionIcon(
    sessionState: String?,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme

    val (targetTint, isProgress, contentDescription) = when {
        sessionState == "handshaking" -> Triple(
            palette.accentOrange,
            true,
            stringResource(R.string.cd_handshake_in_progress)
        )
        sessionState == "established" -> Triple(
            palette.accentGreen,
            false,
            stringResource(R.string.cd_encrypted)
        )
        sessionState?.startsWith("failed") == true -> Triple(
            palette.accentRed,
            false,
            stringResource(R.string.cd_handshake_failed)
        )
        else -> Triple(
            // Not yet started — quiet grey open lock.
            palette.inkFaint,
            false,
            stringResource(R.string.cd_ready_for_handshake)
        )
    }

    // Closed once the handshake resolves (success or failure); open while idle or in flight.
    val lockIconRes = when {
        sessionState == "established" || sessionState?.startsWith("failed") == true ->
            R.drawable.ic_spec_lock
        else -> R.drawable.ic_spec_lock_open
    }

    // Match the tint wash so open → closed and grey → orange → green land together.
    val lockTransitionMs = 480

    val animatedTint by animatePaperColorAsState(
        targetValue = targetTint,
        animationSpec = tween(durationMillis = lockTransitionMs, easing = FastOutSlowInEasing),
        label = "noiseSessionTint"
    )

    Crossfade(
        targetState = lockIconRes,
        animationSpec = tween(durationMillis = lockTransitionMs, easing = FastOutSlowInEasing),
        modifier = modifier,
        label = "noiseLockGlyph"
    ) { iconRes ->
        TorAwareHeaderIcon(
            painter = painterResource(iconRes),
            tint = animatedTint,
            isProgress = isProgress,
            contentDescription = contentDescription,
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
 * lands exactly where the brand mark does, the same -6.dp optical nudge pulling the title toward
 * that glyph, and the same [HeaderTextSize]. Anything less and the header visibly shifts as you
 * move between the main timeline and a conversation.
 *
 * Actions are right-aligned and unweighted, so a long title yields space to them rather than
 * pushing them off screen.
 */
@Composable
fun ConversationHeader(
    @DrawableRes leadingIconRes: Int,
    leadingIconTint: Color,
    title: String,
    modifier: Modifier = Modifier,
    onTitleClick: (() -> Unit)? = null,
    leadingContentDescription: String? = null,
    /** A back control placed before the leading glyph, for a conversation shown as a page. */
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            navigation?.invoke()

            Box(
                modifier = Modifier.size(HeaderTapTarget),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(leadingIconRes),
                    contentDescription = leadingContentDescription,
                    modifier = Modifier.size(HeaderIconSize),
                    tint = leadingIconTint
                )
            }

            // Same optical correction as the main header: the 44.dp tap target leaves more gap
            // than the design wants between glyph and label.
            Text(
                text = title,
                style = HeaderTitleStyle,
                color = LocalPaperPalette.current.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .offset(x = (-6).dp)
                    .then(
                        if (onTitleClick != null) {
                            Modifier
                                .clip(HeaderClusterShape)
                                .pressScaleClickable(onClick = onTitleClick)
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        } else {
                            Modifier
                        }
                    )
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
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

/** A read-only status slot matching the footprint of [ConversationHeaderAction]. */
@Composable
fun ConversationHeaderStatus(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.size(HeaderTapTarget),
        contentAlignment = Alignment.Center,
        content = { content() }
    )
}

/**
 * The user's own nickname, edited in place.
 *
 * At rest it shows the start of the name and ends in an ellipsis when there is no room for all of
 * it; while editing, the field itself scrolls with the cursor.
 */
@Composable
fun NicknameEditor(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        Text(
            text = stringResource(R.string.at_symbol),
            style = HeaderTitleStyle,
            color = palette.inkFaint
        )

        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = HeaderTitleStyle.copy(color = palette.ink),
            cursorBrush = SolidColor(colorScheme.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { 
                    focusManager.clearFocus()
                }
            ),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.graphicsLayer { alpha = if (isFocused) 1f else 0f }) { field() }
                    if (!isFocused) {
                        Text(
                            text = value,
                            style = HeaderTitleStyle,
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // The field underneath already speaks the name.
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                }
            },
            modifier = Modifier
                .weight(1f, fill = false)
                .focusRequester(focusRequester)
                .onFocusChanged { isFocused = it.isFocused }
        )
    }
}

@Composable
fun PeerCounter(
    connectedPeers: List<String>,
    joinedChannels: Set<String>,
    hasUnreadChannels: Map<String, Int>,
    isConnected: Boolean,
    selectedLocationChannel: com.bitchat.android.geohash.ChannelID?,
    geohashPeople: List<GeoPerson>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showJoinedChannelCount: Boolean = true,
    bridgedPeerCount: Int = 0
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme

    // Compute channel-aware people count and color (matches iOS logic exactly)
    val (peopleCount, countColor) = when (selectedLocationChannel) {
        is com.bitchat.android.geohash.ChannelID.Location -> {
            // Geohash channel: show geohash participants
            val count = geohashPeople.size
            Pair(count, if (count > 0) palette.ink else palette.inkFaint)
        }
        is com.bitchat.android.geohash.ChannelID.Mesh,
        null -> {
            // Mesh channel: show Bluetooth-connected peers (excluding self)
            val count = connectedPeers.size
            Pair(count, if (isConnected && count > 0) palette.accentGreen else palette.inkFaint)
        }
    }

    // Peers come and go constantly; fading the tint avoids a flicker every time the count
    // crosses zero.
    val animatedCountColor by animatePaperColorAsState(
        targetValue = countColor,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "peerCountColor"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(onClick = onClick)
            .height(HeaderTapTarget)
            .padding(horizontal = 6.dp)
    ) {
        Icon(
            // The extracted people glyph stays legible at the compact header scale; the number
            // beside it carries the precise count.
            painter = painterResource(R.drawable.ic_spec_people),
            contentDescription = when (selectedLocationChannel) {
                is com.bitchat.android.geohash.ChannelID.Location -> stringResource(R.string.cd_geohash_participants)
                else -> stringResource(R.string.cd_connected_peers)
            },
            modifier = Modifier.size(HeaderIconSize),
            tint = animatedCountColor
        )

        AnimatedCount(
            count = peopleCount,
            style = HeaderCountStyle,
            color = animatedCountColor,
        )

        if (selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location &&
            bridgedPeerCount > 0
        ) {
            val bridgeCyan = palette.accentPurple
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = stringResource(R.string.cd_bridged_peers, bridgedPeerCount),
                modifier = Modifier.size(15.dp),
                tint = bridgeCyan
            )
            AnimatedCount(
                count = bridgedPeerCount,
                style = HeaderCountStyle,
                color = bridgeCyan,
            )
        }

        if (showJoinedChannelCount && joinedChannels.isNotEmpty()) {
            AnimatedCount(
                count = joinedChannels.size,
                prefix = stringResource(R.string.channel_count_prefix),
                style = HeaderCountStyle,
                color = if (isConnected) palette.ink else palette.accentRed,
            )
        }
    }
}

@Composable
fun ChatHeaderContent(
    selectedPrivatePeer: String?,
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    onBackClick: () -> Unit,
    onSidebarClick: () -> Unit,
    onTripleClick: () -> Unit,
    onShowAppInfo: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    onPlaceFeedClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme

    when {
        currentChannel != null -> {
            // Channel header
            ChannelHeader(
                channel = currentChannel,
                onBackClick = onBackClick,
                onLeaveChannel = { viewModel.leaveChannel(currentChannel) },
                onSidebarClick = onSidebarClick
            )
        }
        else -> {
            // Main header
            MainHeader(
                nickname = nickname,
                onNicknameChange = viewModel::setNickname,
                onTitleClick = onShowAppInfo,
                onTripleTitleClick = onTripleClick,
                onSidebarClick = onSidebarClick,
                onLocationChannelsClick = onLocationChannelsClick,
                onPlaceFeedClick = onPlaceFeedClick,
                viewModel = viewModel
            )
        }
    }
}



@Composable
private fun ChannelHeader(
    channel: String,
    onBackClick: () -> Unit,
    onLeaveChannel: () -> Unit,
    onSidebarClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme

    // Classic #channels open full screen like private chats, so they use a leading BackButton.
    ConversationHeader(
        navigation = { BackButton(onClick = onBackClick, modifier = Modifier.padding(end = 2.dp)) },
        leadingIconRes = R.drawable.ic_spec_chat_bubbles,
        leadingIconTint = colorScheme.primary,
        leadingContentDescription = null,
        title = RtlBidiHelper.isolateLtr("#${channel.removePrefix("#")}"),
        onTitleClick = onSidebarClick
    )
}

@Composable
private fun MainHeader(
    nickname: String,
    onNicknameChange: (String) -> Unit,
    onTitleClick: () -> Unit,
    onTripleTitleClick: () -> Unit,
    onSidebarClick: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    onPlaceFeedClick: () -> Unit,
    viewModel: ChatViewModel
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val hasUnreadChannels by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    val hasUnreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()
    val isConnected by viewModel.isConnected.collectAsStateWithLifecycle()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        fun textWidth(text: String, style: TextStyle): Dp = with(density) {
            textMeasurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp()
        }
        val joinedPrefix = stringResource(R.string.channel_count_prefix)
        val channelLabel = locationChannelLabel(selectedLocationChannel)
        val peopleCount = if (selectedLocationChannel is com.bitchat.android.geohash.ChannelID.Location) {
            geohashPeople.size
        } else {
            connectedPeers.count { it != viewModel.myPeerID }
        }
        val bridgedCount = bridgeUiState.participants.size.takeIf {
            it > 0 && selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location
        }
        val crowdingMode = remember(
            maxWidth, density, nickname, channelLabel, peopleCount, bridgedCount,
            joinedChannels.size, hasUnreadPrivateMessages.isNotEmpty(),
        ) {
            headerCrowdingMode(
                availableWidth = maxWidth,
                fontScale = density.fontScale,
                nicknameWidth = textWidth(nickname, HeaderTitleStyle),
                // Pill padding, the icon buttons, then the people cluster (padding, glyph, count).
                actionsWidth = 4.dp +
                    HeaderTapTarget * (if (hasUnreadPrivateMessages.isNotEmpty()) 3 else 2) +
                    18.dp + HeaderIconSize + textWidth(peopleCount.toString(), HeaderCountStyle) +
                    (bridgedCount?.let { 27.dp + textWidth(it.toString(), HeaderCountStyle) } ?: 0.dp),
                channelLabelWidth = minOf(textWidth(channelLabel, HeaderChannelStyle), HeaderChannelLabelMaxWidth),
                joinedCountWidth = if (joinedChannels.isEmpty()) {
                    0.dp
                } else {
                    6.dp + textWidth(joinedPrefix + joinedChannels.size, HeaderCountStyle)
                },
            )
        }
        val nicknameFocus = remember { FocusRequester() }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ChatHeaderHeight)
                .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Keep the brand and trailing actions fixed. Only the nickname yields under pressure.
            BitChatBrandButton(
                onClick = onTitleClick,
                onTripleClick = onTripleTitleClick,
                contentDescription = stringResource(R.string.cd_open_about),
                modifier = Modifier.size(HeaderTapTarget),
            )

            // Nudge toward the brand glyph: the 44.dp tap target leaves more optical gap than the
            // spacing between the mark and path label. The whole slot starts editing, not only the
            // letters of a short name.
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .weight(1f)
                    .offset(x = (-6).dp)
                    .pointerInput(Unit) { detectTapGestures { nicknameFocus.requestFocus() } }
            ) {
                // `/@name` is a path, written left to right in every language.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "/",
                            style = HeaderTitleStyle,
                            // A separator, not content: hairline-quiet so the name leads.
                            color = palette.inkFaint.copy(alpha = 0.6f),
                            modifier = Modifier.padding(end = 2.dp)
                        )

                        NicknameEditor(
                            value = nickname,
                            onValueChange = onNicknameChange,
                            focusRequester = nicknameFocus,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }

            // Order, left to right: unread DMs, place feed, channel, people. This cluster is measured
            // before the weighted nickname, so actions cannot be pushed off-screen by identity.
            // On Soft Paper the cluster is one floating pill: the tools sit together on a card.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                modifier = Modifier
                    .paperSurface(palette, PaperShapes.Pill, elevation = PaperElevation.Raised)
                    .padding(horizontal = 2.dp)
            ) {
                if (hasUnreadPrivateMessages.isNotEmpty()) {
                    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                    HeaderIconButton(
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.openLatestUnreadPrivateChat()
                        },
                        contentDescription = stringResource(R.string.cd_unread_private_messages)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_spec_envelope),
                            contentDescription = stringResource(R.string.cd_unread_private_messages),
                            modifier = Modifier.size(HeaderIconSize),
                            tint = palette.accentOrange
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    PlaceFeedButton(onClick = onPlaceFeedClick)

                    LocationChannelsButton(
                        viewModel = viewModel,
                        onClick = onLocationChannelsClick,
                        showLabel = crowdingMode != HeaderCrowdingMode.IconOnlyLocationChannel
                    )
                }

                PeerCounter(
                    connectedPeers = connectedPeers.filter { it != viewModel.myPeerID },
                    joinedChannels = joinedChannels,
                    hasUnreadChannels = hasUnreadChannels,
                    isConnected = isConnected,
                    selectedLocationChannel = selectedLocationChannel,
                    geohashPeople = geohashPeople,
                    bridgedPeerCount = bridgeUiState.participants.size,
                    onClick = onSidebarClick,
                    showJoinedChannelCount = crowdingMode == HeaderCrowdingMode.Full
                )
            }
        }
    }
}

/**
 * Entry point to the Place Feed. Always visible in the main header (mesh and location channels
 * alike) because the feed is reachable only from here: nothing about it is shown anywhere else
 * in the app. The glyph is Tor-tinted like the globe, since everything the feed fetches goes
 * over Tor.
 */
@Composable
private fun PlaceFeedButton(onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val contentDescription = stringResource(R.string.cd_open_place_feed)
    val torVisual = rememberTorConnectionVisual(normal = colorScheme.primary)

    Box(
        modifier = Modifier
            .size(HeaderTapTarget)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick, onClickLabel = contentDescription),
        contentAlignment = Alignment.Center
    ) {
        TorAwareHeaderIcon(
            painter = painterResource(R.drawable.ic_spec_place_feed),
            tint = torVisual.tint,
            isProgress = torVisual.isProgress,
            contentDescription = contentDescription
        )
    }
}

/** Channel names in the header pill: machine values, so mono. */
private val HeaderChannelStyle = PaperType.monoValue.copy(
    fontWeight = FontWeight.Medium,
    // `#u4pr` reads left to right in every language.
    textDirection = TextDirection.Ltr,
)

private val HeaderChannelLabelMaxWidth = 88.dp

@Composable
private fun locationChannelLabel(channel: com.bitchat.android.geohash.ChannelID?): String = when (channel) {
    // Geohashes keep the '#' because that is how they are written and typed everywhere else.
    is com.bitchat.android.geohash.ChannelID.Location -> "#${channel.channel.geohash}"
    // The local mesh is not a hashtag channel, and the mesh glyph already says what it is,
    // so it is plain "mesh".
    else -> stringResource(R.string.mesh_label)
}

/**
 * Current channel indicator: a globe for geohash channels, a mesh glyph for the local mesh.
 *
 * The design brief asked for the "addition of globe icon to represent channels". Previously this
 * was a text-only badge wrapped in an M3 [Button], which imposed a hidden 58.dp minimum width
 * and 40.dp minimum height that fought the header's explicit sizing.
 */
@Composable
private fun LocationChannelsButton(
    viewModel: ChatViewModel,
    onClick: () -> Unit,
    showLabel: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme

    // Get current channel selection from location manager
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()

    val isLocation = selectedChannel is com.bitchat.android.geohash.ChannelID.Location
    val badgeText = locationChannelLabel(selectedChannel)
    val channelColor = if (isLocation) LocalPaperPalette.current.ink else LocalPaperPalette.current.accentGreen
    // Tor status only tints the globe (location channels). The local mesh stays blue.
    val torVisual = if (isLocation) {
        rememberTorConnectionVisual(normal = channelColor)
    } else {
        TorConnectionVisual(tint = channelColor, isProgress = false)
    }
    val badgeIconRes = if (isLocation) {
        R.drawable.ic_spec_globe
    } else {
        R.drawable.ic_spec_range
    }
    val actionDescription = stringResource(R.string.cd_open_location_channels)
    val contentDescription = locationChannelContentDescription(
        actionDescription = actionDescription,
        channelLabel = badgeText,
        showLabel = showLabel
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (showLabel) Arrangement.spacedBy(6.dp) else Arrangement.Center,
        modifier = Modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(
                onClick = onClick,
                onClickLabel = actionDescription
            )
            .height(HeaderTapTarget)
            .widthIn(min = HeaderTapTarget)
            .padding(end = if (showLabel) 6.dp else 0.dp)
    ) {
        TorAwareHeaderIcon(
            painter = painterResource(badgeIconRes),
            tint = torVisual.tint,
            isProgress = torVisual.isProgress,
            contentDescription = contentDescription
        )

        if (showLabel) {
            Text(
                text = badgeText,
                style = HeaderChannelStyle,
                color = channelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = HeaderChannelLabelMaxWidth)
            )
        }
    }
}
