package com.bitchat.android.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.icon.BitChatIcon
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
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

/** Inset for dividers between [PaperRow]s that carry a leading glyph. */
internal val PaperRowDividerInset = PaperRowIconInset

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
        color = LocalPaperPalette.current.sectionLabel,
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
 * App identity card: the bare logo, the wordmark in sans, the tagline and the version
 * as a quiet mono label.
 */
@Composable
internal fun AboutHero(
    versionName: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current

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
            Icon(
                imageVector = BitChatIcon,
                contentDescription = null,
                tint = palette.action,
                modifier = Modifier.size(52.dp)
            )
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

/** A read-only row: a glyph, a title and an optional muted body that may wrap freely. */
@Composable
private fun AboutReadingRow(
    @DrawableRes iconRes: Int,
    title: String,
    body: String? = null,
) {
    // The rows of the settings next door, so the two tabs read as one page.
    PaperRow(
        title = title,
        subtitle = body,
        subtitleMaxLines = Int.MAX_VALUE,
        leading = { PaperRowIcon(iconRes = iconRes) }
    )
}

/**
 * The "How To Use" group: a short, scannable list of the gestures that are not self-evident.
 */
@Composable
internal fun AboutHowToUseSection(modifier: Modifier = Modifier) {
    val items = listOf(
        R.drawable.ic_spec_person to R.string.about_howto_nickname,
        R.drawable.ic_spec_globe to R.string.about_howto_channels,
        R.drawable.ic_spec_chat_bubbles to R.string.about_howto_people,
        R.drawable.ic_spec_bookmark_outline to R.string.about_howto_bookmark,
        R.drawable.ic_spec_mention to R.string.about_howto_mention,
        R.drawable.ic_spec_command to R.string.about_howto_commands,
        R.drawable.ic_spec_panic to R.string.about_howto_panic,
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
 * What the app is: four capabilities, each a glyph, a title and one explanatory line.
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

/** Detail block revealed under a row inside a group, aligned with the row's text column. */
@Composable
internal fun RowDetail(
    visible: Boolean,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PaperRowDividerInset, end = PaperSpacing.Card, bottom = 14.dp)
        ) {
            content()
        }
    }
}

/** Trailing disclosure glyph for rows that open another screen. */
@Composable
internal fun RowChevron() {
    Icon(
        imageVector = PaperIcons.ChevronRight,
        contentDescription = null,
        tint = LocalPaperPalette.current.inkFaint,
        modifier = Modifier.size(20.dp)
    )
}
