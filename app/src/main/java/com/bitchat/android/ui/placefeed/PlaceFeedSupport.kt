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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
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
internal val PlaceFeedCardShape = PaperShapes.Card
internal val PlaceFeedHorizontalPadding = PaperSpacing.Screen
internal val PlaceFeedPillShape = PaperShapes.Pill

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


/** Initial-letter disc in the author's hue: the identity colour is the only colour on it. */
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
            .background(color.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = name.trim().firstOrNull()?.uppercase() ?: "#",
            style = MaterialTheme.typography.titleMedium,
            fontSize = (size.value * 0.42f).sp,
            color = color
        )
    }
}

/** Trust mark shown after an author's name. Nothing at all for unknown authors. */
@Composable
internal fun PlaceFeedTrustMark(trust: PlaceFeedAuthorTrust, size: Dp = 13.dp) {
    val palette = LocalBitchatPalette.current
    when (trust) {
        // Verified is a positive, earned state: the one green on the author line.
        PlaceFeedAuthorTrust.VERIFIED -> Icon(
            imageVector = Icons.Filled.Verified,
            contentDescription = stringResource(R.string.place_feed_trust_verified),
            tint = palette.accentGreen,
            modifier = Modifier.size(size)
        )
        PlaceFeedAuthorTrust.FAVORITE -> Icon(
            painter = painterResource(R.drawable.ic_spec_star_filled),
            contentDescription = stringResource(R.string.place_feed_trust_favorite),
            tint = palette.ink,
            modifier = Modifier.size(size - 1.dp)
        )
        PlaceFeedAuthorTrust.NONE -> Unit
    }
}

/** One part of a [PlaceFeedMetaLine]; [color] is null for the default faint ink. */
internal class PlaceFeedMetaItem(val text: String, val color: Color? = null)

/**
 * Metadata that whispers: tiny uppercase mono labels joined by `·`
 * (`YOU · POW 12 · FADES 5H`). Only states that carry meaning get a hue.
 */
@Composable
internal fun PlaceFeedMetaLine(items: List<PlaceFeedMetaItem>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val palette = LocalBitchatPalette.current
    val text = buildAnnotatedString {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                withStyle(SpanStyle(color = palette.inkFaint)) { append("  ·  ") }
            }
            withStyle(SpanStyle(color = item.color ?: palette.inkFaint)) { append(item.text.uppercase()) }
        }
    }
    Text(
        text = text,
        style = PaperType.monoLabel,
        modifier = modifier
    )
}

/** Corner radius of every Place Feed control: Soft Paper controls are pills. */
internal val PlaceFeedControlShape = PaperShapes.Pill

/**
 * Selectable capsule used by the filter rail and the composer: the Soft Paper chip (a white pill
 * lifted off the paper, ink when selected) with room for a drawable glyph and explicit semantics.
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
    restingColor: Color? = null,
    role: Role = Role.Tab,
    onClickLabel: String? = null
) {
    val palette = LocalBitchatPalette.current
    val resting = restingColor ?: palette.card
    val container by animateColorAsState(
        targetValue = if (selected) palette.ink else resting,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipFill"
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> palette.inkFaint
            selected -> palette.onInk
            else -> palette.ink
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipContent"
    )
    // Only a white chip lifts; a chip on a coloured resting well or in ink sits flat.
    val lifted = !selected && restingColor == null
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
            .paperSurface(
                palette = palette,
                shape = PlaceFeedControlShape,
                color = container,
                elevation = if (lifted) PaperElevation.Raised else PaperElevation.Flat
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(15.dp)
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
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
 * One-of-N choice: the Soft Paper segmented track (a sunken pill with the chosen option lifted as
 * a white card), with real radio semantics on each option.
 */
@Composable
internal fun <T> PlaceFeedChoiceBar(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .background(palette.sunken, PaperShapes.Pill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val content by animateColorAsState(
                targetValue = if (isSelected) palette.ink else palette.inkMuted,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                label = "placeFeedChoiceLabel"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .then(
                        if (isSelected) {
                            Modifier.paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Raised)
                        } else {
                            Modifier.clip(PaperShapes.Pill)
                        }
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelect(option) }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label(option),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }
        }
    }
}

/**
 * Calm centred state for loading, empty and error bodies: a glyph in a sunken well, a sans title
 * and one muted line, as [com.bitchat.android.core.ui.component.paper.PaperEmptyState].
 *
 * Every variant shares the same well, so swapping one state for another (loading to empty, say)
 * cross-fades in place instead of shifting the column.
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
    val palette = LocalBitchatPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .background(palette.sunken, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = palette.ink,
                    trackColor = Color.Transparent
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = palette.inkMuted,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = if (loading) palette.inkMuted else palette.ink,
            textAlign = TextAlign.Center
        )
        if (!body.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                textAlign = TextAlign.Center
            )
        }
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

/**
 * Settings-style group: a mono section label over a white card, on the 16.dp screen margin with
 * 20.dp between groups. Shared by settings and the place picker.
 */
@Composable
internal fun PlaceFeedSection(
    label: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    PaperGroup(
        modifier = modifier.padding(
            start = PaperSpacing.Screen,
            end = PaperSpacing.Screen,
            top = PaperSpacing.Group
        ),
        title = label
    ) {
        content()
    }
}

/** Leading glyph tile for a Place Feed row: [com.bitchat.android.core.ui.component.paper.PaperRowIcon] for drawables. */
@Composable
internal fun PlaceFeedRowIcon(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalBitchatPalette.current.ink,
    container: Color = LocalBitchatPalette.current.sunken
) {
    Box(
        modifier = modifier
            .size(PlaceFeedRowIconSize)
            .background(container, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
    }
}

/** Width of a row's leading tile; dividers inside a card start after it. */
internal val PlaceFeedRowIconSize = 36.dp

/** Inset that lines a card divider up with the row text after the leading tile. */
internal val PlaceFeedRowDividerInset = PaperSpacing.Card + PlaceFeedRowIconSize + 14.dp

/** Hairline between rows of one card, starting under the row text. */
@Composable
internal fun PlaceFeedRowDivider() {
    PaperDivider(startInset = PlaceFeedRowDividerInset)
}
