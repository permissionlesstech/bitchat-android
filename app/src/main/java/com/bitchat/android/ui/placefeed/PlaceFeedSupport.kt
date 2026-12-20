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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.ui.AboutCardShape
import com.bitchat.android.ui.AboutHorizontalPadding
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatFontFamily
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

/** Card geometry shared by feed cards, settings cards and the picker. */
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

/** Initial-letter disc tinted with the author's hue, as in the people sheets. */
@Composable
internal fun PlaceFeedAvatar(
    name: String,
    color: Color,
    size: Dp = 30.dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .background(color.copy(alpha = 0.16f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = name.trim().firstOrNull()?.uppercase() ?: "#",
            fontFamily = BitchatFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = (size.value * 0.42f).sp,
            color = color
        )
    }
}

/** Trust mark shown after an author's name. Nothing at all for unknown authors. */
@Composable
internal fun PlaceFeedTrustMark(trust: PlaceFeedAuthorTrust, size: Dp = 13.dp) {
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

/** Small uppercase metadata tag: `POW 12`, `TELEPORTED`, `FADES 5H`. */
@Composable
internal fun PlaceFeedTag(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text.uppercase(),
            fontFamily = BitchatFontFamily,
            fontSize = 9.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
            color = color,
            maxLines = 1
        )
    }
}

/** Corner radius of every Place Feed control, matching the About sheet's choice chips. */
internal val PlaceFeedControlShape = RoundedCornerShape(10.dp)

/**
 * Quiet tonal chip used by the filter rail and the composer.
 *
 * No outline: resting chips sit on a neutral fill, the selected one picks up a soft primary
 * tint. Same tint-not-fill rule as the composer buttons, so a row of chips never shouts.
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
    restingColor: Color = MaterialTheme.colorScheme.surface,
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
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipContent"
    )
    Row(
        modifier = modifier
            .height(PlaceFeedChipHeight)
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
            .background(container, PlaceFeedControlShape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp)
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = text,
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content,
            maxLines = 1
        )
    }
}

internal val PlaceFeedChipHeight = 32.dp

/**
 * Equal-width choice bar: the About sheet's theme / layout picker, reused for every one-of-N
 * Place Feed setting so the two settings screens read as one system.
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
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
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
        targetValue = if (selected) colorScheme.primary else colorScheme.surfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChoiceFill"
    )
    val content by animateColorAsState(
        targetValue = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChoiceLabel"
    )
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        shape = PlaceFeedControlShape,
        color = container
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontFamily = BitchatFontFamily,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = content,
                maxLines = 1
            )
        }
    }
}

/**
 * Centered state for loading, empty and error bodies.
 *
 * Every variant shares the same 48.dp leading disc, so swapping one state for another (loading
 * to empty, say) cross-fades in place instead of shifting the column.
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
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(colorScheme.surface, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = colorScheme.primary
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            fontFamily = BitchatFontFamily,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (loading) colorScheme.onSurfaceVariant else colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        if (!body.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/**
 * Settings-style section: uppercase label above a rounded card. Shared by settings and the
 * place picker so both match the About and location sheets.
 */
@Composable
internal fun PlaceFeedSection(
    label: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                text = label.uppercase(),
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                color = LocalBitchatPalette.current.textTertiary,
                modifier = Modifier.padding(start = AboutHorizontalPadding, top = 24.dp, bottom = 8.dp)
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AboutHorizontalPadding),
            shape = AboutCardShape,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxWidth()) { content() }
        }
    }
}
