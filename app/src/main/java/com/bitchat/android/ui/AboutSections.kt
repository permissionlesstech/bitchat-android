package com.bitchat.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.icon.BitChatIcon
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Building blocks for the About sheet, plus a few sheet primitives other sheets share.
 *
 * Kept in a separate file from [AboutSheet] because the sheet itself is mostly wiring for
 * preferences, whereas these are pure presentation. Everything here is drawn with the Soft Paper
 * kit: white cards on paper, ink for emphasis, mono only for labels and machine values.
 */

/** Horizontal inset shared by every About section, so cards and labels align to one grid. */
internal val AboutHorizontalPadding = PaperSpacing.Screen

/** Card corner radius for grouped rows. */
internal val AboutCardShape = PaperShapes.Card

/** Leading icon column in settings-style sheet rows. */
internal val SheetRowLeadingSlot = 22.dp
internal val SheetRowLeadingGutter = 16.dp
internal val SheetRowHorizontal = 16.dp
internal val SheetRowVertical = 13.dp

/**
 * Exact height of a people-list row.
 *
 * Fixed rather than derived from content: these lists reorder themselves constantly, and a row
 * whose height depends on its content makes the whole card change height every time the order
 * changes. Equals the leading glyph plus [SheetRowVertical] above and below.
 */
internal val SheetRowHeight = SheetRowLeadingSlot + SheetRowVertical * 2
internal val SheetRowDividerInset = SheetRowHorizontal + SheetRowLeadingSlot + SheetRowLeadingGutter
/** Selection indicator sized for [SheetRowLeadingSlot]. */
internal val SheetRowSelectedDot = 12.dp

/** Inset for dividers between [PaperRow]s that carry a 36dp leading tile. */
internal val PaperRowDividerInset = PaperSpacing.Card + 36.dp + 14.dp

/**
 * Two top-level views of the sheet: what the app is and how to drive it, versus the knobs.
 */
enum class AboutTab {
    Info,
    Settings,
}

/**
 * Small uppercase section label, e.g. `SETTINGS`.
 *
 * Uppercasing happens in [MonoLabel] rather than in the string resource so translators supply
 * natural sentence case and locales without a case distinction are unaffected.
 */
@Composable
internal fun AboutSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    MonoLabel(
        text = text,
        style = PaperType.monoSection,
        modifier = modifier.padding(
            start = AboutHorizontalPadding + 6.dp,
            end = AboutHorizontalPadding,
            top = PaperSpacing.Group,
            bottom = PaperSpacing.Label
        )
    )
}

/**
 * Icon + title on one line, optional short subtitle beneath. Used by location / network sheets.
 */
@Composable
internal fun SheetIconSectionHeader(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = palette.ink,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.ink
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted
            )
        }
    }
}

/** Inset divider used inside grouped sheet cards (aligns with text column after the leading slot). */
@Composable
internal fun SheetCardDivider() {
    PaperDivider(startInset = SheetRowDividerInset)
}

/**
 * App identity card: the logo on an ink tile, the wordmark in sans, the tagline and the version
 * as a quiet mono label.
 */
