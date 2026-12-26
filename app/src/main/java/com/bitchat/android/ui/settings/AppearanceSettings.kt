package com.bitchat.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.ThemePreference
import com.bitchat.android.ui.theme.ThemePreferenceManager

/** A labelled row holding a [PaperSegmented] choice inside the appearance card. */
@Composable
private fun <T> AppearanceChoiceRow(
    icon: ImageVector,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperRowIcon(icon = icon)
        PaperSegmented(
            options = options,
            selected = selected,
            onSelect = onSelect,
            label = { label(it) },
            modifier = Modifier.weight(1f)
        )
    }
}

/** Theme and transcript style, each a segmented choice. */
@Composable
internal fun AppearanceGroup(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val themePref by ThemePreferenceManager.themeFlow.collectAsState()
    val chatUiMode by ChatUiModeManager.modeFlow.collectAsState()

    val systemLabel = stringResource(R.string.about_system)
    val lightLabel = stringResource(R.string.about_light)
    val darkLabel = stringResource(R.string.about_dark)
    val paperLabel = stringResource(R.string.chat_ui_paper)
    val matrixLabel = stringResource(R.string.chat_ui_matrix)

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_section_theme)
    ) {
        AppearanceChoiceRow(
            icon = PaperIcons.Contrast,
            options = listOf(ThemePreference.System, ThemePreference.Light, ThemePreference.Dark),
            selected = themePref,
            onSelect = { ThemePreferenceManager.set(context, it) },
            label = {
                when (it) {
                    ThemePreference.System -> systemLabel
                    ThemePreference.Light -> lightLabel
                    ThemePreference.Dark -> darkLabel
                }
            }
        )
        PaperDivider(startInset = PaperRowDividerInset)
        AppearanceChoiceRow(
            icon = PaperIcons.Palette,
            options = listOf(ChatUiMode.Paper, ChatUiMode.Matrix),
            selected = chatUiMode,
            onSelect = { ChatUiModeManager.set(context, it) },
            label = {
                when (it) {
                    ChatUiMode.Paper -> paperLabel
                    ChatUiMode.Matrix -> matrixLabel
                }
            }
        )
    }
}
