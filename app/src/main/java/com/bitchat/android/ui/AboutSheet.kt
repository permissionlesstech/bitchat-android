package com.bitchat.android.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.core.ui.component.polished.BitchatTextField
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.hotspot.HotspotActivity
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.ThemePreference
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.util.ShareableApkVariant
import com.bitchat.android.util.UniversalApkManager
import com.bitchat.android.util.downloadPhaseLabel

/** Text inset of a row that leads with an [IconTile]: row padding + tile + gap. */
private val IconRowTextInset = GroupedRowDividerInsetWithIcon

@Composable
private fun LanguageMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        onClick = onClick,
        trailingIcon = {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
    )
}

/** Small coloured dot for a live status (Tor bootstrap). */
@Composable
private fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
    )
}

/**
 * The About / Settings sheet: hero identity, an Info | Settings switch, then grouped cards in
 * the iOS Settings idiom (icon tiles, switch rows, footers that spell out consequences).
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

    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    var selectedTab by remember { mutableStateOf(AboutTab.Info) }
    val supportedLanguages = remember(context) {
        LanguagePreferenceManager.supportedLanguages(context)
    }
    var selectedLanguageTag by remember {
        mutableStateOf(LanguagePreferenceManager.currentLanguageTag())
    }
    var showLanguagePicker by remember { mutableStateOf(false) }

    if (isPresented) {
        BitchatBottomSheet(
            modifier = modifier,
            onDismissRequest = onDismiss,
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 40.dp, bottom = 32.dp),
                ) {
                    item(key = "hero") {
                        AboutHero(versionName = versionName ?: "")
                    }

                    item(key = "tabs") {
                        AboutTabBar(
                            selected = selectedTab,
                            onSelect = { selectedTab = it },
                            modifier = Modifier.padding(top = 24.dp)
                        )
                    }

                    if (selectedTab == AboutTab.Info) {
                        // What the app is, then how to drive it. Both are reference material a
                        // new user reads once, so they belong on the same tab.
                        item(key = "features") {
                            AboutFeatureCard()
                        }

                        item(key = "how_to_use") {
                            AboutHowToUseSection()
                        }
                    }

                    if (selectedTab == AboutTab.Settings) {
                        // MARK: Appearance — theme and chat style
                        item(key = "appearance") {
                            val themePref by ThemePreferenceManager.themeFlow.collectAsState()
                            val chatUiMode by ChatUiModeManager.modeFlow.collectAsState()
                            GroupedSection(
                                title = stringResource(R.string.about_section_theme),
                                modifier = Modifier.padding(top = 24.dp),
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                BitchatSegmentedControl(
                                    options = listOf(
                                        stringResource(R.string.about_system),
                                        stringResource(R.string.about_light),
                                        stringResource(R.string.about_dark),
                                    ),
                                    selectedIndex = when {
                                        themePref.isLight -> 1
                                        themePref.isDark -> 2
                                        else -> 0
                                    },
                                    onSelect = { index ->
                                        ThemePreferenceManager.set(
                                            context,
                                            when (index) {
                                                1 -> ThemePreference.Light
                                                2 -> ThemePreference.Dark
                                                else -> ThemePreference.System
                                            }
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(10.dp))
                                // Bubbles first: it is the default, modern layout. Matrix keeps
                                // the terminal-style transcript for those who prefer it.
                                BitchatSegmentedControl(
                                    options = listOf(
                                        stringResource(R.string.chat_ui_bubbles),
                                        stringResource(R.string.chat_ui_matrix),
                                    ),
                                    selectedIndex = if (chatUiMode.isMatrix) 1 else 0,
                                    onSelect = { index ->
                                        ChatUiModeManager.set(
                                            context,
                                            if (index == 1) ChatUiMode.Matrix else ChatUiMode.Bubbles
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        // MARK: Language
                        item(key = "language") {
                            val selectedLanguageName = supportedLanguages
                                .firstOrNull { it.languageTag == selectedLanguageTag }
                                ?.endonym
                                ?: stringResource(R.string.about_system_default)

                            GroupedSection(
                                title = stringResource(R.string.about_language),
                                modifier = Modifier.padding(top = 24.dp)
                            ) {
                                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                    GroupedRow(
                                        title = stringResource(R.string.about_app_language),
                                        leading = {
                                            IconTile(icon = Icons.Filled.Language, color = palette.link)
                                        },
                                        trailing = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier.widthIn(max = maxWidth * 0.45f)
                                            ) {
                                                Text(
                                                    text = selectedLanguageName,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.End,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                Icon(
                                                    imageVector = Icons.Filled.UnfoldMore,
                                                    contentDescription = null,
                                                    tint = palette.textTertiary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        },
                                        onClick = { showLanguagePicker = true },
                                    )
                                    DropdownMenu(
                                        expanded = showLanguagePicker,
                                        onDismissRequest = { showLanguagePicker = false },
                                        modifier = Modifier.width(maxWidth),
                                        containerColor = colorScheme.surfaceContainerHigh,
                                        shape = MaterialTheme.shapes.medium,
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
                                        GroupedDivider(startInset = 0.dp)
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

                        // MARK: Mesh — background service, push-to-talk, bridge
                        item(key = "mesh") {
                            var backgroundEnabled by remember {
                                mutableStateOf(com.bitchat.android.service.MeshServicePreferences.isBackgroundEnabled(true))
                            }
                            var liveVoiceEnabled by remember {
                                mutableStateOf(com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context))
                            }
                            val bridgeRuntime = remember(context) {
                                com.bitchat.android.bridge.BridgeRuntime.getInstance(context)
                            }
                            val bridgeState by bridgeRuntime.uiState.collectAsStateWithLifecycle()

                            GroupedSection(
                                title = stringResource(R.string.mesh_title),
                                modifier = Modifier.padding(top = 24.dp)
                            ) {
                                SettingsSwitchRow(
                                    icon = Icons.Filled.Bluetooth,
                                    tileColor = palette.link,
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
                                GroupedDivider(startInset = IconRowTextInset)
                                SettingsSwitchRow(
                                    icon = Icons.Filled.Mic,
                                    tileColor = palette.accentOrange,
                                    title = "Live push-to-talk",
                                    subtitle = "Play voice bursts live on the mesh; voice notes are always sent on release",
                                    checked = liveVoiceEnabled,
                                    onCheckedChange = { enabled ->
                                        liveVoiceEnabled = enabled
                                        com.bitchat.android.features.voice.LiveVoicePreferences.setEnabled(context, enabled)
                                    }
                                )
                                GroupedDivider(startInset = IconRowTextInset)
                                // Mesh Bridge & Internet Gateway (unified, off by default)
                                SettingsSwitchRow(
                                    icon = Icons.Filled.Hub,
                                    tileColor = colorScheme.primary,
                                    title = stringResource(R.string.about_mesh_bridge_title),
                                    subtitle = stringResource(R.string.about_mesh_bridge_desc),
                                    checked = bridgeState.enabled,
                                    onCheckedChange = { enabled ->
                                        bridgeRuntime.setEnabled(enabled)
                                    }
                                )
                                AnimatedVisibility(
                                    visible = bridgeState.enabled,
                                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
                                    exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
                                ) {
                                    val activeCell = bridgeState.activeCell
                                    Text(
                                        text = if (activeCell != null) {
                                            stringResource(R.string.about_mesh_bridge_cell, activeCell)
                                        } else {
                                            stringResource(R.string.about_mesh_bridge_no_cell)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        // The cell is a geohash: data, so mono.
                                        fontFamily = if (activeCell != null) BitchatMonoFontFamily else null,
                                        color = colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(
                                            start = IconRowTextInset,
                                            end = 16.dp,
                                            bottom = 12.dp
                                        )
                                    )
                                }
                            }
                        }

                        // MARK: Network — Tor, proof of work, spam filter
                        item(key = "network") {
                            LaunchedEffect(Unit) { PoWPreferenceManager.init(context) }
                            val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
                            val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()
                            val spamFilterEnabled by SpamFilterPreferences.enabled.collectAsState()
                            val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
                            val torProvider = remember { ArtiTorManager.getInstance() }
                            val torStatus by torProvider.statusFlow.collectAsState()
                            val torAvailable = remember { torProvider.isTorAvailable() }

                            GroupedSection(
                                title = stringResource(R.string.about_network),
                                footer = if (!torAvailable) {
                                    stringResource(R.string.tor_not_available_in_this_build)
                                } else {
                                    null
                                },
                                modifier = Modifier.padding(top = 24.dp)
                            ) {
                                SettingsSwitchRow(
                                    icon = Icons.Filled.Security,
                                    tileColor = palette.accentPurple,
                                    title = stringResource(R.string.about_tor_title),
                                    subtitle = stringResource(R.string.about_tor_route),
                                    checked = torMode.value == TorMode.ON,
                                    onCheckedChange = { enabled ->
                                        if (torAvailable) {
                                            torMode.value = if (enabled) TorMode.ON else TorMode.OFF
                                            TorPreferenceManager.set(context, torMode.value)
                                        }
                                    },
                                    enabled = torAvailable
                                )
                                AnimatedVisibility(
                                    visible = torMode.value == TorMode.ON,
                                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
                                    exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
                                ) {
                                    TorStatusDetail(
                                        running = torStatus.running,
                                        bootstrapPercent = torStatus.bootstrapPercent,
                                        lastLogLine = torStatus.lastLogLine
                                    )
                                }
                                GroupedDivider(startInset = IconRowTextInset)
                                SettingsSwitchRow(
                                    icon = Icons.Filled.Speed,
                                    tileColor = palette.link,
                                    title = stringResource(R.string.about_pow),
                                    subtitle = stringResource(R.string.about_pow_tip),
                                    checked = powEnabled,
                                    onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
                                )
                                AnimatedVisibility(
                                    visible = powEnabled,
                                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
                                    exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
                                ) {
                                    PowDifficultyControl(difficulty = powDifficulty)
                                }
                                GroupedDivider(startInset = IconRowTextInset)
                                SettingsSwitchRow(
                                    icon = Icons.Filled.FilterAlt,
                                    tileColor = colorScheme.error,
                                    title = stringResource(R.string.about_spam_filter_title),
                                    subtitle = stringResource(R.string.about_spam_filter_desc),
                                    checked = spamFilterEnabled,
                                    onCheckedChange = { SpamFilterPreferences.setEnabled(it) }
                                )
                            }
                        }

                        // MARK: Share — prepare the APK, then hand it over offline
                        item(key = "share") {
                            GroupedSection(
                                title = stringResource(R.string.share_bitchat_title),
                                footer = stringResource(R.string.share_bitchat_subtitle),
                                modifier = Modifier.padding(top = 24.dp)
                            ) {
                                ShareAppRows()
                            }
                        }

                        if (onShowDebug != null) {
                            item(key = "debug") {
                                GroupedSection(modifier = Modifier.padding(top = 24.dp)) {
                                    GroupedRow(
                                        title = stringResource(R.string.about_debug_settings),
                                        leading = {
                                            IconTile(
                                                icon = Icons.Filled.BugReport,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        },
                                        showChevron = true,
                                        onClick = onShowDebug
                                    )
                                }
                            }
                        }
                    } // end Settings tab

                    // Footer
                    item(key = "footer") {
                        Text(
                            text = stringResource(R.string.about_footer),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textTertiary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = AboutHorizontalPadding,
                                    end = AboutHorizontalPadding,
                                    top = 28.dp,
                                    bottom = 20.dp
                                )
                        )
                    }
                }

                // Floating close bar: transparent over the hero, fills in once content scrolls
                // underneath it.
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(palette.groupedBackground.copy(alpha = topBarAlpha))
                ) {
                    val dismiss = LocalSheetDismiss.current
                    CloseButton(
                        onClick = { dismiss?.invoke() ?: onDismiss() },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 12.dp),
                    )
                }
            }
        }
    }
}

/** Live Tor state shown under the Tor switch while routing is on. */
@Composable
private fun TorStatusDetail(
    running: Boolean,
    bootstrapPercent: Int,
    lastLogLine: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val statusColor = when {
        running && bootstrapPercent >= 100 -> colorScheme.primary
        running -> palette.accentOrange
        else -> colorScheme.error
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = IconRowTextInset, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusDot(color = statusColor)
            Text(
                text = if (running) {
                    stringResource(R.string.about_tor_connected, bootstrapPercent)
                } else {
                    stringResource(R.string.about_tor_disconnected)
                },
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurface
            )
        }
        if (lastLogLine.isNotEmpty()) {
            Text(
                text = lastLogLine.take(120),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = BitchatMonoFontFamily,
                color = palette.textTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Difficulty slider shown under the proof-of-work switch while it is on. */
@Composable
private fun PowDifficultyControl(difficulty: Int) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = IconRowTextInset, end = 16.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.about_difficulty),
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            AnimatedCountLabel(
                count = difficulty,
                text = stringResource(
                    R.string.about_difficulty_value,
                    difficulty,
                    NostrProofOfWork.estimateMiningTime(difficulty)
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = BitchatMonoFontFamily,
                color = colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = difficulty.toFloat(),
            onValueChange = { PoWPreferenceManager.setPowDifficulty(it.toInt()) },
            valueRange = 0f..32f,
            steps = 31,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary,
                inactiveTrackColor = colorScheme.surfaceContainerHighest,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            )
        )
        AnimatedCountLabel(
            count = difficulty,
            text = when {
                difficulty == 0 -> stringResource(R.string.about_pow_desc_none)
                difficulty <= 8 -> stringResource(R.string.about_pow_desc_very_low)
                difficulty <= 12 -> stringResource(R.string.about_pow_desc_low)
                difficulty <= 16 -> stringResource(R.string.about_pow_desc_medium)
                difficulty <= 20 -> stringResource(R.string.about_pow_desc_high)
                difficulty <= 24 -> stringResource(R.string.about_pow_desc_very_high)
                else -> stringResource(R.string.about_pow_desc_extreme)
            },
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary
        )
    }
}

