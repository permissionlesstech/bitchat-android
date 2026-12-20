package com.bitchat.android.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.hotspot.HotspotActivity
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.ThemePreference
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.util.ShareableApkVariant
import com.bitchat.android.util.UniversalApkManager
import com.bitchat.android.util.downloadPhaseLabel

/**
 * One settings toggle: glyph tile, title over subtitle, ink switch.
 *
 * The whole row is the toggle (one accessibility node with the Switch role), so the 56dp row is
 * the touch target rather than the small switch beside it.
 */
@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    statusIndicator: (@Composable () -> Unit)? = null
) {
    val palette = LocalBitchatPalette.current

    // Colours cross-fade so a row becoming available (Tor finishing bootstrap) eases in rather
    // than popping.
    val iconTint by animateColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowIcon"
    )
    val titleColor by animateColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowTitle"
    )
    val subtitleColor by animateColorAsState(
        targetValue = if (enabled) palette.inkMuted else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowSubtitle"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperRowIcon(icon = icon, tint = iconTint)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor
                )
                statusIndicator?.invoke()
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor
            )
        }
        PaperSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Detail block revealed under a row inside a group, aligned with the row's text column. */
@Composable
private fun RowDetail(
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
            label = label,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun LanguageMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalBitchatPalette.current
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.ink
            )
        },
        onClick = onClick,
        trailingIcon = {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = palette.ink,
                )
            }
        },
    )
}

/**
 * The About / Settings sheet.
 *
 * Opens on an identity card for the app, then a two-way switch between reading material (what
 * bitchat is and how to drive it) and grouped settings cards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    onShowDebug: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Get version name from package info
    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            "1.0.0" // fallback version
        }
    }

    val lazyListState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 0.98f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    )

    val palette = LocalBitchatPalette.current
    var selectedTab by remember { mutableStateOf(AboutTab.Info) }

    if (isPresented) {
        BitchatScreenContainer(
            modifier = modifier
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 60.dp, bottom = 32.dp),
                ) {
                    // Header: the app's identity card.
                    item(key = "hero") {
                        AboutHero(versionName = versionName ?: "")
                    }

                    item(key = "tabs") {
                        AboutTabBar(
                            selected = selectedTab,
                            onSelect = { selectedTab = it },
                            modifier = Modifier.padding(top = PaperSpacing.Group)
                        )
                    }

                    if (selectedTab == AboutTab.Info) {
                        // What the app is, then how to drive it. Both are reference material a
                        // new user reads once, so they belong on the same tab.
                        item(key = "features") {
                            Column {
                                AboutSectionLabel(text = stringResource(R.string.about_section_about))
                                AboutFeatureCard()
                            }
                        }

                        item(key = "how_to_use") {
                            AboutHowToUseSection()
                        }
                    }

                    if (selectedTab == AboutTab.Settings) {
                        item(key = "appearance") {
                            AppearanceGroup()
                        }

                        item(key = "language") {
                            LanguageGroup()
                        }

                        item(key = "settings") {
                            GeneralSettingsGroup()
                        }

                        item(key = "network") {
                            NetworkGroup()
                        }

                        item(key = "share") {
                            ShareAppGroup()
                        }
                    }

                    // Footer
                    item(key = "footer") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = AboutHorizontalPadding,
                                    end = AboutHorizontalPadding,
                                    top = 28.dp
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            if (selectedTab == AboutTab.Settings && onShowDebug != null) {
                                PaperButton(
                                    text = stringResource(R.string.about_debug_settings),
                                    onClick = onShowDebug,
                                    style = PaperButtonStyle.Tonal,
                                    leadingIcon = Icons.Outlined.BugReport,
                                    compact = true
                                )
                            }
                            MonoLabel(
                                text = stringResource(R.string.about_footer),
                                maxLines = 2,
                                style = PaperType.monoLabel.copy(textAlign = TextAlign.Center)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }

                // Top bar: only the way out (back as a page, close as a sheet); it gains a paper
                // backing once content scrolls beneath it.
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(palette.paper.copy(alpha = topBarAlpha))
                ) {
                    if (LocalPresentation.current == Presentation.Page) {
                        BackButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(horizontal = AboutHorizontalPadding),
                        )
                    } else {
                        val dismiss = LocalSheetDismiss.current
                        CloseButton(
                            onClick = { dismiss?.invoke() ?: onDismiss() },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(horizontal = AboutHorizontalPadding),
                        )
                    }
                }
            }
        }
    }
}

/** Theme and transcript style, each a segmented choice. */
@Composable
private fun AppearanceGroup() {
    val context = LocalContext.current
    val themePref by ThemePreferenceManager.themeFlow.collectAsState()
    val chatUiMode by ChatUiModeManager.modeFlow.collectAsState()

    val systemLabel = stringResource(R.string.about_system)
    val lightLabel = stringResource(R.string.about_light)
    val darkLabel = stringResource(R.string.about_dark)
    val bubblesLabel = stringResource(R.string.chat_ui_bubbles)
    val matrixLabel = stringResource(R.string.chat_ui_matrix)

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_section_theme)
    ) {
        AppearanceChoiceRow(
            icon = Icons.Outlined.Contrast,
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
            icon = Icons.Outlined.ChatBubbleOutline,
            options = listOf(ChatUiMode.Bubbles, ChatUiMode.Matrix),
            selected = chatUiMode,
            onSelect = { ChatUiModeManager.set(context, it) },
            label = {
                when (it) {
                    ChatUiMode.Bubbles -> bubblesLabel
                    ChatUiMode.Matrix -> matrixLabel
                }
            }
        )
    }
}

