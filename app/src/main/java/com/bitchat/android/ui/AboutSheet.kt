package com.bitchat.android.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import android.bluetooth.BluetoothAdapter
import androidx.compose.material.icons.filled.Print
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.BaselineShift
import com.bitchat.android.ui.debug.DebugSettingsSheet
import com.bitchat.android.merchant.MerchantAuthManager
import com.bitchat.android.merchant.MerchantLoginScreen
import androidx.compose.material.icons.filled.Person
import kotlinx.coroutines.launch
import android.util.Base64
import java.io.File
import com.bitchat.android.ui.media.ImagePickerButton
import com.bitchat.android.net.OkHttpProvider
import okhttp3.Request
import com.bitchat.android.printer.PrinterDiscoveryManager
import com.bitchat.android.printer.PrinterSettingsManager
import com.bitchat.android.printer.SavedPrinter
import com.bitchat.android.printer.EscPosPrinterClient
import com.bitchat.android.printer.JetDirectTextPrinterClient
import com.bitchat.android.printer.EscPosUtils
import com.bitchat.android.printer.IppPrintClient
import com.bitchat.android.db.AppDatabaseHelper
import com.bitchat.android.db.PrintLog
import com.bitchat.android.mesh.BluetoothPermissionManager
import com.dantsu.escposprinter.connection.bluetooth.BluetoothConnection
import com.dantsu.escposprinter.connection.bluetooth.BluetoothPrintersConnections
import com.dantsu.escposprinter.EscPosPrinter
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import com.bitchat.android.merchant.CategoriesApiService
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Speed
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.util.downloadPhaseLabel
import com.bitchat.android.hotspot.HotspotActivity
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.util.ShareableApkVariant
import com.bitchat.android.util.UniversalApkManager

/**
 * Theme selection chip with Apple-like styling
 */
@Composable
private fun ThemeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme

    // Cross-fade the chip so switching theme does not read as two separate flashes (the chip
    // recolouring plus the whole app recolouring underneath it).
    val containerColor by animateColorAsState(
        targetValue = if (selected) colorScheme.primary else colorScheme.surfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "themeChipContainer"
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) Color.White else colorScheme.onSurfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "themeChipLabel"
    )

    Surface(
        modifier = modifier,
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = containerColor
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
                color = labelColor
            )
        }
    }
}

@Composable
private fun LanguageSettingsRow(
    selectedLanguageName: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.about_app_language),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = selectedLanguageName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Filled.UnfoldMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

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
                style = MaterialTheme.typography.bodyMedium,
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

