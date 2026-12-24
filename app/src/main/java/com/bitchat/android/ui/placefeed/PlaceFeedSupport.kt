package com.bitchat.android.ui.placefeed

import androidx.compose.ui.text.style.TextDirection
import androidx.compose.foundation.layout.heightIn
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.nostr.protocol.hexToByteArray
import com.bitchat.android.ui.people.avatarInitial
import com.bitchat.android.ui.theme.animatePaperColorAsState
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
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
    return if (delta < 60L) stringResource(R.string.place_feed_time_now) else durationLabel(delta)
}

/** Remaining lifetime of an expiring post, e.g. `22 h`. */
@Composable
internal fun remainingLabel(expiresAtSeconds: Long, nowSeconds: Long): String =
    durationLabel((expiresAtSeconds - nowSeconds).coerceAtLeast(60L))

/** A length of time in its largest whole unit: `24 min`, `22 h`, `3 d`. A full day reads `24 h`. */
@Composable
private fun durationLabel(seconds: Long): String = when {
    seconds < 3_600L -> stringResource(R.string.place_feed_time_minutes, (seconds / 60L).toInt())
    seconds <= 86_400L -> stringResource(R.string.place_feed_time_hours, (seconds / 3_600L).toInt())
    else -> stringResource(R.string.place_feed_time_days, (seconds / 86_400L).toInt())
}

@Composable
internal fun PostExpiry.label(): String =
    durationSeconds?.let { durationLabel(it) } ?: stringResource(R.string.place_feed_expiry_permanent)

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
    colorForPeer(PeerIdentity.nostr(pubkeyHex), LocalPaperPalette.current)

/** Orange is reserved for the current user across the app; everyone else gets their hue. */
@Composable
internal fun authorTint(post: PlaceFeedPost, isOwn: Boolean): Color =
    if (isOwn) LocalPaperPalette.current.accentOrange else authorColor(post.pubkey)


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
            text = avatarInitial(name),
            style = MaterialTheme.typography.titleMedium,
            fontSize = (size.value * 0.42f).sp,
            color = color
        )
    }
}

/**
 * Trust mark shown after an author's name, with the gap before it. Nothing at all for unknown
 * authors, and for others until they are looked up.
 */
@Composable
internal fun PlaceFeedTrustMark(trust: PlaceFeedAuthorTrust, size: Dp = 13.dp) {
    PaperReveal(trust.takeIf { it != PlaceFeedAuthorTrust.NONE }, style = PaperRevealStyle.Inline) { shown ->
        Box(Modifier.padding(start = 6.dp)) { TrustIcon(shown, size) }
    }
}

@Composable
private fun TrustIcon(trust: PlaceFeedAuthorTrust, size: Dp) {
    val palette = LocalPaperPalette.current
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
 * Metadata that whispers: one small faint line joined by `·`
 * (`You · PoW 12 · Disappears in 5 h`). Only states that carry meaning get a hue.
 */
@Composable
internal fun PlaceFeedMetaLine(items: List<PlaceFeedMetaItem>, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val text = buildAnnotatedString {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                withStyle(SpanStyle(color = palette.inkFaint)) { append("  ·  ") }
            }
            withStyle(SpanStyle(color = item.color ?: palette.inkFaint)) { append(item.text) }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
        modifier = modifier.easedTextHeight()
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
    val palette = LocalPaperPalette.current
    val resting = restingColor ?: palette.card
    val container by animatePaperColorAsState(
        targetValue = if (selected) palette.action else resting,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipFill"
    )
    val content by animatePaperColorAsState(
        targetValue = when {
            !enabled -> palette.inkFaint
            selected -> palette.onAction
            else -> palette.ink
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedChipContent"
    )
    // Only a white chip lifts; a chip on a coloured resting well or in ink sits flat.
    val lifted = !selected && restingColor == null
    Row(
        modifier = modifier
            .heightIn(min = PlaceFeedChipHeight)
            .semantics {
                if (role == Role.Tab) this.selected = selected
                if (role == Role.Checkbox) this.toggleableState = ToggleableState(selected)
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
            PaperSwap(iconRes) { shown ->
                Icon(
                    painter = painterResource(shown),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(15.dp)
                )
            }
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp)
            )
        }
        // The heavier text of a selected chip is also wider.
        PaperSwap(text to selected) { (shown, isHeavy) ->
            Text(
                text = shown,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isHeavy) FontWeight.SemiBold else FontWeight.Medium,
                color = content,
                maxLines = 1
            )
        }
    }
}

internal val PlaceFeedChipHeight = 34.dp

/**
 * One-of-N choice: the Soft Paper segmented track (a sunken pill with the chosen option lifted as
 * a white card), with real radio semantics on each option.
 */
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

/** Inset that lines a card divider up with the row text after the leading glyph. */
internal val PlaceFeedRowDividerInset = PaperRowIconInset

/** Hairline between rows of one card, starting under the row text. */
@Composable
internal fun PlaceFeedRowDivider(startInset: Dp = PlaceFeedRowDividerInset) {
    PaperDivider(startInset = startInset)
}

/** Compact low-emphasis action for notices and rows: a Soft Paper tonal pill. */
@Composable
internal fun TextAction(text: String, onClick: () -> Unit) {
    PaperButton(
        text = text,
        onClick = onClick,
        style = PaperButtonStyle.Tonal,
        compact = true
    )
}
