package com.bitchat.android.ui

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer

/** Aligns rows and labels of the network sheet with its title. */
internal val NetworkHorizontalPadding = 16.dp
private val AvatarGutter = 14.dp

/**
 * The one row layout of the network sheet: an avatar, a [title] line and optional [details].
 *
 * Rows run edge to edge without cards or dividers, so that the avatars alone set the rhythm of
 * a long list.
 */
@Composable
internal fun NetworkRow(
    avatar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 8.dp,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    details: (@Composable RowScope.() -> Unit)? = null,
    title: @Composable RowScope.() -> Unit
) {
    val interaction = if (onClick == null) Modifier else Modifier.combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(interaction)
            .padding(horizontal = NetworkHorizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // One slot for every avatar size, so that names line up across the whole sheet.
        Box(modifier = Modifier.width(ConversationAvatarSize)) { avatar() }
        Spacer(modifier = Modifier.width(AvatarGutter))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                content = title
            )
            if (details != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = details
                )
            }
        }
    }
}

/** A name, its disambiguating [suffix], and glyphs for what we know about the person. */
@Composable
internal fun RowScope.NetworkName(
    name: String,
    suffix: String = "",
    isEmphasized: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
    isVerified: Boolean = false,
    isFavorite: Boolean = false,
    theyFavoritedUs: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontWeight = if (isEmphasized) FontWeight.Bold else FontWeight.Medium
    )
    Row(modifier = Modifier.weight(1f, fill = false)) {
        Text(
            text = name,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (suffix.isNotEmpty()) {
            Text(text = suffix, style = style, color = palette.textTertiary, maxLines = 1)
        }
    }
    if (isVerified) {
        Icon(
            imageVector = Icons.Filled.Verified,
            contentDescription = stringResource(R.string.fingerprint_verified_label),
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.primary
        )
    }
    if (isFavorite || theyFavoritedUs) {
        Icon(
            painter = painterResource(
                if (isFavorite) R.drawable.ic_spec_star_filled else R.drawable.ic_spec_star
            ),
            contentDescription = stringResource(
                if (isFavorite) R.string.cd_favorite else R.string.cd_favorited_you
            ),
            modifier = Modifier.size(13.dp),
            tint = palette.accentOrange
        )
    }
}

@Composable
internal fun RowScope.NetworkDetail(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f)
    )
}

/**
 * How a reachable person can be reached: a green transport while they are in range, or a grey
 * globe while they are only reachable over Nostr. Everyone else gets no badge.
 */
@Composable
internal fun ReachabilityBadge(
    isConnected: Boolean,
    isWifiAware: Boolean,
    isDirect: Boolean
) {
    Icon(
        painter = painterResource(
            conversationTransportIcon(
                isReachedOverInternet = !isConnected,
                isWifiAware = isWifiAware,
                isDirect = isDirect
            )
        ),
        contentDescription = reachabilityDescription(
            isConnected = isConnected,
            isReachableOverNostr = true,
            isWifiAware = isWifiAware,
            isDirect = isDirect
        ),
        modifier = Modifier.size(13.dp),
        tint = if (isConnected) MaterialTheme.colorScheme.primary
        else LocalBitchatPalette.current.textTertiary
    )
}

@Composable
internal fun reachabilityDescription(
    isConnected: Boolean,
    isReachableOverNostr: Boolean,
    isWifiAware: Boolean,
    isDirect: Boolean
): String = stringResource(
    when {
        !isConnected && isReachableOverNostr -> R.string.offline_reachable_via_nostr
        !isConnected -> R.string.offline_not_in_mesh
        isWifiAware -> R.string.cd_direct_wifi_aware
        isDirect -> R.string.cd_direct_bluetooth
        else -> R.string.cd_routed_mesh
    }
)

/** Someone we have not written with yet. [showsReachability] adds a line saying it in words. */
@Composable
internal fun NetworkPersonRow(
    person: NetworkPerson,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showsReachability: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    val name = splitSuffix(person.displayName).first
    // People out of range lose their identity color, so they read as inactive at a glance.
    val color = if (person.isConnected) {
        colorForPeer(PeerIdentity.mesh(person.peerID), palette)
    } else {
        palette.textTertiary
    }
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = name,
                color = color,
                size = if (showsReachability) ConversationAvatarSize else PersonAvatarSize,
                badge = if (!person.isConnected && !person.isReachableOverNostr) null else {
                    {
                        ReachabilityBadge(
                            isConnected = person.isConnected,
                            isWifiAware = person.isWifiAware,
                            isDirect = person.isDirect
                        )
                    }
                }
            )
        },
        modifier = modifier,
        onClick = onClick,
        details = if (!showsReachability) null else {
            {
                NetworkDetail(
                    reachabilityDescription(
                        isConnected = person.isConnected,
                        isReachableOverNostr = person.isReachableOverNostr,
                        isWifiAware = person.isWifiAware,
                        isDirect = person.isDirect
                    )
                )
            }
        }
    ) {
        NetworkName(
            name = truncateNickname(name),
            suffix = person.suffix,
            isVerified = person.isVerified,
            isFavorite = person.isFavorite,
            theyFavoritedUs = person.theyFavoritedUs
        )
    }
}

