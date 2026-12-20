package com.bitchat.android.ui.placefeed

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatAvatar
import com.bitchat.android.core.ui.component.polished.EmptyState
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.delay

/**
 * Navigation inside the Place Feed sheet. The sheet is the only surface the Place Feed has, so
 * every sub-view lives here and the system back gesture walks this stack before it is allowed to
 * dismiss the sheet.
 */
internal sealed interface PlaceFeedRoute {
    data object Feed : PlaceFeedRoute
    data class Thread(val rootId: String) : PlaceFeedRoute
    data object Settings : PlaceFeedRoute
    data class Author(val pubkey: String, val nickname: String?) : PlaceFeedRoute
    data object PlacePicker : PlaceFeedRoute
}

/** Card geometry shared by feed cards, settings cards and the picker (the Polished 16.dp card). */
internal val PlaceFeedCardShape = RoundedCornerShape(16.dp)
internal val PlaceFeedHorizontalPadding = 16.dp
internal val PlaceFeedPillShape = RoundedCornerShape(999.dp)

/** Wall-clock seconds, re-emitted every 30 s so relative timestamps and expiry labels stay honest. */
@Composable
internal fun rememberNowSeconds(): Long {
    val now by produceState(initialValue = System.currentTimeMillis() / 1000L) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis() / 1000L
        }
    }
    return now
}

@Composable
internal fun relativeTimeLabel(createdAtSeconds: Long, nowSeconds: Long): String {
    val delta = (nowSeconds - createdAtSeconds).coerceAtLeast(0L)
    return when {
        delta < 60L -> stringResource(R.string.place_feed_time_now)
        delta < 3_600L -> stringResource(R.string.place_feed_time_minutes, (delta / 60L).toInt())
        delta < 86_400L -> stringResource(R.string.place_feed_time_hours, (delta / 3_600L).toInt())
        else -> stringResource(R.string.place_feed_time_days, (delta / 86_400L).toInt())
    }
}

/** Compact remaining lifetime of an expiring post, e.g. `5h`. */
@Composable
internal fun remainingLabel(expiresAtSeconds: Long, nowSeconds: Long): String {
    val remaining = (expiresAtSeconds - nowSeconds).coerceAtLeast(0L)
    return when {
        remaining < 3_600L -> stringResource(R.string.place_feed_time_minutes, (remaining / 60L).toInt().coerceAtLeast(1))
        remaining < 86_400L -> stringResource(R.string.place_feed_time_hours, (remaining / 3_600L).toInt())
        else -> stringResource(R.string.place_feed_time_days, (remaining / 86_400L).toInt())
    }
}

@Composable
internal fun PostExpiry.label(): String = when (this) {
    PostExpiry.PERMANENT -> stringResource(R.string.place_feed_expiry_permanent)
    else -> shortLabel
}

@Composable
internal fun PlaceFeedSort.label(): String = when (this) {
    PlaceFeedSort.LATEST -> stringResource(R.string.place_feed_sort_latest)
    PlaceFeedSort.TOP -> stringResource(R.string.place_feed_sort_top)
}

@Composable
internal fun PlaceFeedFilter.label(): String = when (this) {
    PlaceFeedFilter.ALL -> stringResource(R.string.place_feed_filter_all)
    PlaceFeedFilter.LOCAL_ONLY -> stringResource(R.string.place_feed_filter_on_site)
    PlaceFeedFilter.VERIFIED_POW -> stringResource(R.string.place_feed_filter_pow)
    PlaceFeedFilter.TRUSTED -> stringResource(R.string.place_feed_filter_verified)
}

/** Bech32 `npub` for a hex pubkey, or null when the key is malformed. */
internal fun npubFor(pubkeyHex: String): String? = runCatching {
    Bech32.encode("npub", pubkeyHex.trim().lowercase().hexToByteArray())
}.getOrNull()

/** `npub1abcd…wxyz`: enough to recognise a key without wrapping the row. */
internal fun shortNpub(npub: String): String =
    if (npub.length <= 20) npub else "${npub.take(10)}…${npub.takeLast(6)}"

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Stable author hue, shared with geohash chat so the same key keeps the same colour everywhere. */
@Composable
internal fun authorColor(pubkeyHex: String): Color =
    colorForPeer(PeerIdentity.nostr(pubkeyHex), LocalBitchatPalette.current)

/** Orange is reserved for the current user across the app; everyone else gets their hue. */
@Composable
internal fun authorTint(post: PlaceFeedPost, isOwn: Boolean): Color =
    if (isOwn) LocalBitchatPalette.current.accentOrange else authorColor(post.pubkey)


/** The author's gradient avatar, shared with chat and the people sheets. */
@Composable
internal fun PlaceFeedAvatar(
    name: String,
    color: Color,
    size: Dp = 30.dp,
    modifier: Modifier = Modifier
) {
    BitchatAvatar(name = name, color = color, size = size, modifier = modifier)
}

/** Trust mark shown after an author's name. Nothing at all for unknown authors. */
@Composable
internal fun PlaceFeedTrustMark(trust: PlaceFeedAuthorTrust, size: Dp = 14.dp) {
    when (trust) {
        PlaceFeedAuthorTrust.VERIFIED -> Icon(
            imageVector = Icons.Filled.Verified,
            contentDescription = stringResource(R.string.place_feed_trust_verified),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(size)
        )
        PlaceFeedAuthorTrust.FAVORITE -> Icon(
            painter = painterResource(R.drawable.ic_spec_star_filled),
            contentDescription = stringResource(R.string.place_feed_trust_favorite),
            tint = LocalBitchatPalette.current.accentOrange,
            modifier = Modifier.size(size - 1.dp)
        )
        PlaceFeedAuthorTrust.NONE -> Unit
    }
}

