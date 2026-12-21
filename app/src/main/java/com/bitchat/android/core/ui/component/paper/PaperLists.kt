package com.bitchat.android.core.ui.component.paper

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.util.Locale

/**
 * Tiny uppercase mono caption. Times, states, section headers, badges.
 *
 * Upper-casing happens here so translations keep their natural case in resources.
 */
@Composable
fun MonoLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkFaint,
    style: TextStyle = PaperType.monoLabel,
    maxLines: Int = 1,
) {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    Text(
        text = text.uppercase(locale),
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Section label above a card or group, with an optional trailing action. */
@Composable
fun PaperSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 4.dp, bottom = PaperSpacing.Label)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonoLabel(
            text = text,
            color = LocalPaperPalette.current.sectionLabel,
            style = PaperType.monoSection,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke(this)
    }
}

/**
 * A labelled card holding rows. Put [PaperRow]s inside and separate them with [PaperDivider].
 */
@Composable
fun PaperGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) PaperSectionHeader(title)
        PaperCard(modifier = Modifier.fillMaxWidth(), content = content)
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = LocalPaperPalette.current.inkFaint,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
            )
        }
    }
}

/** One row of a [PaperGroup]: leading glyph, title over subtitle, trailing control. */
@Composable
fun PaperRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    titleColor: Color = LocalPaperPalette.current.ink,
    subtitleMaxLines: Int = 2,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) titleColor else palette.inkFaint,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** A switch-backed row inside a [PaperGroup] with merged `Role.Switch` semantics. */
@Composable
fun PaperToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    statusIndicator: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    val iconTint by animateColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleIcon",
    )
    val titleColor by animateColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleTitle",
    )
    val subtitleColor by animateColorAsState(
        targetValue = if (enabled) palette.inkMuted else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleSubtitle",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) {
            PaperRowIcon(icon = icon, tint = iconTint)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor,
                )
                statusIndicator?.invoke()
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                )
            }
        }
        PaperSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Leading glyph tile for a [PaperRow]: an icon in a soft rounded well. */
@Composable
fun PaperRowIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalPaperPalette.current.ink,
    container: Color = LocalPaperPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(container, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** Leading glyph tile for a [PaperRow] backed by a drawable resource. */
@Composable
fun PaperRowIcon(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalPaperPalette.current.ink,
    container: Color = LocalPaperPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(container, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** One-pixel rule. Inside cards, inset it to start under the row text. */
@Composable
fun PaperDivider(modifier: Modifier = Modifier, startInset: Dp = 0.dp) {
    Box(
        modifier = modifier
            .padding(start = startInset)
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalPaperPalette.current.hairline),
    )
}

/** A centred mono caption between two hairlines: day breaks, "new messages". */
@Composable
fun PaperRuleLabel(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val palette = LocalPaperPalette.current
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
        MonoLabel(
            text = text,
            color = color ?: palette.inkFaint,
            modifier = Modifier.padding(horizontal = 10.dp),
            style = PaperType.monoLabel.copy(letterSpacing = PaperType.monoSection.letterSpacing),
        )
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
    }
}

/** Identity or status dot. */
@Composable
fun PaperDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier = modifier.size(size).background(color, CircleShape))
}

/** Small mono pill: `E2E`, `2 HOPS`, `NEW`. */
@Composable
fun PaperBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkMuted,
    container: Color = LocalPaperPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .background(container, PaperShapes.Chip)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        MonoLabel(text = text, color = color)
    }
}

/** Calm empty / loading state: a glyph (or spinner) in a well, a title, one line of help. */
@Composable
fun PaperEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    loading: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    PaperEmptyStateLayout(
        title = title,
        body = body,
        loading = loading,
        action = action,
        modifier = modifier,
        glyph = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = LocalPaperPalette.current.inkMuted,
                modifier = Modifier.size(24.dp),
            )
        },
    )
}

/** Drawable-backed counterpart of [PaperEmptyState]. */
@Composable
fun PaperEmptyState(
    @DrawableRes iconRes: Int,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    loading: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    PaperEmptyStateLayout(
        title = title,
        body = body,
        loading = loading,
        action = action,
        modifier = modifier,
        glyph = {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = LocalPaperPalette.current.inkMuted,
                modifier = Modifier.size(24.dp),
            )
        },
    )
}

@Composable
private fun PaperEmptyStateLayout(
    title: String,
    body: String?,
    loading: Boolean,
    action: (@Composable () -> Unit)?,
    modifier: Modifier,
    glyph: @Composable () -> Unit,
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(52.dp)
                .background(palette.sunken, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = palette.ink,
                    trackColor = Color.Transparent,
                )
            } else {
                glyph()
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = if (loading) palette.inkMuted else palette.ink,
            textAlign = TextAlign.Center,
        )
        if (!body.isNullOrBlank()) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}