/** Quiet heading between the parts of the network sheet. */
@Composable
internal fun NetworkSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NetworkHorizontalPadding)
            .padding(top = 24.dp, bottom = 8.dp)
            .semantics { heading() }
    )
}

@Composable
internal fun NetworkSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colorScheme.onSurface),
        cursorBrush = SolidColor(colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NetworkHorizontalPadding, vertical = 8.dp)
    ) { field ->
        Row(
            modifier = Modifier
                .background(colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                .defaultMinSize(minHeight = 44.dp)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = palette.textTertiary
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.network_search),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                field()
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.clear),
                        modifier = Modifier.size(18.dp),
                        tint = colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Starts a group from anywhere in the list. Shrinks to its icon once the list is scrolled. */
@Composable
internal fun NewGroupButton(
    isExpanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        expanded = isExpanded,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_spec_group_add),
                // Also while expanded, because Material hides the label from accessibility.
                contentDescription = stringResource(R.string.group_new),
                modifier = Modifier.size(width = 27.dp, height = 22.dp)
            )
        },
        text = {
            Text(
                text = stringResource(R.string.group_new),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold
            )
        },
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        elevation = FloatingActionButtonDefaults.elevation(4.dp, 2.dp, 4.dp, 6.dp),
        modifier = modifier
    )
}

/** Centered notice for when the sheet has nothing to list. */
@Composable
internal fun NetworkNotice(
    title: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = 12.dp)
                .size(72.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun NetworkNoticeIcon(imageVector: ImageVector, tint: Color = Color.Unspecified) {
    Icon(
        imageVector = imageVector,
        contentDescription = null,
        modifier = Modifier.size(28.dp),
        tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.primary else tint
    )
}

@Composable
internal fun NetworkNoticeIcon(@DrawableRes iconRes: Int) {
    Icon(
        painter = painterResource(iconRes),
        contentDescription = null,
        modifier = Modifier.size(28.dp),
        tint = MaterialTheme.colorScheme.primary
    )
}

/** Unread count of a conversation or channel. [isQuiet] greys it out for muted ones. */
@Composable
internal fun UnreadBadge(
    count: Int,
    modifier: Modifier = Modifier,
    isQuiet: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    // Scale/fade in and out so a badge appearing while the sheet is open is noticed, and one
    // clearing does not just blink away.
    AnimatedVisibility(
        visible = count > 0,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
            scaleIn(
                initialScale = 0.5f,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
            ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
            scaleOut(
                targetScale = 0.5f,
                animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)
            ),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .background(
                    color = if (isQuiet) palette.textTertiary else palette.accentOrange,
                    shape = CircleShape
                )
                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedCountLabel(
                count = count,
                text = if (count > 99) "99+" else count.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontSize = MaterialTheme.typography.labelMedium.fontSize,
                fontWeight = FontWeight.Bold,
                fontFamily = BitchatFontFamily,
                color = Color.Black
            )
        }
    }
}

/** The time today, "Yesterday", the weekday within a week, and the date before that. */
@Composable
internal fun conversationTimeLabel(timestampMs: Long): String {
    val context = LocalContext.current
    val nowMs = System.currentTimeMillis()
    return when {
        DateUtils.isToday(timestampMs) ->
            DateUtils.formatDateTime(context, timestampMs, DateUtils.FORMAT_SHOW_TIME)
        DateUtils.isToday(timestampMs + DateUtils.DAY_IN_MILLIS) ->
            DateUtils.getRelativeTimeSpanString(
                timestampMs, nowMs, DateUtils.DAY_IN_MILLIS
            ).toString()
        nowMs - timestampMs in 0 until 6 * DateUtils.DAY_IN_MILLIS ->
            DateUtils.formatDateTime(
                context,
                timestampMs,
                DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
            )
        else -> DateUtils.formatDateTime(
            context, timestampMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        )
    }
}