/**
 * Rows of the Share card: prepare (or update) the shareable APK, and once one is ready, the two
 * ways to hand it over. Owns the APK view model and its one-shot effects and dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareAppRows() {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    val apkViewModel: ApkDownloadViewModel = viewModel()
    val apkUiState by apkViewModel.state.collectAsStateWithLifecycle()
    val apkStatus = apkUiState.apkStatus
    val releaseStatus = apkUiState.releaseStatus
    val downloadProgress = apkUiState.downloadProgress
    val shareableApk = when (apkStatus) {
        is ApkPreparationStatus.Ready -> apkStatus
        is ApkPreparationStatus.Downloading -> apkStatus.shareableFallback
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

    // Prepare / status row. Enabled by the same mapping that decides what the tap does, so the
    // row can never look tappable and do nothing.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = prepareRowTapAction(apkStatus, releaseStatus) != null) {
                apkViewModel.onEvent(ApkUiEvent.PrepareRowClicked)
            }
            .heightIn(min = 60.dp)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconTile(
            icon = if (shareableApk != null) Icons.Filled.Share else Icons.Filled.CloudDownload,
            color = colorScheme.primary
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
                    color = colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (availableUpdate != null) {
                    TooltipBox(
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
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
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = stringResource(R.string.prepare_apk_update_warning),
                            tint = palette.accentOrange,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(CircleShape)
                                .clickable {
                                    apkViewModel.onEvent(ApkUiEvent.DownloadUniversalClicked)
                                }
                                .padding(2.dp)
                                .size(18.dp)
                        )
                    }
                }
            }
            Text(
                text = when (val status = apkStatus) {
                    is ApkPreparationStatus.Loading -> stringResource(R.string.checking)
                    is ApkPreparationStatus.NotDownloaded ->
                        stringResource(R.string.prepare_apk_status_not_downloaded)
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
                        // Only the transfer has a percentage worth showing; the other phases are
                        // named instead of pretending to be at 0%.
                        if (status.phase.hasMeasurableProgress) {
                            stringResource(R.string.prepare_apk_status_downloading, downloadProgress)
                        } else {
                            stringResource(downloadPhaseLabel(status.phase))
                        }
                    is ApkPreparationStatus.Resumable ->
                        stringResource(
                            R.string.prepare_apk_status_resumable,
                            context.resolveApkFailureMessage(status.failure),
                            status.progressPercent
                        )
                    is ApkPreparationStatus.Error ->
                        context.resolveApkFailureMessage(status.failure)
                },
                style = MaterialTheme.typography.bodySmall,
                color = when (apkStatus) {
                    is ApkPreparationStatus.Error -> colorScheme.error
                    is ApkPreparationStatus.Resumable -> colorScheme.primary
                    else -> colorScheme.onSurfaceVariant
                }
            )

            // Progress lives in the column, not the trailing slot, which leaves that slot free
            // for a single control.
            ApkDownloadProgressBar(
                status = apkStatus,
                progressPercent = downloadProgress
            )
        }

        // One control, one width, in every state.
        when (apkStatus) {
            is ApkPreparationStatus.Downloading ->
                ApkPrepareRowIconButton(
                    icon = Icons.Filled.Close,
                    description = stringResource(R.string.prepare_apk_stop),
                    onClick = { apkViewModel.onEvent(ApkUiEvent.CancelDownload) }
                )
            is ApkPreparationStatus.Ready -> {
                if (apkStatus.source == UniversalApkManager.ApkSource.INSTALLED) {
                    ApkPrepareRowIconButton(
                        icon = Icons.Filled.CloudDownload,
                        description = stringResource(R.string.prepare_apk_get_universal),
                        onClick = { apkViewModel.onEvent(ApkUiEvent.DownloadUniversalClicked) },
                        tint = colorScheme.primary
                    )
                } else if (apkStatus.source == UniversalApkManager.ApkSource.DOWNLOADED) {
                    ApkPrepareRowIconButton(
                        icon = Icons.Filled.Delete,
                        description = stringResource(R.string.prepare_apk_button_delete),
                        onClick = { apkViewModel.onEvent(ApkUiEvent.DeleteClicked) },
                        tint = colorScheme.error
                    )
                }
            }
            is ApkPreparationStatus.Resumable,
            is ApkPreparationStatus.Error ->
                ApkPrepareRowIconButton(
                    icon = Icons.Filled.Refresh,
                    description = stringResource(R.string.prepare_apk_retry),
                    onClick = { apkViewModel.onEvent(ApkUiEvent.PrepareRowClicked) },
                    tint = colorScheme.primary
                )
            else -> Spacer(Modifier.width(12.dp))
        }
    }

    // Prepare Dialog
    if (apkUiState.showPrepareDialog) {
        BitchatAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
            title = stringResource(
                if (availableUpdate != null) {
                    R.string.prepare_apk_update_dialog_title
                } else {
                    R.string.prepare_apk_dialog_title
                }
            ),
            message = if (availableUpdate != null) {
                stringResource(
                    R.string.prepare_apk_update_dialog_message,
                    availableUpdate.version,
                    availableUpdate.sizeMB
                )
            } else {
                stringResource(R.string.prepare_apk_dialog_message_unknown_size)
            },
            confirmText = stringResource(R.string.prepare_apk_dialog_confirm),
            onConfirm = { apkViewModel.onEvent(ApkUiEvent.ConfirmDownload) },
            dismissText = stringResource(R.string.cancel),
        )
    }

    // Delete Dialog
    if (apkUiState.showDeleteDialog) {
        val sizeMB = (apkStatus as? ApkPreparationStatus.Ready)?.sizeMB ?: 0
        BitchatAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
            title = stringResource(R.string.prepare_apk_delete_confirm),
            message = stringResource(R.string.prepare_apk_delete_message, sizeMB),
            confirmText = stringResource(R.string.prepare_apk_button_delete),
            onConfirm = { apkViewModel.onEvent(ApkUiEvent.ConfirmDelete) },
            dismissText = stringResource(R.string.cancel),
            destructive = true,
        )
    }

    // A GitHub update is optional. Keep sharing visible while the replacement downloads or
    // while metadata refreshes.
    AnimatedVisibility(
        visible = shareableApk != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        Column {
            GroupedDivider(startInset = IconRowTextInset)
            GroupedRow(
                title = stringResource(R.string.hotspot_share_via),
                subtitle = stringResource(R.string.hotspot_share_via_subtitle),
                leading = { IconTile(icon = Icons.Filled.Wifi, color = palette.link) },
                showChevron = true,
                onClick = { apkViewModel.onEvent(ApkUiEvent.HotspotShareClicked) }
            )
            GroupedDivider(startInset = IconRowTextInset)
            // Fallback: Quick Share / Bluetooth / any share target
            GroupedRow(
                title = stringResource(R.string.hotspot_share_other),
                subtitle = stringResource(R.string.hotspot_share_other_subtitle),
                leading = { IconTile(icon = Icons.Filled.Bluetooth, color = palette.link) },
                showChevron = true,
                onClick = { apkViewModel.onEvent(ApkUiEvent.AppShareClicked) }
            )

            ApkShareExplanationDialog(
                show = apkUiState.showShareApkDialog,
                onConfirm = { apkViewModel.onEvent(ApkUiEvent.ConfirmAppShare) },
                onDismiss = { apkViewModel.onEvent(ApkUiEvent.DismissShareDialog) }
            )
        }
    }
}

/** Dialog chrome for this sheet: card fill, sans title, pill confirm, text dismiss. */
@Composable
private fun BitchatAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissText: String,
    destructive: Boolean = false,
) {
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            BitchatPrimaryButton(text = confirmText, onClick = onConfirm, destructive = destructive)
        },
        dismissButton = {
            BitchatTextButton(text = dismissText, onClick = onDismissRequest, color = colorScheme.onSurfaceVariant)
        },
        containerColor = LocalBitchatPalette.current.card,
        titleContentColor = colorScheme.onSurface,
        tonalElevation = 0.dp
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
        val colorScheme = MaterialTheme.colorScheme

        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    text = stringResource(R.string.pwd_prompt_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        text = stringResource(R.string.pwd_prompt_message, channelName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    BitchatTextField(
                        value = passwordInput,
                        onValueChange = onPasswordChange,
                        label = stringResource(R.string.pwd_label),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                BitchatTextButton(
                    text = stringResource(R.string.join),
                    onClick = onConfirm
                )
            },
            dismissButton = {
                BitchatTextButton(
                    text = stringResource(R.string.cancel),
                    onClick = onDismiss,
                    color = colorScheme.onSurfaceVariant
                )
            },
            containerColor = LocalBitchatPalette.current.card,
            tonalElevation = 0.dp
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
        val colorScheme = MaterialTheme.colorScheme
        val palette = LocalBitchatPalette.current

        AlertDialog(
            onDismissRequest = onDismiss,
            icon = {
                IconTile(icon = Icons.Filled.Share, color = colorScheme.primary, size = 44.dp)
            },
            title = {
                Text(
                    text = stringResource(R.string.share_apk_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.share_apk_explanation),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )

                    // Receiver instructions, set apart by fill rather than an outline.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.inputSurface)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.share_apk_receiver_instructions),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = {
                BitchatPrimaryButton(
                    text = stringResource(R.string.share_apk_confirm),
                    onClick = onConfirm
                )
            },
            dismissButton = {
                BitchatTextButton(
                    text = stringResource(R.string.cancel),
                    onClick = onDismiss,
                    color = colorScheme.onSurfaceVariant
                )
            },
            containerColor = palette.card,
            tonalElevation = 0.dp
        )
    }
}