/** App language, picked from a menu anchored to the row. */
@Composable
private fun LanguageGroup() {
    val context = LocalContext.current
    val palette = LocalBitchatPalette.current
    val supportedLanguages = remember(context) {
        LanguagePreferenceManager.supportedLanguages(context)
    }
    var selectedLanguageTag by remember {
        mutableStateOf(LanguagePreferenceManager.currentLanguageTag())
    }
    var showLanguagePicker by remember { mutableStateOf(false) }

    val selectedLanguageName = supportedLanguages
        .firstOrNull { it.languageTag == selectedLanguageTag }
        ?.endonym
        ?: stringResource(R.string.about_system_default)

    Column(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val rowWidth = maxWidth
            PaperGroup(title = stringResource(R.string.about_language)) {
                PaperRow(
                    title = stringResource(R.string.about_app_language),
                    leading = { PaperRowIcon(Icons.Outlined.Language) },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.width(rowWidth * 0.45f)
                        ) {
                            Text(
                                text = selectedLanguageName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.Filled.UnfoldMore,
                                contentDescription = null,
                                tint = palette.inkFaint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    onClick = { showLanguagePicker = true }
                )
            }
            DropdownMenu(
                expanded = showLanguagePicker,
                onDismissRequest = { showLanguagePicker = false },
                modifier = Modifier.width(rowWidth),
                shape = PaperShapes.CardSmall,
                containerColor = palette.card,
                tonalElevation = 0.dp,
            ) {
                LanguageMenuItem(
                    label = stringResource(R.string.about_system_default),
                    selected = selectedLanguageTag.isEmpty(),
                    onClick = {
                        showLanguagePicker = false
                        if (selectedLanguageTag.isNotEmpty()) {
                            selectedLanguageTag = ""
                            LanguagePreferenceManager.setLanguage("")
                        }
                    },
                )
                PaperDivider()
                supportedLanguages.forEach { language ->
                    LanguageMenuItem(
                        label = language.endonym,
                        selected = selectedLanguageTag == language.languageTag,
                        onClick = {
                            showLanguagePicker = false
                            if (language.languageTag != selectedLanguageTag) {
                                selectedLanguageTag = language.languageTag
                                LanguagePreferenceManager.setLanguage(language.languageTag)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Background mode, push-to-talk, proof of work (with its difficulty) and the spam filter. */
@Composable
private fun GeneralSettingsGroup() {
    val context = LocalContext.current
    val palette = LocalBitchatPalette.current

    LaunchedEffect(Unit) { PoWPreferenceManager.init(context) }
    val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
    val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()
    val spamFilterEnabled by SpamFilterPreferences.enabled.collectAsState()
    var backgroundEnabled by remember { mutableStateOf(com.bitchat.android.service.MeshServicePreferences.isBackgroundEnabled(true)) }
    var liveVoiceEnabled by remember {
        mutableStateOf(com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context))
    }

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_section_settings)
    ) {
        // Background Mode Toggle
        SettingsToggleRow(
            icon = Icons.Filled.Bluetooth,
            title = stringResource(R.string.about_background_title),
            subtitle = stringResource(R.string.about_background_desc),
            checked = backgroundEnabled,
            onCheckedChange = { enabled ->
                backgroundEnabled = enabled
                com.bitchat.android.service.MeshServicePreferences.setBackgroundEnabled(enabled)
                if (!enabled) {
                    com.bitchat.android.service.MeshForegroundService.stop(context)
                } else {
                    com.bitchat.android.service.MeshForegroundService.start(context)
                }
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        SettingsToggleRow(
            icon = Icons.Filled.Mic,
            title = "Live push-to-talk",
            subtitle = "Play voice bursts live on the mesh; voice notes are always sent on release",
            checked = liveVoiceEnabled,
            onCheckedChange = { enabled ->
                liveVoiceEnabled = enabled
                com.bitchat.android.features.voice.LiveVoicePreferences.setEnabled(context, enabled)
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        // Proof of Work Toggle, with its difficulty revealed underneath while it is on.
        SettingsToggleRow(
            icon = Icons.Filled.Speed,
            title = stringResource(R.string.about_pow),
            subtitle = stringResource(R.string.about_pow_tip),
            checked = powEnabled,
            onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
        )
        RowDetail(visible = powEnabled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.sunken, PaperShapes.Well)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.about_difficulty),
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                        modifier = Modifier.weight(1f)
                    )
                    AnimatedCountLabel(
                        count = powDifficulty,
                        text = stringResource(
                            R.string.about_difficulty_value,
                            powDifficulty,
                            NostrProofOfWork.estimateMiningTime(powDifficulty)
                        ),
                        style = PaperType.monoValue,
                        color = palette.inkMuted
                    )
                }

                Slider(
                    value = powDifficulty.toFloat(),
                    onValueChange = { PoWPreferenceManager.setPowDifficulty(it.toInt()) },
                    valueRange = 0f..32f,
                    steps = 31,
                    colors = paperSliderColors()
                )

                AnimatedCountLabel(
                    count = powDifficulty,
                    text = when {
                        powDifficulty == 0 -> stringResource(R.string.about_pow_desc_none)
                        powDifficulty <= 8 -> stringResource(R.string.about_pow_desc_very_low)
                        powDifficulty <= 12 -> stringResource(R.string.about_pow_desc_low)
                        powDifficulty <= 16 -> stringResource(R.string.about_pow_desc_medium)
                        powDifficulty <= 20 -> stringResource(R.string.about_pow_desc_high)
                        powDifficulty <= 24 -> stringResource(R.string.about_pow_desc_very_high)
                        else -> stringResource(R.string.about_pow_desc_extreme)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }

        PaperDivider(startInset = PaperRowDividerInset)

        // Spam Filter Toggle
        SettingsToggleRow(
            icon = Icons.Filled.FilterAlt,
            title = stringResource(R.string.about_spam_filter_title),
            subtitle = stringResource(R.string.about_spam_filter_desc),
            checked = spamFilterEnabled,
            onCheckedChange = { SpamFilterPreferences.setEnabled(it) }
        )
    }
}

/** Tor routing (with live status) and the mesh bridge. */
@Composable
private fun NetworkGroup() {
    val context = LocalContext.current
    val palette = LocalBitchatPalette.current

    val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
    val torProvider = remember { ArtiTorManager.getInstance() }
    val torStatus by torProvider.statusFlow.collectAsState()
    val torAvailable = remember { torProvider.isTorAvailable() }
    val torStatusColor = when {
        torStatus.running && torStatus.bootstrapPercent >= 100 -> palette.accentGreen
        torStatus.running -> palette.accentOrange
        else -> palette.accentRed
    }

    val bridgeRuntime = remember(context) {
        com.bitchat.android.bridge.BridgeRuntime.getInstance(context)
    }
    val bridgeState by bridgeRuntime.uiState.collectAsStateWithLifecycle()

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_network),
        footer = if (!torAvailable) stringResource(R.string.tor_not_available_in_this_build) else null
    ) {
        // Tor Toggle
        SettingsToggleRow(
            icon = Icons.Filled.Security,
            title = stringResource(R.string.about_tor_title),
            subtitle = stringResource(R.string.about_tor_route),
            checked = torMode.value == TorMode.ON,
            onCheckedChange = { enabled ->
                if (torAvailable) {
                    torMode.value = if (enabled) TorMode.ON else TorMode.OFF
                    TorPreferenceManager.set(context, torMode.value)
                }
            },
            enabled = torAvailable,
            statusIndicator = if (torMode.value == TorMode.ON) {
                { PaperDot(color = torStatusColor) }
            } else null
        )
        RowDetail(visible = torMode.value == TorMode.ON) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.sunken, PaperShapes.Well)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PaperDot(color = torStatusColor)
                    Text(
                        text = if (torStatus.running) {
                            stringResource(R.string.about_tor_connected, torStatus.bootstrapPercent)
                        } else {
                            stringResource(R.string.about_tor_disconnected)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink
                    )
                }
                if (torStatus.lastLogLine.isNotEmpty()) {
                    Text(
                        text = torStatus.lastLogLine.take(120),
                        style = PaperType.monoValue,
                        color = palette.inkFaint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        PaperDivider(startInset = PaperRowDividerInset)

        // Mesh Bridge & Internet Gateway Toggle (unified, off by default)
        SettingsToggleRow(
            icon = Icons.Filled.Hub,
            title = stringResource(R.string.about_mesh_bridge_title),
            subtitle = stringResource(R.string.about_mesh_bridge_desc),
            checked = bridgeState.enabled,
            onCheckedChange = { enabled ->
                bridgeRuntime.setEnabled(enabled)
            },
            statusIndicator = if (bridgeState.enabled) {
                {
                    PaperDot(
                        color = if (bridgeState.activeCell != null) palette.accentGreen else palette.inkFaint
                    )
                }
            } else null
        )
        RowDetail(visible = bridgeState.enabled) {
            Text(
                text = bridgeState.activeCell?.let { cell ->
                    stringResource(R.string.about_mesh_bridge_cell, cell)
                } ?: stringResource(R.string.about_mesh_bridge_no_cell),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted
            )
        }
    }
}

/** Preparing the APK for offline sharing, and the two ways to hand it over. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareAppGroup() {
    val context = LocalContext.current
    val palette = LocalBitchatPalette.current

    val apkViewModel: ApkDownloadViewModel = viewModel()
    val apkUiState by apkViewModel.state.collectAsStateWithLifecycle()
    val apkStatus = apkUiState.apkStatus
    val releaseStatus = apkUiState.releaseStatus
    val downloadProgress = apkUiState.downloadProgress
    val shareableApk = when (apkStatus) {
        is ApkPreparationStatus.Ready -> apkStatus
        is ApkPreparationStatus.Downloading ->
            apkStatus.shareableFallback
        else -> null
    }
    val availableUpdate = (releaseStatus as? ApkReleaseStatus.Known)
        ?.takeIf { it.isNewerThanSharedApk }

    // Handle one-shot effects (navigation, toasts, share intents)
    LaunchedEffect(Unit) {
        apkViewModel.onEvent(ApkUiEvent.CheckStatus)
        apkViewModel.effect.collect { effect ->
            when (effect) {
                is ApkUiEffect.NavigateToHotspot -> {
                    val intent = Intent(context, HotspotActivity::class.java)
                    intent.putExtra(HotspotActivity.EXTRA_APK_PATH, effect.apkPath)
                    context.startActivity(intent)
                }
                is ApkUiEffect.ShareApk -> {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.android.package-archive"
                        putExtra(Intent.EXTRA_STREAM, effect.apkUri)
                        clipData = android.content.ClipData.newRawUri("", effect.apkUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(intent, effect.chooserTitle).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(chooser)
                }
                is ApkUiEffect.ShowToast -> {
                    Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.share_bitchat_title)
    ) {
        // Prepare App for Sharing Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                // Enabled by the same mapping that decides what the tap does, so the row can
                // never look tappable and do nothing.
                .clickable(
                    enabled = prepareRowTapAction(
                        apkStatus,
                        releaseStatus
                    ) != null,
                    role = Role.Button
                ) {
                    apkViewModel.onEvent(ApkUiEvent.PrepareRowClicked)
                }
                .padding(start = PaperSpacing.Card, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            PaperRowIcon(
                icon = if (shareableApk != null) {
                    Icons.Default.Share
                } else {
                    Icons.Default.CloudDownload
                }
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (shareableApk != null) {
                            stringResource(R.string.prepare_apk_ready_title)
                        } else {
                            stringResource(R.string.prepare_apk_title)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.ink,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (availableUpdate != null) {
                        TooltipBox(
                            positionProvider = TooltipDefaults
                                .rememberTooltipPositionProvider(),
                            tooltip = {
                                PlainTooltip {
                                    Text(
                                        stringResource(
                                            R.string.prepare_apk_update_available,
                                            availableUpdate.version
                                        )
                                    )
                                }
                            },
                            state = rememberTooltipState()
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(start = 2.dp)
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        apkViewModel.onEvent(
                                            ApkUiEvent.DownloadUniversalClicked
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = stringResource(
                                        R.string.prepare_apk_update_warning
                                    ),
                                    tint = palette.accentOrange,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                Text(
                    text = when (val status = apkStatus) {
                        is ApkPreparationStatus.Loading -> stringResource(R.string.checking)
                        is ApkPreparationStatus.NotDownloaded ->
                            stringResource(
                                R.string.prepare_apk_status_not_downloaded
                            )
                        is ApkPreparationStatus.Ready -> {
                            val source = when {
                                status.source == UniversalApkManager.ApkSource.DOWNLOADED ->
                                    stringResource(R.string.prepare_apk_source_downloaded)
                                status.variant == ShareableApkVariant.ARM64 ->
                                    stringResource(R.string.prepare_apk_source_installed_arm64)
                                else ->
                                    stringResource(R.string.prepare_apk_source_installed)
                            }
                            stringResource(
                                R.string.prepare_apk_ready_detail,
                                status.version,
                                status.sizeMB,
                                source
                            )
                        }
                        is ApkPreparationStatus.Downloading ->
                            // Only the transfer has a percentage worth showing; the other
                            // phases are named instead of pretending to be at 0%.
                            if (status.phase.hasMeasurableProgress) {
                                stringResource(R.string.prepare_apk_status_downloading, downloadProgress)
                            } else {
                                stringResource(downloadPhaseLabel(status.phase))
                            }
                        is ApkPreparationStatus.Resumable ->
                            stringResource(
                                R.string.prepare_apk_status_resumable,
                                context.resolveApkFailureMessage(
                                    status.failure
                                ),
                                status.progressPercent
                            )
                        is ApkPreparationStatus.Error ->
                            context.resolveApkFailureMessage(
                                status.failure
                            )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when (apkStatus) {
                        is ApkPreparationStatus.Error -> palette.accentRed
                        is ApkPreparationStatus.Resumable -> palette.ink
                        else -> palette.inkMuted
                    }
                )

                // Progress lives in the column, not the trailing slot, which leaves that slot
                // free for a single control.
                ApkDownloadProgressBar(
                    status = apkStatus,
                    progressPercent = downloadProgress
                )
            }

            // One control, one width, in every state. The progress readout lives in the
            // column above, so nothing else competes for this slot.
            when (apkStatus) {
                is ApkPreparationStatus.Downloading ->
                    ApkPrepareRowIconButton(
                        icon = Icons.Default.Close,
                        description = stringResource(
                            R.string.prepare_apk_stop
                        ),
                        onClick = {
                            apkViewModel.onEvent(
                                ApkUiEvent.CancelDownload
                            )
                        }
                    )
                is ApkPreparationStatus.Ready -> {
                    if (
                        apkStatus.source ==
                        UniversalApkManager.ApkSource.INSTALLED
                    ) {
                        ApkPrepareRowIconButton(
                            icon = Icons.Default.CloudDownload,
                            description = stringResource(
                                R.string.prepare_apk_get_universal
                            ),
                            onClick = {
                                apkViewModel.onEvent(
                                    ApkUiEvent.DownloadUniversalClicked
                                )
                            }
                        )
                    } else if (
                        apkStatus.source ==
                        UniversalApkManager.ApkSource.DOWNLOADED
                    ) {
                        ApkPrepareRowIconButton(
                            icon = Icons.Default.Delete,
                            description = stringResource(
                                R.string.prepare_apk_button_delete
                            ),
                            onClick = {
                                apkViewModel.onEvent(
                                    ApkUiEvent.DeleteClicked
                                )
                            },
                            tint = palette.accentRed
                        )
                    }
                }
                is ApkPreparationStatus.Resumable,
                is ApkPreparationStatus.Error ->
                    ApkPrepareRowIconButton(
                        icon = Icons.Default.Refresh,
                        description = stringResource(
                            R.string.prepare_apk_retry
                        ),
                        onClick = {
                            apkViewModel.onEvent(
                                ApkUiEvent.PrepareRowClicked
                            )
                        }
                    )
                else -> {}
            }
        }

        // A GitHub update is optional. Keep sharing visible while the replacement downloads or
        // while metadata refreshes.
        val canShareAPK = shareableApk != null

        AnimatedVisibility(
            visible = canShareAPK,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column {
                PaperDivider(startInset = PaperRowDividerInset)

                // === Share via Hotspot Row ===
                PaperRow(
                    title = stringResource(R.string.hotspot_share_via),
                    subtitle = stringResource(R.string.hotspot_share_via_subtitle),
                    leading = { PaperRowIcon(Icons.Default.Wifi) },
                    trailing = { RowChevron() },
                    onClick = { apkViewModel.onEvent(ApkUiEvent.HotspotShareClicked) }
                )

                PaperDivider(startInset = PaperRowDividerInset)

                // === Share via Bluetooth/Email Row (Fallback) ===
                PaperRow(
                    title = stringResource(R.string.hotspot_share_other),
                    subtitle = stringResource(R.string.hotspot_share_other_subtitle),
                    leading = { PaperRowIcon(Icons.Default.Bluetooth) },
                    trailing = { RowChevron() },
                    onClick = { apkViewModel.onEvent(ApkUiEvent.AppShareClicked) }
                )

                // APK Share Dialog
                ApkShareExplanationDialog(
                    show = apkUiState.showShareApkDialog,
                    onConfirm = {
                        apkViewModel.onEvent(ApkUiEvent.ConfirmAppShare)
                    },
                    onDismiss = { apkViewModel.onEvent(ApkUiEvent.DismissShareDialog) }
                )
            }
        }
    }

    // Prepare Dialog
    if (apkUiState.showPrepareDialog) {
        PaperAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
            icon = Icons.Default.CloudDownload,
            title = stringResource(
                if (availableUpdate != null) {
                    R.string.prepare_apk_update_dialog_title
                } else {
                    R.string.prepare_apk_dialog_title
                }
            ),
            text = if (availableUpdate != null) {
                stringResource(
                    R.string.prepare_apk_update_dialog_message,
                    availableUpdate.version,
                    availableUpdate.sizeMB
                )
            } else {
                stringResource(
                    R.string.prepare_apk_dialog_message_unknown_size
                )
            },
            confirm = PaperDialogAction(
                text = stringResource(R.string.prepare_apk_dialog_confirm),
                onClick = { apkViewModel.onEvent(ApkUiEvent.ConfirmDownload) }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
                style = PaperButtonStyle.Text
            )
        )
    }

    // Delete Dialog
    if (apkUiState.showDeleteDialog) {
        val sizeMB = (apkStatus as? ApkPreparationStatus.Ready)?.sizeMB ?: 0
        PaperAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
            icon = Icons.Default.Delete,
            title = stringResource(R.string.prepare_apk_delete_confirm),
            text = stringResource(R.string.prepare_apk_delete_message, sizeMB),
            confirm = PaperDialogAction(
                text = stringResource(R.string.prepare_apk_button_delete),
                onClick = { apkViewModel.onEvent(ApkUiEvent.ConfirmDelete) },
                style = PaperButtonStyle.Destructive
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
                style = PaperButtonStyle.Text
            )
        )
    }
}

/** Trailing disclosure glyph for rows that open another screen. */
@Composable
private fun RowChevron() {
    Icon(
        imageVector = Icons.Default.ChevronRight,
        contentDescription = null,
        tint = LocalBitchatPalette.current.inkFaint,
        modifier = Modifier.size(20.dp)
    )
}

/**
 * Password prompt dialog for password-protected channels
 * Kept as dialog since it requires user input
 */
@Composable
fun PasswordPromptDialog(
    show: Boolean,
    channelName: String?,
    passwordInput: String,
    onPasswordChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (show && channelName != null) {
        val palette = LocalBitchatPalette.current

        PaperAlertDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.pwd_prompt_title),
            confirm = PaperDialogAction(
                text = stringResource(R.string.join),
                onClick = onConfirm
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = onDismiss,
                style = PaperButtonStyle.Text
            ),
            content = {
                Text(
                    text = stringResource(R.string.pwd_prompt_message, channelName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = onPasswordChange,
                    label = { Text(stringResource(R.string.pwd_label), style = MaterialTheme.typography.bodyMedium) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    singleLine = true,
                    shape = PaperShapes.Well,
                    colors = paperTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        )
    }
}


/**
 * Dialog explaining APK sharing feature before sharing
 */
@Composable
private fun ApkShareExplanationDialog(
    show: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (show) {
        val palette = LocalBitchatPalette.current

        PaperAlertDialog(
            onDismissRequest = onDismiss,
            icon = Icons.Default.Share,
            title = stringResource(R.string.share_apk_title),
            confirm = PaperDialogAction(
                text = stringResource(R.string.share_apk_confirm),
                onClick = onConfirm
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = onDismiss,
                style = PaperButtonStyle.Text
            ),
            content = {
                Text(
                    text = stringResource(R.string.share_apk_explanation),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )

                // Receiver instructions in a sunken well.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.sunken, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.share_apk_receiver_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
            }
        )
    }
}