@Composable
internal fun AboutHero(
    versionName: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current

    PaperCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .background(palette.ink, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = BitChatIcon,
                    contentDescription = null,
                    tint = palette.onInk,
                    modifier = Modifier.size(36.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = PaperType.display.copy(
                        fontSize = MaterialTheme.typography.headlineLarge.fontSize,
                        lineHeight = MaterialTheme.typography.headlineLarge.lineHeight
                    ),
                    color = palette.ink,
                    maxLines = 1
                )
                Text(
                    text = stringResource(R.string.about_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (versionName.isNotBlank()) {
                // Version is a machine value: mono, set in a sunken pill. Not upper-cased, since
                // `V1.2.3` reads worse than `v1.2.3`.
                Box(
                    modifier = Modifier
                        .align(Alignment.Top)
                        .background(palette.sunken, PaperShapes.Chip)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = stringResource(R.string.version_prefix, versionName),
                        style = PaperType.monoLabel,
                        color = palette.inkMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Two-up switch between the Info and Settings views, drawn as a Soft Paper segmented track.
 */
@Composable
internal fun AboutTabBar(
    selected: AboutTab,
    onSelect: (AboutTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val infoLabel = stringResource(R.string.about_tab_info)
    val settingsLabel = stringResource(R.string.about_tab_settings)
    PaperSegmented(
        options = AboutTab.entries,
        selected = selected,
        onSelect = onSelect,
        label = { tab ->
            when (tab) {
                AboutTab.Info -> infoLabel
                AboutTab.Settings -> settingsLabel
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding)
    )
}

/** Leading tile like [com.bitchat.android.core.ui.component.paper.PaperRowIcon], for drawables. */
@Composable
internal fun PaperRowDrawableIcon(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalBitchatPalette.current.ink,
    container: Color = LocalBitchatPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .size(36.dp)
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

/** A read-only row: drawable tile, a title and an optional muted body that may wrap freely. */
@Composable
private fun AboutReadingRow(
    @DrawableRes iconRes: Int,
    title: String,
    body: String? = null,
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = if (body == null) Alignment.CenterVertically else Alignment.Top
    ) {
        PaperRowDrawableIcon(iconRes)
        Column(
            modifier = Modifier
                .weight(1f)
                .then(if (body == null) Modifier else Modifier.padding(top = 1.dp)),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = if (body == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                color = palette.ink
            )
            if (body != null) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )
            }
        }
    }
}

/**
 * The "How To Use" group: a short, scannable list of the gestures that are not self-evident.
 */
@Composable
internal fun AboutHowToUseSection(modifier: Modifier = Modifier) {
    val items = listOf(
        R.drawable.ic_spec_person to R.string.about_howto_nickname,
        R.drawable.ic_spec_globe to R.string.about_howto_channels,
        R.drawable.ic_spec_people to R.string.about_howto_people,
        R.drawable.ic_spec_bookmark_outline to R.string.about_howto_bookmark,
        R.drawable.ic_spec_mention to R.string.about_howto_mention,
        R.drawable.ic_spec_command to R.string.about_howto_commands,
        R.drawable.ic_spec_waveform to R.string.about_howto_panic,
    )

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_how_to_use_heading)
    ) {
        items.forEachIndexed { index, (icon, textRes) ->
            if (index > 0) PaperDivider(startInset = PaperRowDividerInset)
            AboutReadingRow(iconRes = icon, title = stringResource(textRes))
        }
    }
}

/**
 * What the app is: four capabilities, each a glyph tile, a title and one explanatory line.
 */
@Composable
internal fun AboutFeatureCard(modifier: Modifier = Modifier) {
    val features = listOf(
        Triple(
            R.drawable.ic_spec_wifi_off,
            R.string.about_offline_mesh_title,
            R.string.about_offline_mesh_desc
        ),
        Triple(
            R.drawable.ic_spec_lock,
            R.string.about_e2e_title,
            R.string.about_e2e_desc
        ),
        Triple(
            R.drawable.ic_spec_globe,
            R.string.about_online_geohash_title,
            R.string.about_online_geohash_desc
        ),
        Triple(
            R.drawable.ic_spec_eye_off,
            R.string.about_no_tracking_title,
            R.string.about_no_tracking_desc
        ),
    )

    PaperCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding)
    ) {
        features.forEachIndexed { index, (icon, titleRes, descRes) ->
            if (index > 0) PaperDivider(startInset = PaperRowDividerInset)
            AboutReadingRow(
                iconRes = icon,
                title = stringResource(titleRes),
                body = stringResource(descRes)
            )
        }
    }
}

/**
 * Small uppercase pill, e.g. the `RECOMMENDED` badge beside the Tor routing toggle.
 */
@Composable
internal fun BitchatBadge(
    text: String,
    modifier: Modifier = Modifier
) {
    PaperBadge(text = text, modifier = modifier)
}

/** Ink-on-paper colours for Material sliders: no hue for a value that is merely set. */
@Composable
internal fun paperSliderColors(): SliderColors {
    val palette = LocalBitchatPalette.current
    return SliderDefaults.colors(
        thumbColor = palette.ink,
        activeTrackColor = palette.ink,
        inactiveTrackColor = palette.sunken,
        activeTickColor = palette.onInk.copy(alpha = 0.5f),
        inactiveTickColor = palette.inkFaint.copy(alpha = 0.5f),
        disabledThumbColor = palette.inkFaint,
        disabledActiveTrackColor = palette.inkFaint.copy(alpha = 0.5f),
        disabledInactiveTrackColor = palette.sunken,
    )
}

// MARK: - Shared bottom-sheet primitives

/** Horizontal inset for sheet content. Cards inset from here; labels align to the same edge. */
internal val SheetHorizontalPadding = PaperSpacing.Screen

/**
 * Section divider label used across the sheets, e.g. `BOOKMARKED`, `NEARBY`, `ON LOCATION`.
 */
@Composable
internal fun SheetSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    MonoLabel(
        text = text,
        style = PaperType.monoSection,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SheetHorizontalPadding + 6.dp,
                end = SheetHorizontalPadding,
                top = PaperSpacing.Group,
                bottom = PaperSpacing.Label
            )
    )
}

/**
 * Circular paper badge holding a section's icon, used at the top of the sheets.
 */
@Composable
internal fun SheetHeaderBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current
    Box(
        modifier = modifier
            .size(44.dp)
            .paperSurface(palette, CircleShape, palette.card, PaperElevation.Raised),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.ink,
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * Full-width destructive action, e.g. `Remove location access`.
 *
 * A soft red wash with red text rather than a solid red pill: the action is legitimate but
 * rarely wanted, and a solid red block would dominate the sheet. Non-destructive uses fall back
 * to the ink outline button.
 */
@Composable
internal fun SheetDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = true
) {
    if (!isDestructive) {
        PaperButton(
            text = text,
            onClick = onClick,
            style = PaperButtonStyle.Secondary,
            modifier = modifier.fillMaxWidth()
        )
        return
    }

    val palette = LocalBitchatPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.97f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .scale(scale)
            .background(palette.accentRed.copy(alpha = if (palette.isDark) 0.16f else 0.10f), PaperShapes.Pill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = palette.accentRed,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
