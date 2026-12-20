package com.bitchat.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.SectionTitle
import com.bitchat.android.core.ui.icon.BitChatIcon
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Building blocks for the About / Settings sheet, plus a few sheet primitives other sheets share.
 *
 * Kept in a separate file from [AboutSheet] because the sheet itself is mostly wiring for
 * preferences, whereas these are pure presentation.
 */

/** Horizontal inset shared by every sheet section, so cards and labels align to one grid. */
internal val AboutHorizontalPadding = 16.dp

/** Card corner radius for grouped rows (`shapes.medium`). */
internal val AboutCardShape = RoundedCornerShape(16.dp)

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

/**
 * Two top-level views of the sheet: what the app is and how to drive it, versus the knobs.
 */
enum class AboutTab {
    Info,
    Settings,
}

/** Muted label naming a group of rows, aligned with the card edge below it. */
@Composable
internal fun AboutSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    SectionTitle(
        text = text,
        modifier = modifier.padding(
            start = AboutHorizontalPadding + 4.dp,
            end = AboutHorizontalPadding + 4.dp,
            top = 24.dp,
            bottom = 8.dp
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
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding + 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colorScheme.onSurface
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Inset divider used inside grouped sheet cards (aligns with text column after the leading slot). */
@Composable
internal fun SheetCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = SheetRowDividerInset),
        thickness = 0.5.dp,
        color = LocalBitchatPalette.current.cardDivider
    )
}

/**
 * Centered app identity block: app mark on a brand tile, name, tagline and a mono version pill.
 */
@Composable
internal fun AboutHero(
    versionName: String,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = BitChatIcon,
                contentDescription = null,
                tint = colorScheme.onPrimary,
                modifier = Modifier.size(44.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLarge,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = stringResource(R.string.about_tagline),
            style = MaterialTheme.typography.bodyLarge,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(R.string.version_prefix, versionName),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = BitchatMonoFontFamily,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(CircleShape)
                .background(palette.card)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/**
 * Info / Settings switcher: a segmented control directly under the hero.
 */
@Composable
internal fun AboutTabBar(
    selected: AboutTab,
    onSelect: (AboutTab) -> Unit,
    modifier: Modifier = Modifier
) {
    BitchatSegmentedControl(
        options = listOf(
            stringResource(R.string.about_tab_info),
            stringResource(R.string.about_tab_settings)
        ),
        selectedIndex = if (selected == AboutTab.Info) 0 else 1,
        onSelect = { index -> onSelect(if (index == 0) AboutTab.Info else AboutTab.Settings) },
        role = Role.Tab,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding)
    )
}

/**
 * iOS-style segmented control: a soft track with a sliding thumb under the selected option.
 *
 * The thumb is drawn behind the labels rather than laid out as a child, so the control's height
 * follows the label text and survives large font scales. Track and thumb use the card / tonal
 * fills so the control reads correctly on a grouped card as well as on the sheet background.
 */
@Composable
internal fun BitchatSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.RadioButton,
    trackColor: Color = LocalBitchatPalette.current.inputSurface,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val isLight = palette.card.luminance() > 0.5f
    val thumbColor = if (isLight) palette.card else colorScheme.surfaceContainerHighest
    val count = options.size.coerceAtLeast(1)

    BoxWithConstraints(
        modifier = modifier
            .clip(CircleShape)
            .background(trackColor)
            .padding(3.dp)
    ) {
        val segmentWidth: Dp = maxWidth / count
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex.coerceIn(0, count - 1),
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "segmentThumb"
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val w = segmentWidth.toPx()
                    drawRoundRect(
                        color = thumbColor,
                        topLeft = Offset(thumbOffset.toPx(), 0f),
                        size = Size(w, size.height),
                        cornerRadius = CornerRadius(size.height / 2f)
                    )
                }
                .selectableGroup()
        ) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                    animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
                    label = "segmentLabel"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = role,
                            onClick = { onSelect(index) }
                        )
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = labelColor,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

/** Switch colours shared by settings rows: white thumb, brand track, no outline. */
@Composable
internal fun bitchatSwitchColors(): SwitchColors {
    val colorScheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = colorScheme.primary,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = colorScheme.surfaceContainerHighest,
        uncheckedBorderColor = Color.Transparent,
        disabledCheckedTrackColor = colorScheme.primary.copy(alpha = 0.38f),
        disabledUncheckedTrackColor = colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
        disabledUncheckedBorderColor = Color.Transparent,
        disabledCheckedBorderColor = Color.Transparent,
    )
}

/**
 * A grouped row whose whole surface toggles a switch: icon tile, title, subtitle, switch.
 *
 * The row (not the switch) owns the toggle semantics, so TalkBack announces one control with
 * its state and the touch target spans the full width.
 */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    tileColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    // Cross-fade so a row becoming available (Tor finishing bootstrap) eases in.
    val tile by animateColorAsState(
        targetValue = if (enabled) tileColor else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowTile"
    )
    GroupedRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange
        ),
        leading = icon?.let { { IconTile(icon = it, color = tile) } },
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = bitchatSwitchColors()
            )
        }
    )
}