/** Small rounded metadata pill: `PoW 12`, `teleported`, `fades 5h`. */
@Composable
internal fun PlaceFeedTag(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    mono: Boolean = false
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = if (mono) {
                MaterialTheme.typography.labelSmall.copy(fontFamily = BitchatMonoFontFamily)
            } else {
                MaterialTheme.typography.labelSmall
            },
            color = color,
            maxLines = 1
        )
    }
}

/** Corner radius of compact Place Feed controls: fully rounded, like every Polished chip. */
internal val PlaceFeedControlShape = CircleShape

/**
 * Quiet tonal pill used by the filter rail and the composer.
 *
 * No outline: resting chips sit on a neutral fill, the selected one picks up a soft primary
 * tint, so a row of chips never shouts. The visible pill is [PlaceFeedChipHeight]; the touch
 * target is padded out to the 48dp minimum.
 */
@Composable
internal fun PlaceFeedChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    restingColor: Color = LocalBitchatPalette.current.card,
    role: Role = Role.Tab,
    onClickLabel: String? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val container by animateColorAsState(
        targetValue = if (selected) colorScheme.primary.copy(alpha = 0.16f) else restingColor,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipFill"
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> palette.textTertiary
            selected -> colorScheme.primary
            else -> colorScheme.onSurface
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipContent"
    )
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics {
                if (role == Role.Tab) this.selected = selected
                this.role = role
            }
            .pressScaleClickable(
                onClick = onClick,
                enabled = enabled,
                onClickLabel = onClickLabel,
                pressedScale = 0.94f
            )
            .heightIn(min = PlaceFeedChipHeight)
            .clip(PlaceFeedControlShape)
            .background(container)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val iconTint = if (selected || !enabled) content else colorScheme.onSurfaceVariant
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(15.dp)
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content,
            maxLines = 1
        )
    }
}

internal val PlaceFeedChipHeight = 34.dp

/**
 * Segmented control for every one-of-N Place Feed setting: one neutral track, the chosen
 * segment filled in brand green.
 */
@Composable
internal fun <T> PlaceFeedChoiceBar(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(LocalBitchatPalette.current.inputSurface)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { option ->
            PlaceFeedChoice(
                label = label(option),
                selected = option == selected,
                onClick = { onSelect(option) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PlaceFeedChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (selected) colorScheme.primary else Color.Transparent,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChoiceFill"
    )
    val content by animateColorAsState(
        targetValue = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChoiceLabel"
    )
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(container)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

/**
 * Centered state for loading, empty and error bodies.
 *
 * Settled states are the shared [EmptyState]; the loading state mirrors its geometry (56.dp
 * disc, titleMedium) with a spinner in the disc, so swapping one for the other cross-fades in
 * place instead of shifting the column.
 */
@Composable
internal fun PlaceFeedNotice(
    title: String,
    body: String?,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int = R.drawable.ic_spec_place_feed,
    loading: Boolean = false,
    action: (@Composable () -> Unit)? = null
) {
    if (!loading) {
        val spacedAction: (@Composable () -> Unit)? = action?.let { content ->
            @Composable { Box(Modifier.padding(top = 8.dp)) { content() } }
        }
        EmptyState(
            icon = ImageVector.vectorResource(iconRes),
            title = title,
            body = body?.takeIf { it.isNotBlank() },
            modifier = modifier,
            action = spacedAction
        )
        return
    }
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.5.dp,
                color = colorScheme.primary,
                trackColor = Color.Transparent
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (!body.isNullOrBlank()) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (action != null) {
            Box(Modifier.padding(top = 8.dp)) { action() }
        }
    }
}

/**
 * Settings-style section: a muted title over a rounded grouped card. Shared by settings, the
 * place picker and the author view so every Place Feed list reads as one system.
 */
@Composable
internal fun PlaceFeedSection(
    label: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    topGap: Dp = 24.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    GroupedSection(
        modifier = modifier.padding(top = topGap),
        title = label,
        footer = footer,
        content = content
    )
}

/**
 * A grouped-card row: leading slot, title over an optional subtitle, trailing slot. Like
 * [com.bitchat.android.core.ui.component.polished.GroupedRow], but the subtitle can carry data
 * (a geohash, an npub) in the mono face.
 */
@Composable
internal fun PlaceFeedRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: AnnotatedString? = null,
    titleColor: Color = Color.Unspecified,
    titleMono: Boolean = false,
    subtitleMono: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 60.dp else 52.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = if (titleMono) {
                    MaterialTheme.typography.bodyLarge.copy(fontFamily = BitchatMonoFontFamily)
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = if (titleColor == Color.Unspecified) colorScheme.onSurface else titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = if (subtitleMono) {
                        MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatMonoFontFamily)
                    } else {
                        MaterialTheme.typography.bodySmall
                    },
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing?.invoke()
    }
}

/** `prefix · #geohash`, with the geohash in the mono data face. */
@Composable
internal fun geohashSubtitle(geohash: String, prefix: String? = null): AnnotatedString =
    buildAnnotatedString {
        if (!prefix.isNullOrBlank()) append("$prefix · ")
        withStyle(SpanStyle(fontFamily = BitchatMonoFontFamily)) { append("#$geohash") }
    }

/** A leading [IconTile] for a drawable glyph. */
@Composable
internal fun PlaceFeedIconTile(@DrawableRes iconRes: Int, color: Color) {
    IconTile(icon = ImageVector.vectorResource(iconRes), color = color)
}