/**
 * Unified settings toggle row with icon, title, subtitle, and switch
 * Apple-like design with proper spacing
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
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val interactionSource = remember { MutableInteractionSource() }

    // Colours cross-fade so a row becoming available (Tor finishing bootstrap) eases in rather
    // than popping.
    val iconTint by animateColorAsState(
        targetValue = if (enabled) colorScheme.primary else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowIcon"
    )
    val titleColor by animateColorAsState(
        targetValue = if (enabled) colorScheme.onSurface else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowTitle"
    )
    val subtitleColor by animateColorAsState(
        targetValue = if (enabled) colorScheme.onSurfaceVariant else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "settingsRowSubtitle"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // The whole row toggles, not just the switch: a 14.dp-tall switch is a poor target
            // when there is a full-width row sitting right next to it.
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled
            ) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp)
        )

        Spacer(modifier = Modifier.width(16.dp))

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
                    fontFamily = BitchatFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = titleColor
                )
                statusIndicator?.invoke()
            }
            Text(
                text = subtitle,
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                color = subtitleColor,
                lineHeight = 17.sp
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Switch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) },
            enabled = enabled,
            interactionSource = interactionSource,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colorScheme.primary,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = colorScheme.surfaceVariant
            )
        )
    }
}

/**
 * Apple-like About/Settings Sheet with high-quality design
 * Professional UX optimized for checkout scenarios
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    onShowDebug: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val authManager = remember { MerchantAuthManager.getInstance(context) }
    var showMerchantLogin by remember { mutableStateOf(false) }
    // KomBLE: printer and merchant settings are edited here, so a swipe or a tap outside doesn't close the sheet;
    // only the Close button does.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { newValue -> newValue != SheetValue.Hidden }
    )
    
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
            sheetState = sheetState,
            onDismissRequest = {}, // only the Close button closes it
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    // Header Section - App Identity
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
                    // Appearance Section
                    item(key = "appearance") {
                        Column {
                            AboutSectionLabel(text = stringResource(R.string.about_section_theme))
                            val themePref by com.bitchat.android.ui.theme.ThemePreferenceManager.themeFlow.collectAsState()
                            val chatUiMode by com.bitchat.android.ui.theme.ChatUiModeManager.modeFlow.collectAsState()
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AboutHorizontalPadding),
                                color = colorScheme.surface,
                                shape = AboutCardShape
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        ThemeChip(
                                            label = stringResource(R.string.about_system),
                                            selected = themePref.isSystem,
                                            onClick = { com.bitchat.android.ui.theme.ThemePreferenceManager.set(context, com.bitchat.android.ui.theme.ThemePreference.System) },
                                            modifier = Modifier.weight(1f)
                                        )
                                        ThemeChip(
                                            label = stringResource(R.string.about_light),
                                            selected = themePref.isLight,
                                            onClick = { com.bitchat.android.ui.theme.ThemePreferenceManager.set(context, com.bitchat.android.ui.theme.ThemePreference.Light) },
                                            modifier = Modifier.weight(1f)
                                        )
                                        ThemeChip(
                                            label = stringResource(R.string.about_dark),
                                            selected = themePref.isDark,
                                            onClick = { com.bitchat.android.ui.theme.ThemePreferenceManager.set(context, com.bitchat.android.ui.theme.ThemePreference.Dark) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        ThemeChip(
                                            label = stringResource(R.string.chat_ui_bubbles),
                                            selected = chatUiMode.isBubbles,
                                            onClick = { com.bitchat.android.ui.theme.ChatUiModeManager.set(context, com.bitchat.android.ui.theme.ChatUiMode.Bubbles) },
                                            modifier = Modifier.weight(1f)
                                        )
                                        ThemeChip(
                                            label = stringResource(R.string.chat_ui_matrix),
                                            selected = chatUiMode.isMatrix,
                                            onClick = { com.bitchat.android.ui.theme.ChatUiModeManager.set(context, com.bitchat.android.ui.theme.ChatUiMode.Matrix) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "language") {
                        val selectedLanguageName = supportedLanguages
                            .firstOrNull { it.languageTag == selectedLanguageTag }
                            ?.endonym
                            ?: stringResource(R.string.about_system_default)

                        Column {
                            AboutSectionLabel(text = stringResource(R.string.about_language))
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AboutHorizontalPadding),
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = colorScheme.surface,
                                    shape = AboutCardShape,
                                ) {
                                    LanguageSettingsRow(
                                        selectedLanguageName = selectedLanguageName,
                                        onClick = { showLanguagePicker = true },
                                    )
                                }
                                DropdownMenu(
                                    expanded = showLanguagePicker,
                                    onDismissRequest = { showLanguagePicker = false },
                                    modifier = Modifier.width(maxWidth),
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
                                    HorizontalDivider()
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

                    // Settings Section - Unified Card with Toggles
                    item(key = "settings") {
                        LaunchedEffect(Unit) { PoWPreferenceManager.init(context) }
                        val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
                        val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()
                        val spamFilterEnabled by SpamFilterPreferences.enabled.collectAsState()
                        var backgroundEnabled by remember { mutableStateOf(com.bitchat.android.service.MeshServicePreferences.isBackgroundEnabled(true)) }
                        var liveVoiceEnabled by remember {
                            mutableStateOf(com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context))
                        }
                        val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
                        val torProvider = remember { ArtiTorManager.getInstance() }
                        val torStatus by torProvider.statusFlow.collectAsState()
                        val torAvailable = remember { torProvider.isTorAvailable() }

                        Column {
                            AboutSectionLabel(text = stringResource(R.string.about_section_settings))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AboutHorizontalPadding),
                                color = colorScheme.surface,
                                shape = AboutCardShape
                            ) {
                                Column {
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

                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 54.dp),
                                        thickness = 1.dp,
                                        color = colorScheme.outlineVariant
                                    )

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

                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 54.dp),
                                        thickness = 1.dp,
                                        color = colorScheme.outlineVariant
                                    )

                                    // Proof of Work Toggle
                                    SettingsToggleRow(
                                        icon = Icons.Filled.Speed,
                                        title = stringResource(R.string.about_pow),
                                        subtitle = stringResource(R.string.about_pow_tip),
                                        checked = powEnabled,
                                        onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
                                    )

                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 54.dp),
                                        thickness = 1.dp,
                                        color = colorScheme.outlineVariant
                                    )

                                    // Spam Filter Toggle
                                    SettingsToggleRow(
                                        icon = Icons.Filled.FilterAlt,
                                        title = stringResource(R.string.about_spam_filter_title),
                                        subtitle = stringResource(R.string.about_spam_filter_desc),
                                        checked = spamFilterEnabled,
                                        onCheckedChange = { SpamFilterPreferences.setEnabled(it) }
                                    )

                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 54.dp),
                                        thickness = 1.dp,
                                        color = colorScheme.outlineVariant
                                    )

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
                                            {
                                                val statusColor = when {
                                                    torStatus.running && torStatus.bootstrapPercent >= 100 -> colorScheme.primary
                                                    torStatus.running -> palette.accentOrange
                                                    else -> colorScheme.error
                                                }
                                                Surface(
                                                    color = statusColor,
                                                    shape = CircleShape,
                                                    modifier = Modifier.size(8.dp)
                                                ) {}
                                            }
                                        } else null
                                    )

                                    // KomBLE: sharing or downloading "the latest APK" fetches bitchat's GitHub releases, not KomBLE, so it's off.
                                    if (KOMBLE_SHARES_BITCHAT_APK) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 56.dp),
                                        color = colorScheme.outline.copy(alpha = 0.12f)
                                    )

                                    // === Prepare App for Sharing Section ===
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

                                    // Prepare App for Sharing Row
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            // Enabled by the same mapping that decides what the tap
                                            // does, so the row can never look tappable and do
                                            // nothing.
                                            .clickable(
                                                enabled = prepareRowTapAction(
                                                    apkStatus,
                                                    releaseStatus
                                                ) != null
                                            ) {
                                                apkViewModel.onEvent(ApkUiEvent.PrepareRowClicked)
                                            }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (shareableApk != null) {
                                                Icons.Default.Share
                                            } else {
                                                Icons.Default.CloudDownload
                                            },
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )

                                        Spacer(modifier = Modifier.width(14.dp))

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
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    color = colorScheme.onSurface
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
                                                        Icon(
                                                            imageVector = Icons.Default.Warning,
                                                            contentDescription = stringResource(
                                                                R.string.prepare_apk_update_warning
                                                            ),
                                                            tint = colorScheme.tertiary,
                                                            modifier = Modifier
                                                                .padding(start = 6.dp)
                                                                .size(18.dp)
                                                                .clickable {
                                                                    apkViewModel.onEvent(
                                                                        ApkUiEvent.DownloadUniversalClicked
                                                                    )
                                                                }
                                                        )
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
                                                        // Only the transfer has a percentage worth
                                                        // showing; the other phases are named
                                                        // instead of pretending to be at 0%.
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
                                                    is ApkPreparationStatus.Error -> colorScheme.error
                                                    is ApkPreparationStatus.Resumable -> colorScheme.primary
                                                    else -> colorScheme.onSurface.copy(alpha = 0.6f)
                                                },
                                                lineHeight = 16.sp
                                            )

                                            // Progress lives in the column, not the trailing slot,
                                            // which leaves that slot free for a single control.
                                            ApkDownloadProgressBar(
                                                status = apkStatus,
                                                progressPercent = downloadProgress
                                            )
                                        }

                                        // One control, one width, in every state. The progress
                                        // readout moved into the column above, so nothing else
                                        // competes for this slot.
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
                                                        },
                                                        tint = colorScheme.primary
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
                                                        tint = colorScheme.error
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
                                                    },
                                                    tint = colorScheme.primary
                                                )
                                            else -> {}
                                        }
                                    }

                                    // Prepare Dialog
                                    if (apkUiState.showPrepareDialog) {
                                        AlertDialog(
                                            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
                                            title = {
                                                Text(
                                                    text = stringResource(
                                                        if (availableUpdate != null) {
                                                            R.string.prepare_apk_update_dialog_title
                                                        } else {
                                                            R.string.prepare_apk_dialog_title
                                                        }
                                                    ),
                                                    style = MaterialTheme.typography.titleLarge
                                                )
                                            },
                                            text = {
                                                Text(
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
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            },
                                            confirmButton = {
                                                Button(onClick = {
                                                    apkViewModel.onEvent(ApkUiEvent.ConfirmDownload)
                                                }) {
                                                    Text(stringResource(R.string.prepare_apk_dialog_confirm))
                                                }
                                            },
                                            dismissButton = {
                                                TextButton(onClick = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) }) {
                                                    Text(stringResource(R.string.cancel))
                                                }
                                            },
                                            containerColor = colorScheme.surface
                                        )
                                    }

                                    // Delete Dialog
                                    if (apkUiState.showDeleteDialog) {
                                        val sizeMB = (apkStatus as? ApkPreparationStatus.Ready)?.sizeMB ?: 0
                                        AlertDialog(
                                            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
                                            title = {
                                                Text(
                                                    text = stringResource(R.string.prepare_apk_delete_confirm),
                                                    style = MaterialTheme.typography.titleLarge
                                                )
                                            },
                                            text = {
                                                Text(
                                                    text = stringResource(R.string.prepare_apk_delete_message, sizeMB),
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            },
                                            confirmButton = {
                                                Button(
                                                    onClick = {
                                                        apkViewModel.onEvent(ApkUiEvent.ConfirmDelete)
                                                    },
                                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                                        containerColor = colorScheme.error
                                                    )
                                                ) {
                                                    Text(
                                                        stringResource(
                                                            R.string.prepare_apk_button_delete
                                                        )
                                                    )
                                                }
                                            },
                                            dismissButton = {
                                                TextButton(onClick = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) }) {
                                                    Text(stringResource(R.string.cancel))
                                                }
                                            },
                                            containerColor = colorScheme.surface
                                        )
                                    }

                                    // A GitHub update is optional. Keep sharing visible while the
                                    // replacement downloads or while metadata refreshes.
                                    val canShareAPK = shareableApk != null

                                    AnimatedVisibility(
                                        visible = canShareAPK,
                                        enter = fadeIn() + expandVertically(),
                                        exit = fadeOut() + shrinkVertically()
                                    ) {
                                        Column {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(start = 56.dp),
                                                color = colorScheme.outline.copy(alpha = 0.12f)
                                            )

                                            // === Share via Hotspot Row ===
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        apkViewModel.onEvent(ApkUiEvent.HotspotShareClicked)
                                                    }
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                        Icon(
                                            imageVector = Icons.Default.Wifi,
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )

                                        Spacer(modifier = Modifier.width(14.dp))

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.hotspot_share_via),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = colorScheme.onSurface
                                            )
                                            Text(
                                                text = stringResource(R.string.hotspot_share_via_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurface.copy(alpha = 0.6f),
                                                lineHeight = 16.sp
                                            )
                                        }

                                        Icon(
                                            imageVector = Icons.Default.ChevronRight,
                                            contentDescription = null,
                                            tint = colorScheme.onSurface.copy(alpha = 0.4f),
                                            modifier = Modifier.size(20.dp)
                                        )
                                            }

                                            HorizontalDivider(
                                        modifier = Modifier.padding(start = 56.dp),
                                        color = colorScheme.outline.copy(alpha = 0.12f)
                                    )

                                    // === Share via Bluetooth/Email Row (Fallback) ===
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { apkViewModel.onEvent(ApkUiEvent.AppShareClicked) }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Bluetooth,
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )

                                        Spacer(modifier = Modifier.width(14.dp))

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.hotspot_share_other),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = colorScheme.onSurface
                                            )
                                            Text(
                                                text = stringResource(R.string.hotspot_share_other_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurface.copy(alpha = 0.6f),
                                                lineHeight = 16.sp
                                            )
                                        }

                                        Icon(
                                            imageVector = Icons.Default.ChevronRight,
                                            contentDescription = null,
                                            tint = colorScheme.onSurface.copy(alpha = 0.4f),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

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

                                }
                            }

                            // Tor unavailable hint
                            if (!torAvailable) {
                                Text(
                                    text = stringResource(R.string.tor_not_available_in_this_build),
                                    fontSize = 12.sp,
                                    fontFamily = BitchatFontFamily,
                                    color = palette.textTertiary,
                                    modifier = Modifier.padding(
                                        start = AboutHorizontalPadding + 16.dp,
                                        top = 8.dp
                                    )
                                )
                            }
                        }
                    }

                    // PoW Difficulty Slider (when enabled)
                    item(key = "pow_slider") {
                        val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
                        val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()

                        if (powEnabled) {
                            Column(modifier = Modifier.padding(top = 12.dp)) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = AboutHorizontalPadding),
                                    color = colorScheme.surface,
                                    shape = AboutCardShape
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = stringResource(R.string.about_difficulty),
                                                fontFamily = BitchatFontFamily,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = colorScheme.onSurface
                                            )
                                            AnimatedCountLabel(
                                                count = powDifficulty,
                                                text = stringResource(
                                                    R.string.about_difficulty_value,
                                                    powDifficulty,
                                                    NostrProofOfWork.estimateMiningTime(powDifficulty)
                                                ),
                                                fontFamily = BitchatFontFamily,
                                                fontSize = 12.sp,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }

                                        Slider(
                                            value = powDifficulty.toFloat(),
                                            onValueChange = { PoWPreferenceManager.setPowDifficulty(it.toInt()) },
                                            valueRange = 0f..32f,
                                            steps = 31,
                                            colors = SliderDefaults.colors(
                                                thumbColor = colorScheme.primary,
                                                activeTrackColor = colorScheme.primary,
                                                inactiveTrackColor = colorScheme.surfaceVariant
                                            )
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
                                            fontSize = 12.sp,
                                            fontFamily = BitchatFontFamily,
                                            color = palette.textTertiary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Tor Status (when enabled)
                    item(key = "tor_status") {
                        val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
                        val torProvider = remember { ArtiTorManager.getInstance() }
                        val torStatus by torProvider.statusFlow.collectAsState()

                        if (torMode.value == TorMode.ON) {
                            Column(modifier = Modifier.padding(top = 12.dp)) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = AboutHorizontalPadding),
                                    color = colorScheme.surface,
                                    shape = AboutCardShape
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            val statusColor = when {
                                                torStatus.running && torStatus.bootstrapPercent >= 100 -> colorScheme.primary
                                                torStatus.running -> palette.accentOrange
                                                else -> colorScheme.error
                                            }
                                            Surface(color = statusColor, shape = CircleShape, modifier = Modifier.size(10.dp)) {}
                                            Text(
                                                text = if (torStatus.running) {
                                                    stringResource(R.string.about_tor_connected, torStatus.bootstrapPercent)
                                                } else {
                                                    stringResource(R.string.about_tor_disconnected)
                                                },
                                                fontFamily = BitchatFontFamily,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = colorScheme.onSurface
                                            )
                                        }
                                        if (torStatus.lastLogLine.isNotEmpty()) {
                                            Text(
                                                text = torStatus.lastLogLine.take(120),
                                                fontSize = 11.sp,
                                                fontFamily = BitchatFontFamily,
                                                color = palette.textTertiary,
                                                maxLines = 2
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Merchant Login Section (placed after Network section)
                    item(key = "merchant_section") {
                        val isLoggedIn by authManager.isLoggedIn.collectAsState()
                        val currentUser by authManager.currentUser.collectAsState()

                        Text(
                            text = "Merchant Access",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .padding(top = 24.dp, bottom = 8.dp)
                        )

                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .padding(vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = "Merchant Access",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column {
                                Text(
                                    text = if (isLoggedIn && currentUser != null) "Merchant: ${currentUser!!.name}" else "Merchant Login",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (isLoggedIn) "Access merchant features and services" else "Login to access merchant features",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)
                                )
                                Spacer(modifier = Modifier.height(8.dp))

                                if (isLoggedIn) {
                                    OutlinedButton(
                                        onClick = { authManager.logout() },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Logout", fontFamily = FontFamily.Monospace)
                                    }
                                } else {
                                    Button(
                                        onClick = { showMerchantLogin = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Login as Merchant", fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }
                    }

                    // Printer Setup Section (visible after merchant login)
                    item(key = "printer_section") {
                        val isLoggedIn by authManager.isLoggedIn.collectAsState()
                        val context = LocalContext.current
                        val discoveryManager = remember { PrinterDiscoveryManager(context) }
                        val printerSettings = remember { PrinterSettingsManager(context) }
                        val savedPrinters = remember { mutableStateListOf<SavedPrinter>().apply { addAll(printerSettings.getPrinters()) } }
                        var defaultPrinterId by remember { mutableStateOf(printerSettings.getDefaultPrinter()?.id) }
                        val discoveredPrinters = remember { mutableStateListOf<com.bitchat.android.printer.DiscoveredPrinter>() }
                        var scanning by remember { mutableStateOf(false) }
                        var manualHost by remember { mutableStateOf("") }
                        var manualPortText by remember { mutableStateOf("9100") }
                        var isTesting by remember { mutableStateOf(false) }
                        val coroutineScope = rememberCoroutineScope()
                        var lastTestMessage by remember { mutableStateOf<String?>(null) }
                        var showAdvanced by remember { mutableStateOf(false) }
                        val availableAutoEvents = remember { listOf("paid","printed","ready","order.paid","order.printed","order.ready","order.*","*") }
                        var selectedAutoEvents by remember { mutableStateOf<Set<String>>(emptySet()) }
                        var wsEnabled by remember { mutableStateOf(com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) }
                        // Bluetooth printers state
                        var btPrinters by remember { mutableStateOf<List<BluetoothConnection>>(emptyList()) }
                        var selectedBtPrinter by remember { mutableStateOf<BluetoothConnection?>(null) }
                        // Recent logs from polling-only pipeline
                        val recentLogs = remember { mutableStateListOf<PrintLog>() }
                        LaunchedEffect(Unit) {
                            while (true) {
                                val all = AppDatabaseHelper(context).queryRecentLogs(limit = 100)
                                val wsOnly = all.filter { it.type.startsWith("ws_") || it.type == "ws_print" }
                                recentLogs.clear()
                                recentLogs.addAll(wsOnly)
                                delay(2000)
                            }
                        }
                        LaunchedEffect(Unit) {
                            selectedAutoEvents = com.bitchat.android.merchant.MerchantWebSocketManager.getAutoPrintEvents(context)
                        }
                        val defaultPrinter = savedPrinters.firstOrNull { it.id == defaultPrinterId }
                        var paperWidth by remember { mutableStateOf((defaultPrinter?.paperWidthMm ?: 80).toString()) }
                        var dotsPerMm by remember { mutableStateOf((defaultPrinter?.dotsPerMm ?: 8).toString()) }
                        var initHex by remember { mutableStateOf(defaultPrinter?.initHex ?: "1B,40") }
                        var cutterHex by remember { mutableStateOf(defaultPrinter?.cutterHex ?: "1D,56,42,00") }
                        var drawerHex by remember { mutableStateOf(defaultPrinter?.drawerHex ?: "1B,70,00,19,FA") }
                        var newLabel by remember { mutableStateOf("") }
                        var confirmDeleteId by remember { mutableStateOf<String?>(null) }
                        val accentGreen = if (isDark) Color(0xFF32D74B) else Color(0xFF248A3D)

                        DisposableEffect(Unit) {
                            onDispose { discoveryManager.stopDiscovery() }
                        }

                        // Show Printer Setup for all users (merchant or not)
                        run {
                            Text(
                                text = "Printer Setup",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .padding(horizontal = 24.dp)
                                    .padding(top = 12.dp, bottom = 8.dp)
                            )

                            Column(
                                modifier = Modifier
                                    .padding(horizontal = 24.dp)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // WebSocket connection status and toggle
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, accentGreen)
                                ) {
                                    Row(
                                        Modifier
                                            .padding(12.dp)
                                            .fillMaxWidth()
                                            .heightIn(min = 56.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(color = if (com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) accentGreen else Color(0xFFFF5252), shape = CircleShape) { Box(Modifier.size(10.dp)) }
                                            Text(
                                                text = "WebSocket",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) "Connected" else "Disconnected",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) accentGreen else Color(0xFFFF5252),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Switch(
                                            checked = wsEnabled,
                                            onCheckedChange = { checked ->
                                                wsEnabled = checked
                                                if (checked) com.bitchat.android.merchant.MerchantWebSocketManager.start(context) else com.bitchat.android.merchant.MerchantWebSocketManager.stop()
                                            }
                                        )
                                    }
                                }
                                // Auto Print Events selection
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, accentGreen)
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(text = "Auto Print Events", style = MaterialTheme.typography.titleSmall)
                                        availableAutoEvents.forEach { opt ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Checkbox(checked = selectedAutoEvents.contains(opt), onCheckedChange = { checked ->
                                                    selectedAutoEvents = if (checked) selectedAutoEvents + opt else selectedAutoEvents - opt
                                                })
                                                Text(opt, fontFamily = FontFamily.Monospace)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Button(onClick = {
                                                com.bitchat.android.merchant.MerchantWebSocketManager.setAutoPrintEvents(context, selectedAutoEvents)
                                                lastTestMessage = "Auto print events saved"
                                            }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text("Save", fontFamily = FontFamily.Monospace) }
                                            Text(text = if (com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) "WS:connected" else "WS:disconnected", color = if (com.bitchat.android.merchant.MerchantWebSocketManager.isConnected()) accentGreen else Color(0xFFFF5252), fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                                // Saved printers card
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, accentGreen)
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = if (savedPrinters.isNotEmpty()) "Saved Printers" else "No Printer Configured",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = {
                                                    try { val i = android.content.Intent(context, com.bitchat.android.merchant.MerchantAutoPrintIssuesActivity::class.java); context.startActivity(i) } catch (_: Exception) {}
                                                },
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen),
                                                border = BorderStroke(1.dp, accentGreen)
                                            ) { Text("Auto Print Issues", fontFamily = FontFamily.Monospace) }
                                        }
                                        // Removed global tests: ESC/POS Test (All), Text Test (All)
                                        if (savedPrinters.isNotEmpty()) {
                                            savedPrinters.forEach { sp ->
                                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    val isBt = sp.port == 0 || sp.host.matches(Regex("(?i)^[0-9a-f]{2}(:[0-9a-f]{2}){5}$"))
                                                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                            Icon(imageVector = if (isBt) Icons.Filled.Bluetooth else Icons.Filled.Wifi, contentDescription = null, tint = accentGreen)
                                                            Text(
                                                                text = "${sp.label?.let { "$it — " } ?: ""}${sp.name ?: if (isBt) "Bluetooth ESC/POS" else "ESC/POS"} — ${sp.host}:${sp.port}" + if (sp.id == defaultPrinterId) " • Default" else "",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                        var autoEnabled by remember(sp.id) { mutableStateOf(sp.autoPrintEnabled != false) }
                                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Auto", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                                                            Switch(checked = autoEnabled, onCheckedChange = { chk ->
                                                                autoEnabled = chk
                                                                printerSettings.setPrinterAutoPrint(sp.id, chk)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(autoPrintEnabled = chk)
                                                            })
                                                        }
                                                    }
                                                    if (sp.role == "station") {
                                                        Spacer(modifier = Modifier.height(12.dp))
                                                        Text(text = "Station Printer Font", style = MaterialTheme.typography.labelSmall)
                                                        var stHeaderScale by remember(sp.id) {
                                                            val s = sp.stationHeaderSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 2
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 2
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        var stItemScale by remember(sp.id) {
                                                            val s = sp.stationItemSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 2
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 2
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        var stNoteScale by remember(sp.id) {
                                                            val s = sp.stationNoteSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 1
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 1
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        var stBold by remember(sp.id) { mutableStateOf(sp.stationBold != false) }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Header", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = stHeaderScale.toFloat(), onValueChange = { v ->
                                                                stHeaderScale = v.toInt().coerceIn(1,8)
                                                                val headerName = if (stHeaderScale <= 1) "normal" else "big-${(stHeaderScale - 1)}"
                                                                val itemName = if (stItemScale <= 1) "normal" else "big-${(stItemScale - 1)}"
                                                                val noteName = if (stNoteScale <= 1) "normal" else "big-${(stNoteScale - 1)}"
                                                                printerSettings.setStationFontSettings(sp.id, headerName, itemName, noteName, stBold)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(stationHeaderSize = headerName, stationItemSize = itemName, stationNoteSize = noteName, stationBold = stBold)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dotsS = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMmS = (24 * stHeaderScale).toFloat() / dotsS
                                                            Text(String.format("×%d (≈%.1f mm)", stHeaderScale, approxMmS), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Item", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = stItemScale.toFloat(), onValueChange = { v ->
                                                                stItemScale = v.toInt().coerceIn(1,8)
                                                                val headerName = if (stHeaderScale <= 1) "normal" else "big-${(stHeaderScale - 1)}"
                                                                val itemName = if (stItemScale <= 1) "normal" else "big-${(stItemScale - 1)}"
                                                                val noteName = if (stNoteScale <= 1) "normal" else "big-${(stNoteScale - 1)}"
                                                                printerSettings.setStationFontSettings(sp.id, headerName, itemName, noteName, stBold)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(stationHeaderSize = headerName, stationItemSize = itemName, stationNoteSize = noteName, stationBold = stBold)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dotsI = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMmI = (24 * stItemScale).toFloat() / dotsI
                                                            Text(String.format("×%d (≈%.1f mm)", stItemScale, approxMmI), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Note", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = stNoteScale.toFloat(), onValueChange = { v ->
                                                                stNoteScale = v.toInt().coerceIn(1,8)
                                                                val headerName = if (stHeaderScale <= 1) "normal" else "big-${(stHeaderScale - 1)}"
                                                                val itemName = if (stItemScale <= 1) "normal" else "big-${(stItemScale - 1)}"
                                                                val noteName = if (stNoteScale <= 1) "normal" else "big-${(stNoteScale - 1)}"
                                                                printerSettings.setStationFontSettings(sp.id, headerName, itemName, noteName, stBold)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(stationHeaderSize = headerName, stationItemSize = itemName, stationNoteSize = noteName, stationBold = stBold)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dotsN = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMmN = (24 * stNoteScale).toFloat() / dotsN
                                                            Text(String.format("×%d (≈%.1f mm)", stNoteScale, approxMmN), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Text("Bold", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Switch(checked = stBold, onCheckedChange = { v ->
                                                                stBold = v
                                                                val headerName = if (stHeaderScale <= 1) "normal" else "big-${(stHeaderScale - 1)}"
                                                                val itemName = if (stItemScale <= 1) "normal" else "big-${(stItemScale - 1)}"
                                                                val noteName = if (stNoteScale <= 1) "normal" else "big-${(stNoteScale - 1)}"
                                                                printerSettings.setStationFontSettings(sp.id, headerName, itemName, noteName, stBold)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(stationHeaderSize = headerName, stationItemSize = itemName, stationNoteSize = noteName, stationBold = stBold)
                                                            })
                                                        }
                                                        Column(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 6.dp)
                                                                .border(BorderStroke(1.dp, accentGreen), RoundedCornerShape(6.dp))
                                                                .padding(8.dp),
                                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            Text("Station Preview", style = MaterialTheme.typography.labelSmall)
                                                            val hSp = (12.sp * stHeaderScale)
                                                            val iSp = (12.sp * stItemScale)
                                                            val nSp = (12.sp * stNoteScale)
                                                            val bWeight = if (stBold) FontWeight.Bold else FontWeight.Normal
                                                            Text("Hot Kitchen", fontSize = hSp, fontWeight = bWeight, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                                            Divider(color = accentGreen.copy(alpha = 0.5f))
                                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                                Text("Nasi Goreng", fontSize = iSp, fontWeight = bWeight)
                                                                Text("x2", fontSize = iSp, fontWeight = bWeight)
                                                            }
                                                            Text("Note: extra spicy", fontSize = nSp, fontWeight = bWeight)
                                                            Divider(color = accentGreen.copy(alpha = 0.5f))
                                                        }
                                                    }
                                                    // Role selector: Main vs Station
                                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        val role = sp.role ?: "station"
                                                        FilterChip(selected = role == "main", onClick = {
                                                            printerSettings.setPrinterRole(sp.id, "main")
                                                            val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                            if (idx >= 0) savedPrinters[idx] = sp.copy(role = "main")
                                                        }, label = { Text("Main Printer", fontFamily = FontFamily.Monospace) })
                                                        FilterChip(selected = role != "main", onClick = {
                                                            printerSettings.setPrinterRole(sp.id, "station")
                                                            val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                            if (idx >= 0) savedPrinters[idx] = sp.copy(role = "station")
                                                        }, label = { Text("Station Printer", fontFamily = FontFamily.Monospace) })
                                                    }
                                                    // Quick summary of selected categories for this printer
                                                    val hasAll = sp.selectedCategoryIds?.contains(0) == true
                                                    val countSelected = sp.selectedCategoryIds?.filter { it != 0 }?.size ?: 0
                                                    val includeUncatSummary = sp.uncategorizedSelected == true
                                                    val summaryText = when {
                                                        hasAll -> "Categories: All"
                                                        countSelected == 0 && !includeUncatSummary -> "Categories: None"
                                                        else -> {
                                                            val parts = mutableListOf<String>()
                                                            if (countSelected > 0) parts.add("$countSelected selected")
                                                            if (includeUncatSummary) parts.add("Uncategorized")
                                                            "Categories: " + parts.joinToString(", ")
                                                        }
                                                    }
                                                    Text(
                                                        text = summaryText,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                                    )
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        Text(text = "Main E‑Receipt Font", style = MaterialTheme.typography.labelSmall)
                                                        var itemScale by remember(sp.id) {
                                                            val s = sp.eReceiptItemSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 2
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 2
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        var totalScale by remember(sp.id) {
                                                            val s = sp.eReceiptTotalSize ?: sp.eReceiptItemSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> itemScale
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> itemScale
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        val toSizeName: (Int) -> String = { scale -> if (scale <= 1) "normal" else "big-${(scale - 1)}" }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Items", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = itemScale.toFloat(), onValueChange = { v ->
                                                                itemScale = v.toInt().coerceIn(1,8)
                                                                val itemName = toSizeName(itemScale)
                                                                val totalName = toSizeName(totalScale)
                                                                printerSettings.setPrinterEReceiptFontSizes(sp.id, itemName, totalName)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(eReceiptItemSize = itemName, eReceiptTotalSize = totalName)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dots = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMm = (24 * itemScale).toFloat() / dots
                                                            Text(String.format("×%d (≈%.1f mm)", itemScale, approxMm), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Total", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = totalScale.toFloat(), onValueChange = { v ->
                                                                totalScale = v.toInt().coerceIn(1,8)
                                                                val itemName = toSizeName(itemScale)
                                                                val totalName = toSizeName(totalScale)
                                                                printerSettings.setPrinterEReceiptFontSizes(sp.id, itemName, totalName)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(eReceiptItemSize = itemName, eReceiptTotalSize = totalName)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dots = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMm = (24 * totalScale).toFloat() / dots
                                                            Text(String.format("×%d (≈%.1f mm)", totalScale, approxMm), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        var headerScale by remember(sp.id) {
                                                            val s = sp.eReceiptHeaderSize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 2
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 2
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        var bodyScale by remember(sp.id) {
                                                            val s = sp.eReceiptBodySize
                                                            val f = when {
                                                                s.isNullOrBlank() -> 1
                                                                s.equals("normal", true) -> 1
                                                                s.equals("big", true) -> 2
                                                                s.startsWith("big-", true) -> (s.substringAfter("big-").toIntOrNull() ?: 1) + 1
                                                                else -> 1
                                                            }
                                                            mutableStateOf(f.coerceIn(1,8))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Header", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = headerScale.toFloat(), onValueChange = { v ->
                                                                headerScale = v.toInt().coerceIn(1,8)
                                                                val headerName = toSizeName(headerScale)
                                                                val bodyName = toSizeName(bodyScale)
                                                                printerSettings.setPrinterEReceiptOtherSizes(sp.id, headerName, bodyName)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(eReceiptHeaderSize = headerName, eReceiptBodySize = bodyName)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dotsH = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMmH = (24 * headerScale).toFloat() / dotsH
                                                            Text(String.format("×%d (≈%.1f mm)", headerScale, approxMmH), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Body", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = bodyScale.toFloat(), onValueChange = { v ->
                                                                bodyScale = v.toInt().coerceIn(1,8)
                                                                val headerName = toSizeName(headerScale)
                                                                val bodyName = toSizeName(bodyScale)
                                                                printerSettings.setPrinterEReceiptOtherSizes(sp.id, headerName, bodyName)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(eReceiptHeaderSize = headerName, eReceiptBodySize = bodyName)
                                                            }, valueRange = 1f..8f, steps = 6, modifier = Modifier.weight(1f))
                                                            val dotsB = (sp.dotsPerMm ?: PrinterSettingsManager.DEFAULT_DOTS_PER_MM)
                                                            val approxMmB = (24 * bodyScale).toFloat() / dotsB
                                                            Text(String.format("×%d (≈%.1f mm)", bodyScale, approxMmB), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        var qrSize by remember(sp.id) { mutableIntStateOf((sp.qrModuleSize ?: 10).coerceIn(1,16)) }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("QR", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = qrSize.toFloat(), onValueChange = { v ->
                                                                qrSize = v.toInt().coerceIn(1,16)
                                                                printerSettings.setPrinterQrModuleSize(sp.id, qrSize)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(qrModuleSize = qrSize)
                                                            }, valueRange = 1f..16f, steps = 14, modifier = Modifier.weight(1f))
                                                            Text(String.format("%d", qrSize), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        var logoWidth by remember(sp.id) { mutableIntStateOf((sp.logoWidthPercent ?: 100).coerceIn(10,100)) }
                                                        var logoUrl by remember(sp.id) { mutableStateOf("") }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Logo", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            ImagePickerButton(modifier = Modifier, onImageReady = { path ->
                                                                try {
                                                                    val bytes = File(path).readBytes()
                                                                    val b64 = Base64.encodeToString(bytes, Base64.DEFAULT)
                                                                    printerSettings.setPrinterLogo(sp.id, b64)
                                                                    val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                    if (idx >= 0) savedPrinters[idx] = sp.copy(logoBase64 = b64)
                                                                    lastTestMessage = "Logo set from gallery"
                                                                } catch (_: Exception) {
                                                                    lastTestMessage = "Failed to set logo"
                                                                }
                                                            })
                                                            Spacer(modifier = Modifier.width(8.dp))
                                                            OutlinedButton(onClick = {
                                                                coroutineScope.launch {
                                                                    try {
                                                                        val req = Request.Builder().url(logoUrl).build()
                                                                        val resp = OkHttpProvider.httpClient().newCall(req).execute()
                                                                        val bytes = resp.body?.bytes()
                                                                        if (resp.isSuccessful && bytes != null) {
                                                                            val b64 = Base64.encodeToString(bytes, Base64.DEFAULT)
                                                                            printerSettings.setPrinterLogo(sp.id, b64)
                                                                            val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                            if (idx >= 0) savedPrinters[idx] = sp.copy(logoBase64 = b64)
                                                                            lastTestMessage = "Logo set from URL"
                                                                        } else {
                                                                            lastTestMessage = "Logo URL failed"
                                                                        }
                                                                    } catch (_: Exception) {
                                                                        lastTestMessage = "Logo URL failed"
                                                                    }
                                                                }
                                                            }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Save URL", fontFamily = FontFamily.Monospace) }
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("Width", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            Slider(value = logoWidth.toFloat(), onValueChange = { v ->
                                                                logoWidth = v.toInt().coerceIn(10,100)
                                                                printerSettings.setPrinterLogoWidthPercent(sp.id, logoWidth)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(logoWidthPercent = logoWidth)
                                                            }, valueRange = 10f..100f, steps = 90, modifier = Modifier.weight(1f))
                                                            Text(String.format("%d%%", logoWidth), fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Text("Invert", fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                                                            var invert by remember(sp.id) { mutableStateOf(sp.logoInvert == true) }
                                                            Switch(checked = invert, onCheckedChange = { v ->
                                                                invert = v
                                                                printerSettings.setPrinterLogoInvert(sp.id, v)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(logoInvert = v)
                                                            })
                                                        }
                                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            OutlinedTextField(value = logoUrl, onValueChange = { logoUrl = it }, modifier = Modifier.weight(1f), label = { Text("Logo URL", fontFamily = FontFamily.Monospace) })
                                                            OutlinedButton(onClick = {
                                                                printerSettings.setPrinterLogo(sp.id, null)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(logoBase64 = null)
                                                                lastTestMessage = "Logo cleared"
                                                            }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Clear Logo", fontFamily = FontFamily.Monospace) }
                                                        }
                                                        Column(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 6.dp)
                                                                .border(BorderStroke(1.dp, accentGreen), RoundedCornerShape(6.dp))
                                                                .padding(8.dp),
                                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            Text("Preview", style = MaterialTheme.typography.labelSmall)
                                                            val itemSp = (12.sp * itemScale)
                                                            val totalSp = (12.sp * totalScale)
                                                            val headerSp = (12.sp * headerScale)
                                                            val bodySp = (12.sp * bodyScale)
                                                            Text("E-RECEIPT", fontSize = headerSp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                                            Divider(color = accentGreen.copy(alpha = 0.5f))
                                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                                Text("Item x1", fontSize = itemSp, fontWeight = FontWeight.Bold)
                                                                Text("12.34", fontSize = itemSp, fontWeight = FontWeight.Bold)
                                                            }
                                                            Divider(color = accentGreen.copy(alpha = 0.5f))
                                                            Text("Total: 12.34", fontSize = totalSp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                                            Divider(color = accentGreen.copy(alpha = 0.5f))
                                                            Text("Scan for full receipt", fontSize = bodySp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                                            Text(String.format("QR size %d", qrSize), fontSize = bodySp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                                        }
                                                    }
                                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                                        val narrow = maxWidth < 360.dp
                                                        if (narrow) {
                                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                if (isBt) {
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            try {
                                                                                val list = BluetoothPrintersConnections().getList()?.toList() ?: emptyList()
                                                                                val conn = list.firstOrNull { it.device?.address == sp.host }
                                                                                val connected = conn?.connect() ?: BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(sp.host)?.let { dev -> com.dantsu.escposprinter.connection.bluetooth.BluetoothConnection(dev).connect() }
                                                                                if (connected == null) throw IllegalStateException("BT not found")
                                                                                val printer = EscPosPrinter(connected, 203, 48f, 32)
                                                                                printer.printFormattedText("[C]<b>BT Test</b>\n[C]------------------------------\n[L]Hello from KomBLE.mesh\n")
                                                                                printer.printFormattedText("[C]\n[C]\n")
                                                                                lastTestMessage = "Bluetooth test printed"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = 0, label = sp.label, type = "bt_escpos_test", success = true))
                                                                            } catch (t: Throwable) {
                                                                                lastTestMessage = "BT test failed: ${t.message}"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = 0, label = sp.label, type = "bt_escpos_test", success = false))
                                                                            }
                                                                            isTesting = false
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "BT Test", fontFamily = FontFamily.Monospace) }
                                                                } else {
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            val ok = EscPosPrinterClient().sendTestReceipt(host = sp.host, port = sp.port, initBytes = EscPosUtils.parseHexCsv(sp.initHex ?: initHex), cutterBytes = EscPosUtils.parseHexCsv(sp.cutterHex ?: cutterHex))
                                                                            isTesting = false
                                                                            lastTestMessage = if (ok) "ESC/POS test succeeded" else "ESC/POS test failed"
                                                                            AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "escpos_test", success = ok))
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "ESC/POS Test", fontFamily = FontFamily.Monospace) }
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            try {
                                                                                val sample = "[C]KomBLE.mesh RawBT Test\n[C]------------------------------\n[L]Hello from KomBLE.mesh\n"
                                                                                val intent = android.content.Intent("ru.a402d.rawbtprinter.action.PRINT_RAWBT").apply {
                                                                                    setPackage("ru.a402d.rawbtprinter")
                                                                                    putExtra("ru.a402d.rawbtprinter.extra.DATA", sample)
                                                                                }
                                                                                context.startActivity(intent)
                                                                                lastTestMessage = "RawBT intent sent"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "rawbt_test", success = true))
                                                                            } catch (t: Throwable) {
                                                                                lastTestMessage = "RawBT test failed: ${t.message}"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "rawbt_test", success = false))
                                                                            }
                                                                            isTesting = false
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "RawBT Test", fontFamily = FontFamily.Monospace) }
                                                                }
                                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                    OutlinedButton(onClick = { confirmDeleteId = sp.id }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { Icon(imageVector = Icons.Filled.Delete, contentDescription = "Delete"); Text("Delete", fontFamily = FontFamily.Monospace) } }
                                                                    if (sp.id != defaultPrinterId) {
                                                                        OutlinedButton(onClick = {
                                                                            printerSettings.setDefaultPrinterId(sp.id)
                                                                            defaultPrinterId = sp.id
                                                                            paperWidth = (sp.paperWidthMm ?: 80).toString()
                                                                            dotsPerMm = (sp.dotsPerMm ?: 8).toString()
                                                                            initHex = sp.initHex ?: "1B,40"
                                                                            cutterHex = sp.cutterHex ?: "1D,56,42,00"
                                                                            drawerHex = sp.drawerHex ?: "1B,70,00,19,FA"
                                                                        }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Set Default", fontFamily = FontFamily.Monospace) }
                                                                    }
                                                                }
                                                            }
                                                        } else {
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                if (isBt) {
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            try {
                                                                                val list = BluetoothPrintersConnections().getList()?.toList() ?: emptyList()
                                                                                val conn = list.firstOrNull { it.device?.address == sp.host }
                                                                                val connected = conn?.connect() ?: BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(sp.host)?.let { dev -> com.dantsu.escposprinter.connection.bluetooth.BluetoothConnection(dev).connect() }
                                                                                if (connected == null) throw IllegalStateException("BT not found")
                                                                                val printer = EscPosPrinter(connected, 203, 48f, 32)
                                                                                printer.printFormattedText("[C]<b>BT Test</b>\n[C]------------------------------\n[L]Hello from KomBLE.mesh\n")
                                                                                printer.printFormattedText("[C]\n[C]\n")
                                                                                lastTestMessage = "Bluetooth test printed"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = 0, label = sp.label, type = "bt_escpos_test", success = true))
                                                                            } catch (t: Throwable) {
                                                                                lastTestMessage = "BT test failed: ${t.message}"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = 0, label = sp.label, type = "bt_escpos_test", success = false))
                                                                            }
                                                                            isTesting = false
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "BT Test", fontFamily = FontFamily.Monospace) }
                                                                } else {
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            val ok = EscPosPrinterClient().sendTestReceipt(host = sp.host, port = sp.port, initBytes = EscPosUtils.parseHexCsv(sp.initHex ?: initHex), cutterBytes = EscPosUtils.parseHexCsv(sp.cutterHex ?: cutterHex))
                                                                            isTesting = false
                                                                            lastTestMessage = if (ok) "ESC/POS test succeeded" else "ESC/POS test failed"
                                                                            AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "escpos_test", success = ok))
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "ESC/POS Test", fontFamily = FontFamily.Monospace) }
                                                                    Button(enabled = !isTesting, onClick = {
                                                                        isTesting = true
                                                                        coroutineScope.launch {
                                                                            try {
                                                                                val sample = "[C]KomBLE.mesh RawBT Test\n[C]------------------------------\n[L]Hello from KomBLE.mesh\n"
                                                                                val intent = android.content.Intent("ru.a402d.rawbtprinter.action.PRINT_RAWBT").apply {
                                                                                    setPackage("ru.a402d.rawbtprinter")
                                                                                    putExtra("ru.a402d.rawbtprinter.extra.DATA", sample)
                                                                                }
                                                                                context.startActivity(intent)
                                                                                lastTestMessage = "RawBT intent sent"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "rawbt_test", success = true))
                                                                            } catch (t: Throwable) {
                                                                                lastTestMessage = "RawBT test failed: ${t.message}"
                                                                                AppDatabaseHelper(context).insertPrintLog(PrintLog(printerId = sp.id, host = sp.host, port = sp.port, label = sp.label, type = "rawbt_test", success = false))
                                                                            }
                                                                            isTesting = false
                                                                        }
                                                                    }, colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)) { Text(if (isTesting) "Testing…" else "RawBT Test", fontFamily = FontFamily.Monospace) }
                                                                }
                                                                OutlinedButton(onClick = { confirmDeleteId = sp.id }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { Icon(imageVector = Icons.Filled.Delete, contentDescription = "Delete"); Text("Delete", fontFamily = FontFamily.Monospace) } }
                                                                if (sp.id != defaultPrinterId) {
                                                                    OutlinedButton(onClick = {
                                                                        printerSettings.setDefaultPrinterId(sp.id)
                                                                        defaultPrinterId = sp.id
                                                                        paperWidth = (sp.paperWidthMm ?: 80).toString()
                                                                        dotsPerMm = (sp.dotsPerMm ?: 8).toString()
                                                                        initHex = sp.initHex ?: "1B,40"
                                                                        cutterHex = sp.cutterHex ?: "1D,56,42,00"
                                                                        drawerHex = sp.drawerHex ?: "1B,70,00,19,FA"
                                                                    }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Set Default", fontFamily = FontFamily.Monospace) }
                                                                }
                                                            }
                                                        }
                                                    }
                                                    // Edit IP/Port for existing printer
                                                    var editMode by remember(sp.id) { mutableStateOf(false) }
                                                    var editHost by remember(sp.id) { mutableStateOf(sp.host) }
                                                    var editPortText by remember(sp.id) { mutableStateOf(sp.port.toString()) }
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        OutlinedButton(onClick = { editMode = !editMode }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text(if (editMode) "Cancel Edit" else "Edit IP/Port", fontFamily = FontFamily.Monospace) }
                                                        if (editMode) {
                                                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                                                val narrow = maxWidth < 360.dp
                                                                if (narrow) {
                                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                        OutlinedTextField(
                                                                            value = editHost,
                                                                            onValueChange = { editHost = it },
                                                                            label = { Text("IP / Hostname") },
                                                                            singleLine = true,
                                                                            modifier = Modifier.fillMaxWidth(),
                                                                            
                                                                            colors = OutlinedTextFieldDefaults.colors(
                                                                                focusedBorderColor = accentGreen,
                                                                                unfocusedBorderColor = accentGreen.copy(alpha = 0.6f),
                                                                                cursorColor = accentGreen,
                                                                                focusedLabelColor = accentGreen
                                                                            )
                                                                        )
                                                                        OutlinedTextField(
                                                                            value = editPortText,
                                                                            onValueChange = { editPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                                                            label = { Text("Port") },
                                                                            singleLine = true,
                                                                            modifier = Modifier.fillMaxWidth(),
                                                                            
                                                                            colors = OutlinedTextFieldDefaults.colors(
                                                                                focusedBorderColor = accentGreen,
                                                                                unfocusedBorderColor = accentGreen.copy(alpha = 0.6f),
                                                                                cursorColor = accentGreen,
                                                                                focusedLabelColor = accentGreen
                                                                            )
                                                                        )
                                                                    }
                                                                } else {
                                                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                        OutlinedTextField(
                                                                            value = editHost,
                                                                            onValueChange = { editHost = it },
                                                                            label = { Text("IP / Hostname") },
                                                                            singleLine = true,
                                                                            modifier = Modifier.weight(1f),
                                                                            
                                                                        )
                                                                        OutlinedTextField(
                                                                            value = editPortText,
                                                                            onValueChange = { editPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                                                            label = { Text("Port") },
                                                                            singleLine = true,
                                                                            modifier = Modifier.width(120.dp),
                                                                            
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                            OutlinedButton(onClick = {
                                                                val newPort = editPortText.toIntOrNull() ?: sp.port
                                                                printerSettings.updatePrinterHostPort(sp.id, editHost.trim(), newPort)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                if (idx >= 0) savedPrinters[idx] = sp.copy(host = editHost.trim(), port = newPort)
                                                                lastTestMessage = "Updated ${sp.label ?: sp.name ?: "Printer"} to ${editHost.trim()}:${newPort}"
                                                                editMode = false
                                                            }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Save", fontFamily = FontFamily.Monospace) }
                                                        }
                                                    }
                                                    // Per-printer categories UI
                                                    var showCat by remember(sp.id) { mutableStateOf(false) }
                                                    var categories by remember(sp.id) { mutableStateOf<List<CategoriesApiService.Category>>(CategoriesApiService.getCached()) }
                                                    var catLoading by remember(sp.id) { mutableStateOf(false) }
                                                    var selectedIds by remember(sp.id) { mutableStateOf(sp.selectedCategoryIds ?: emptyList()) }
                                                    var includeUncat by remember(sp.id) { mutableStateOf(sp.uncategorizedSelected == true) }
                                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        OutlinedButton(onClick = {
                                                            showCat = !showCat
                                                            if (showCat && !catLoading) {
                                                                catLoading = true
                                                                coroutineScope.launch {
                                                                    val auth = MerchantAuthManager.getInstance(context).getAuthorizationHeader()
                                                                    val list = CategoriesApiService.fetchCategories(auth)
                                                                    categories = list
                                                                    catLoading = false
                                                                }
                                                            }
                                                        }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text(if (showCat) "Hide Categories" else "Edit Categories", fontFamily = FontFamily.Monospace) }
                                                        if (showCat) {
                                                            OutlinedButton(onClick = {
                                                                printerSettings.setPrinterCategories(sp.id, selectedIds, includeUncat)
                                                                val idx = savedPrinters.indexOfFirst { it.id == sp.id }
                                                                val updated = sp.copy(selectedCategoryIds = selectedIds, uncategorizedSelected = includeUncat)
                                                                if (idx >= 0) savedPrinters[idx] = updated
                                                                lastTestMessage = "Saved categories for ${sp.label ?: sp.name ?: "ESC/POS"}"
                                                            }, colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen), border = BorderStroke(1.dp, accentGreen)) { Text("Save Categories", fontFamily = FontFamily.Monospace) }
                                                        }
                                                    }
                                                    if (showCat) {
                                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            if (catLoading) {
                                                                Text("Loading categories…", fontFamily = FontFamily.Monospace)
                                                            } else {
                                                                // All Categories toggle
                                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                    val isAll = selectedIds.contains(0)
                                                                    Checkbox(checked = isAll, onCheckedChange = { checked ->
                                                                        selectedIds = if (checked) listOf(0) else emptyList()
                                                                    })
                                                                    Text("All Categories", fontFamily = FontFamily.Monospace)
                                                                }
                                                                // Uncategorized toggle
                                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                    Checkbox(checked = includeUncat, onCheckedChange = { includeUncat = it })
                                                                    Text("Include Uncategorized", fontFamily = FontFamily.Monospace)
                                                                }
                                                                // Specific categories
                                                                val apiCats = categories.filter { it.id != null }
                                                                apiCats.forEach { cat ->
                                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                        val checked = selectedIds.contains(cat.id!!)
                                                                        Checkbox(checked = checked && !selectedIds.contains(0), onCheckedChange = { sel ->
                                                                            if (selectedIds.contains(0)) {
                                                                                // If All is selected, unselect it when choosing specifics
                                                                                selectedIds = emptyList()
                                                                            }
                                                                            selectedIds = if (sel) (selectedIds + cat.id!!).distinct() else selectedIds.filter { it != cat.id!! }
                                                                        })
                                                                        Text(cat.name, fontFamily = FontFamily.Monospace)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            // Confirm delete dialog
                                            if (confirmDeleteId != null) {
                                                val delId = confirmDeleteId
                                                val target = savedPrinters.firstOrNull { it.id == delId }
                                                AlertDialog(
                                                    onDismissRequest = { confirmDeleteId = null },
                                                    title = { Text("Remove Printer") },
                                                    text = {
                                                        Text("Delete ${target?.label ?: target?.name ?: "printer"} (${target?.host}:${target?.port})?")
                                                    },
                                                    confirmButton = {
                                                        TextButton(onClick = {
                                                            val id = confirmDeleteId ?: return@TextButton
                                                            printerSettings.removePrinter(id)
                                                            savedPrinters.removeAll { it.id == id }
                                                            confirmDeleteId = null
                                                            defaultPrinterId = printerSettings.getDefaultPrinter()?.id
                                                            val def = printerSettings.getDefaultPrinter()
                                                            if (def != null) {
                                                                paperWidth = (def.paperWidthMm ?: 80).toString()
                                                                dotsPerMm = (def.dotsPerMm ?: 8).toString()
                                                                initHex = def.initHex ?: "1B,40"
                                                                cutterHex = def.cutterHex ?: "1D,56,42,00"
                                                                drawerHex = def.drawerHex ?: "1B,70,00,19,FA"
                                                            } else {
                                                                paperWidth = "80"
                                                                dotsPerMm = "8"
                                                                initHex = "1B,40"
                                                                cutterHex = "1D,56,42,00"
                                                                drawerHex = "1B,70,00,19,FA"
                                                            }
                                                        }) { Text("Delete") }
                                                    },
                                                    dismissButton = {
                                                        TextButton(onClick = { confirmDeleteId = null }) { Text("Cancel") }
                                                    }
                                                )
                                            }

                                            lastTestMessage?.let { msg ->
                                                Text(
                                                    text = msg,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                                                )
                                            }
                                        }
                                    }
                                }

                                // Scan controls
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        enabled = !scanning,
                                        onClick = {
                                            scanning = true
                                            discoveredPrinters.clear()
                                            discoveryManager.startDiscovery(
                                                onFound = { p ->
                                                    // De-duplicate by host:port
                                                    if (discoveredPrinters.none { it.host == p.host && it.port == p.port }) {
                                                        discoveredPrinters.add(p)
                                                    }
                                                },
                                                onError = { err ->
                                                    viewModel.sendPrivateDMToNickname(
                                                        nickname = viewModel.nickname.value ?: "",
                                                        content = "Printer discovery error: $err"
                                                    )
                                                }
                                            )
                                        }
                                    , colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)
                                    ) { Text("Scan Wi‑Fi Printers", fontFamily = FontFamily.Monospace) }
                                    OutlinedButton(
                                        enabled = scanning,
                                        onClick = {
                                            scanning = false
                                            discoveryManager.stopDiscovery()
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen),
                                        border = BorderStroke(1.dp, accentGreen)
                                    ) { Text("Stop Scan", fontFamily = FontFamily.Monospace) }
                                }

                                // Discovered list
                                if (discoveredPrinters.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        discoveredPrinters.take(6).forEach { p ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
                                                shape = RoundedCornerShape(6.dp),
                                                border = BorderStroke(1.dp, accentGreen)
                                            ) {
                                                BoxWithConstraints(modifier = Modifier.padding(12.dp)) {
                                                    val narrow = maxWidth < 360.dp
                                                    if (narrow) {
                                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                                Icon(imageVector = Icons.Filled.Print, contentDescription = null, tint = accentGreen)
                                                                Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                            }
                                                            Text("${p.host}:${p.port} • ${p.serviceType}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                            OutlinedButton(
                                                                onClick = {
                                                                    val sp = SavedPrinter(
                                                                        name = p.name,
                                                                        host = p.host,
                                                                        port = if (p.port > 0) p.port else 9100,
                                                                        label = newLabel.ifBlank { null },
                                                                        paperWidthMm = paperWidth.toIntOrNull() ?: 80,
                                                                        dotsPerMm = dotsPerMm.toIntOrNull() ?: 8,
                                                                        initHex = initHex,
                                                                        cutterHex = cutterHex,
                                                                        drawerHex = drawerHex
                                                                    )
                                                                    printerSettings.addPrinter(sp, setDefault = savedPrinters.isEmpty())
                                                                    val idx = savedPrinters.indexOfFirst { it.host == sp.host && it.port == sp.port }
                                                                    if (idx >= 0) savedPrinters[idx] = sp else savedPrinters.add(sp)
                                                                    defaultPrinterId = printerSettings.getDefaultPrinter()?.id
                                                                },
                                                                modifier = Modifier.fillMaxWidth(),
                                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen),
                                                                border = BorderStroke(1.dp, accentGreen)
                                                            ) { Text("Connect", fontFamily = FontFamily.Monospace) }
                                                        }
                                                    } else {
                                                        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                            Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                                Icon(imageVector = Icons.Filled.Print, contentDescription = null, tint = accentGreen)
                                                                Column(Modifier.weight(1f)) {
                                                                    Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                    Text("${p.host}:${p.port} • ${p.serviceType}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                }
                                                            }
                                                            OutlinedButton(
                                                                onClick = {
                                                                    val sp = SavedPrinter(
                                                                        name = p.name,
                                                                        host = p.host,
                                                                        port = if (p.port > 0) p.port else 9100,
                                                                        label = newLabel.ifBlank { null },
                                                                        paperWidthMm = paperWidth.toIntOrNull() ?: 80,
                                                                        dotsPerMm = dotsPerMm.toIntOrNull() ?: 8,
                                                                        initHex = initHex,
                                                                        cutterHex = cutterHex,
                                                                        drawerHex = drawerHex
                                                                    )
                                                                    printerSettings.addPrinter(sp, setDefault = savedPrinters.isEmpty())
                                                                    val idx = savedPrinters.indexOfFirst { it.host == sp.host && it.port == sp.port }
                                                                    if (idx >= 0) savedPrinters[idx] = sp else savedPrinters.add(sp)
                                                                    defaultPrinterId = printerSettings.getDefaultPrinter()?.id
                                                                },
                                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen),
                                                                border = BorderStroke(1.dp, accentGreen)
                                                            ) { Text("Connect", fontFamily = FontFamily.Monospace) }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Manual entry
                                Text(
                                    text = "Manual IP/Port",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(
                                        value = manualHost,
                                        onValueChange = { manualHost = it },
                                        label = { Text("IP / Hostname") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = accentGreen,
                                            unfocusedBorderColor = accentGreen.copy(alpha = 0.6f),
                                            cursorColor = accentGreen,
                                            focusedLabelColor = accentGreen
                                        )
                                    )
                                    OutlinedTextField(
                                        value = manualPortText,
                                        onValueChange = { manualPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                        label = { Text("Port") },
                                        singleLine = true,
                                        modifier = Modifier.width(120.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = accentGreen,
                                            unfocusedBorderColor = accentGreen.copy(alpha = 0.6f),
                                            cursorColor = accentGreen,
                                            focusedLabelColor = accentGreen
                                        )
                                    )
                                }
                                OutlinedTextField(
                                    value = newLabel,
                                    onValueChange = { newLabel = it.take(24) },
                                    label = { Text("Label (optional)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = accentGreen,
                                        unfocusedBorderColor = accentGreen.copy(alpha = 0.6f),
                                        cursorColor = accentGreen,
                                        focusedLabelColor = accentGreen
                                    )
                                )
                                Button(
                                    enabled = manualHost.isNotBlank(),
                                    onClick = {
                                        val port = manualPortText.toIntOrNull() ?: 9100
                                        val sp = SavedPrinter(
                                            name = if (port == 631) "Manual IPP" else "Manual ESC/POS",
                                            host = manualHost.trim(),
                                            port = port,
                                            label = newLabel.ifBlank { null },
                                            paperWidthMm = paperWidth.toIntOrNull() ?: 80,
                                            dotsPerMm = dotsPerMm.toIntOrNull() ?: 8,
                                            initHex = initHex,
                                            cutterHex = cutterHex,
                                            drawerHex = drawerHex
                                        )
                                        printerSettings.addPrinter(sp, setDefault = savedPrinters.isEmpty())
                                        val idx = savedPrinters.indexOfFirst { it.host == sp.host && it.port == sp.port }
                                        if (idx >= 0) savedPrinters[idx] = sp else savedPrinters.add(sp)
                                        defaultPrinterId = printerSettings.getDefaultPrinter()?.id
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)
                                ) { Text("Connect Manually", fontFamily = FontFamily.Monospace) }

                                // Advanced settings (Loyverse-style)
                                TextButton(onClick = { showAdvanced = !showAdvanced }, colors = ButtonDefaults.textButtonColors(contentColor = accentGreen)) {
                                    Text(text = if (showAdvanced) "Hide Advanced" else "Show Advanced", fontFamily = FontFamily.Monospace)
                                }
                                if (showAdvanced) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = paperWidth,
                                                    onValueChange = { paperWidth = it.filter { ch -> ch.isDigit() }.take(3) },
                                                    label = { Text("Paper width (mm)") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                OutlinedTextField(
                                                    value = dotsPerMm,
                                                    onValueChange = { dotsPerMm = it.filter { ch -> ch.isDigit() }.take(2) },
                                                    label = { Text("Dots/mm") },
                                                    singleLine = true,
                                                    modifier = Modifier.width(120.dp)
                                                )
                                            }
                                            OutlinedTextField(
                                                value = initHex,
                                                onValueChange = { initHex = it },
                                                label = { Text("Initial ESC/POS (hex, comma)") },
                                                singleLine = true,
                                                placeholder = { Text("1B,40") }
                                            )
                                            OutlinedTextField(
                                                value = cutterHex,
                                                onValueChange = { cutterHex = it },
                                                label = { Text("Cutter ESC/POS (hex, comma)") },
                                                singleLine = true,
                                                placeholder = { Text("1D,56,42,00") }
                                            )
                                            OutlinedTextField(
                                                value = drawerHex,
                                                onValueChange = { drawerHex = it },
                                                label = { Text("Drawer ESC/POS (hex, comma)") },
                                                singleLine = true,
                                                placeholder = { Text("1B,70,00,19,FA") }
                                            )
                                        }
                                    }
                                }

                                // Bluetooth Printers
                                Text(
                                    text = "Bluetooth Printers",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            try {
                                                if (!BluetoothPermissionManager(context).hasBluetoothPermissions()) {
                                                    lastTestMessage = "Bluetooth permissions missing"
                                                } else {
                                                    val list = BluetoothPrintersConnections().getList()
                                                    btPrinters = list?.toList() ?: emptyList()
                                                    lastTestMessage = "Found ${btPrinters.size} Bluetooth devices"
                                                }
                                            } catch (e: Exception) {
                                                lastTestMessage = "BT scan error: ${e.message}"
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = accentGreen, contentColor = Color.Black)
                                    ) { Text("Scan BT Printers", fontFamily = FontFamily.Monospace) }
                                    // Removed global selected actions; each BT row has its own Connect button
                                }
                                if (btPrinters.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                                        btPrinters.take(6).forEach { conn ->
                                            val dev = conn.device
                                            val name = try { dev?.name ?: "Unknown" } catch (_: Exception) { "Unknown" }
                                            val addr = try { dev?.address ?: "" } catch (_: Exception) { "" }
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
                                                shape = RoundedCornerShape(0.dp),
                                                border = BorderStroke(1.dp, accentGreen)
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .padding(8.dp)
                                                        .fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(Modifier.weight(1f)) {
                                                        Text(name, style = MaterialTheme.typography.bodyMedium)
                                                        Text(addr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                                                    }
                                                    OutlinedButton(
                                                        onClick = {
                                                            coroutineScope.launch {
                                                                try {
                                                                    val dev = conn.device
                                                                    val addr = try { dev?.address ?: "bt" } catch (_: Exception) { "bt" }
                                                                    val name = try { dev?.name ?: "Bluetooth ESC/POS" } catch (_: Exception) { "Bluetooth ESC/POS" }
                                                                    val connected = withTimeout(8000) { conn.connect() }
                                                                    if (connected == null) throw IllegalStateException("BT not connected")
                                                                    val sp = SavedPrinter(
                                                                        name = name,
                                                                        host = addr,
                                                                        port = 0,
                                                                        label = (newLabel.ifBlank { null }) ?: name,
                                                                        paperWidthMm = paperWidth.toIntOrNull() ?: 80,
                                                                        dotsPerMm = dotsPerMm.toIntOrNull() ?: 8,
                                                                        initHex = initHex,
                                                                        cutterHex = cutterHex,
                                                                        drawerHex = drawerHex
                                                                    )
                                                                    printerSettings.addPrinter(sp, setDefault = savedPrinters.isEmpty())
                                                                    val idx = savedPrinters.indexOfFirst { it.host == sp.host && it.port == sp.port }
                                                                    if (idx >= 0) savedPrinters[idx] = sp else savedPrinters.add(sp)
                                                                    defaultPrinterId = printerSettings.getDefaultPrinter()?.id
                                                                    selectedBtPrinter = conn
                                                                    lastTestMessage = "Bluetooth connected • saved printer: ${sp.label ?: sp.name}"
                                                                } catch (t: Throwable) {
                                                                    selectedBtPrinter = conn
                                                                    lastTestMessage = "BT connect failed: ${t.message}"
                                                                }
                                                            }
                                                        },
                                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accentGreen),
                                                        border = BorderStroke(1.dp, accentGreen)
                                                    ) { Text("Connect", fontFamily = FontFamily.Monospace) }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Recent Print Logs
                                Text(
                                    text = "WebSocket Event Logs",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "Realtime events via WebSocket",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                )
                                if (recentLogs.isEmpty()) {
                                    Text(
                                        text = "No WebSocket logs yet",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        recentLogs.take(10).forEach { log ->
                                            val time = try { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(log.timestamp)) } catch (_: Exception) { "" }
                                            val hostPort = "${log.host}:${log.port}"
                                            val okText = if (log.success) "OK" else "FAIL"
                                            val labelText = log.label ?: ""
                                            Text(
                                                text = "[$time] ${log.type} • $okText • ${labelText} • ${hostPort}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    } // end Settings tab

                    // Footer
                    item(key = "footer") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = AboutHorizontalPadding,
                                    end = AboutHorizontalPadding,
                                    top = 24.dp
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (selectedTab == AboutTab.Settings && onShowDebug != null) {
                                TextButton(onClick = onShowDebug) {
                                    Text(
                                        text = stringResource(R.string.about_debug_settings),
                                        fontSize = 13.sp,
                                        fontFamily = BitchatFontFamily,
                                        color = colorScheme.primary
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.about_footer),
                                fontSize = 11.sp,
                                fontFamily = BitchatFontFamily,
                                color = palette.textTertiary
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                        }
                    }
                }

                // TopBar
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(colorScheme.background.copy(alpha = topBarAlpha))
                ) {
                    CloseButton(
                        onClick = onDismiss,
                        modifier = modifier
                            .align(Alignment.CenterEnd)
                            .padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }

        // Full-screen Merchant Login dialog overlay
        if (showMerchantLogin) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showMerchantLogin = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    com.bitchat.android.merchant.MerchantLoginScreen(
                        onBackClick = { showMerchantLogin = false },
                        onLoginSuccess = {
                            // Dismiss login UI
                            showMerchantLogin = false

                            // Resolve target nickname from current user phone (without '@')
                            val user = authManager.getCurrentUser()
                            val phoneNickname = user?.phone?.trim()?.removePrefix("@")

                            if (!phoneNickname.isNullOrBlank()) {
                                // Send greeting and orders info
                                coroutineScope.launch {
                                    viewModel.sendPrivateDMToNickname(phoneNickname, "Hi")

                                    // Fetch orders and forward compacted JSON per-order
                                    val authHeader = authManager.getAuthorizationHeader()
                                    val ordersText = com.bitchat.android.merchant.MerchantOrdersApi.fetchOrdersForUser(user!!.id, authHeader)
                                    if (!ordersText.isNullOrBlank()) {
                                        val compact = com.bitchat.android.merchant.MerchantOrderCompactor.compactOrders(ordersText)
                                        if (compact.isNotEmpty()) {
                                            // Send latest first (reverse original order)
                                            for (msg in compact.asReversed()) {
                                                // If any compact JSON is unexpectedly large, break into safe chunks
                                                val maxChunkChars = 400
                                                var i = 0
                                                while (i < msg.length) {
                                                    val end = minOf(i + maxChunkChars, msg.length)
                                                    viewModel.sendPrivateDMToNickname(phoneNickname, msg.substring(i, end))
                                                    i = end
                                                }
                                            }
                                        } else {
                                            // Fallback to plain message if compaction failed
                                            viewModel.sendPrivateDMToNickname(phoneNickname, "No orders data available or compaction failed.")
                                        }
                                    } else {
                                        // Optionally notify if orders fetch failed
                                        viewModel.sendPrivateDMToNickname(phoneNickname, "No orders data available or fetch failed.")
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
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
                    style = MaterialTheme.typography.titleMedium,
                    color = colorScheme.onSurface
                )
            },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.pwd_prompt_message, channelName ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = onPasswordChange,
                        label = { Text(stringResource(R.string.pwd_label), style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = BitchatFontFamily
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colorScheme.primary,
                            unfocusedBorderColor = colorScheme.outline
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirm) {
                    Text(
                        text = stringResource(R.string.join),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = stringResource(R.string.cancel),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurface
                    )
                }
            },
            containerColor = colorScheme.surface,
            tonalElevation = 8.dp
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

        AlertDialog(
            onDismissRequest = onDismiss,
            icon = {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.share_apk_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.share_apk_explanation),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurface
                    )

                    // Info box with receiver instructions
                    Surface(
                        color = colorScheme.primaryContainer.copy(alpha = 0.3f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                color = colorScheme.onSurface.copy(alpha = 0.8f),
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = onConfirm) {
                    Text(
                        text = stringResource(R.string.share_apk_confirm),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = stringResource(R.string.cancel),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurface
                    )
                }
            },
            containerColor = colorScheme.surface,
            tonalElevation = 8.dp
        )
    }
}

/** KomBLE doesn't offer bitchat's APK (sharing and "download the latest" use bitchat's GitHub releases). */
private const val KOMBLE_SHARES_BITCHAT_APK = false