/** One capability or instruction row with a coloured tile, for the Info tab. */
@Composable
private fun AboutInfoRow(
    @DrawableRes iconRes: Int,
    tileColor: Color,
    title: String,
    subtitle: String? = null,
) {
    GroupedRow(
        title = title,
        subtitle = subtitle,
        leading = {
            IconTile(icon = ImageVector.vectorResource(iconRes), color = tileColor)
        }
    )
}

/**
 * The "How To Use" group: a short, scannable list of the gestures that are not self-evident.
 */
@Composable
internal fun AboutHowToUseSection(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val rows = listOf(
        Triple(R.drawable.ic_spec_person, colorScheme.primary, R.string.about_howto_nickname),
        Triple(R.drawable.ic_spec_globe, palette.accentPurple, R.string.about_howto_channels),
        Triple(R.drawable.ic_spec_people, palette.link, R.string.about_howto_people),
        Triple(R.drawable.ic_spec_bookmark_outline, palette.ecashEnd, R.string.about_howto_bookmark),
        Triple(R.drawable.ic_spec_mention, palette.accentOrange, R.string.about_howto_mention),
        Triple(R.drawable.ic_spec_command, colorScheme.onSurfaceVariant, R.string.about_howto_commands),
        Triple(R.drawable.ic_spec_waveform, colorScheme.error, R.string.about_howto_panic),
    )

    GroupedSection(
        title = stringResource(R.string.about_how_to_use_heading),
        modifier = modifier.padding(top = 24.dp)
    ) {
        rows.forEachIndexed { index, (icon, tile, text) ->
            if (index > 0) GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
            AboutInfoRow(iconRes = icon, tileColor = tile, title = stringResource(text))
        }
    }
}

/**
 * Capability list: what bitchat does, one grouped row per promise.
 */
@Composable
internal fun AboutFeatureCard(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val features = listOf(
        FeatureSpec(R.drawable.ic_spec_wifi_off, colorScheme.primary, R.string.about_offline_mesh_title, R.string.about_offline_mesh_desc),
        FeatureSpec(R.drawable.ic_spec_lock, palette.link, R.string.about_e2e_title, R.string.about_e2e_desc),
        FeatureSpec(R.drawable.ic_spec_globe, palette.accentPurple, R.string.about_online_geohash_title, R.string.about_online_geohash_desc),
        FeatureSpec(R.drawable.ic_spec_eye_off, colorScheme.onSurfaceVariant, R.string.about_no_tracking_title, R.string.about_no_tracking_desc),
    )

    GroupedSection(
        title = stringResource(R.string.about_section_about),
        modifier = modifier.padding(top = 24.dp)
    ) {
        features.forEachIndexed { index, feature ->
            if (index > 0) GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
            AboutInfoRow(
                iconRes = feature.iconRes,
                tileColor = feature.tileColor,
                title = stringResource(feature.titleRes),
                subtitle = stringResource(feature.descRes)
            )
        }
    }
}

private data class FeatureSpec(
    @DrawableRes val iconRes: Int,
    val tileColor: Color,
    val titleRes: Int,
    val descRes: Int,
)

/**
 * Small rounded pill, e.g. the `Recommended` badge beside the Tor routing toggle.
 */
@Composable
internal fun BitchatBadge(
    text: String,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(colorScheme.primary.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.primary,
            maxLines = 1
        )
    }
}

// MARK: - Shared bottom-sheet primitives

/** Horizontal inset for sheet content. Cards inset from here; labels align to the same edge. */
internal val SheetHorizontalPadding = 16.dp

/**
 * Section label used across the sheets, e.g. `Bookmarked`, `Nearby`, `On location`.
 */
@Composable
internal fun SheetSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    SectionTitle(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SheetHorizontalPadding + 4.dp,
                end = SheetHorizontalPadding + 4.dp,
                top = 20.dp,
                bottom = 8.dp
            )
    )
}

/**
 * Circular badge holding a section's icon, used at the top of the sheets.
 */
@Composable
internal fun SheetHeaderBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(LocalBitchatPalette.current.card),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
    }
}

/**
 * Full-width destructive action, e.g. `Remove location access`.
 *
 * A soft tinted pill rather than a solid red button: the action is legitimate but rarely
 * wanted, and a solid red block would dominate the sheet. No outline; the tint separates it.
 */
@Composable
internal fun SheetDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (isDestructive) colorScheme.error else colorScheme.primary

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
        shape = CircleShape,
        color = accent.copy(alpha = 0.12f)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = accent,
                textAlign = TextAlign.Center
            )
        }
    }
}
