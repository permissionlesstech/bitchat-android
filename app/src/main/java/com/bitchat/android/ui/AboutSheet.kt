package com.bitchat.android.ui

import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.core.ui.component.paper.itemMotion
import androidx.compose.ui.semantics.selected
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContent
import androidx.activity.compose.BackHandler
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSlider
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.hotspot.HotspotActivity
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.ArtiTorManager.TorState
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.NostrRelaySettings
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.ThemePreference
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.util.ShareableApkVariant
import com.bitchat.android.util.UniversalApkManager
import com.bitchat.android.util.downloadPhaseLabel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import kotlin.math.roundToInt

/** What a row says about its [value], revealed under it and aligned with its text column. */
@Composable
private fun <T : Any> RowDetail(
    value: T?,
    content: @Composable (T) -> Unit
) {
    PaperReveal(value) { shown ->
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PaperRowDividerInset, end = PaperSpacing.Card, bottom = 14.dp)
        ) {
            content(shown)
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
            label = { label(it) },
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * The About / Settings sheet.
 *
 * Opens on an identity card for the app, then a two-way switch between reading material (what
 * bitchat is and how to drive it) and grouped settings cards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutSheet(
    isPresented: Boolean,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    onShowDebug: (() -> Unit)? = null,
    onEraseEverything: () -> Unit = {},
    modifier: Modifier = Modifier,
    blockedPeople: List<BlockedPerson> = emptyList(),
    onUnblock: (BlockedPerson) -> Unit = {}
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
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    )

    val palette = LocalPaperPalette.current
    var selectedTab by rememberSaveable { mutableStateOf(AboutTab.Settings) }
    var showLanguagePage by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isPresented) { if (!isPresented) showLanguagePage = false }
    val page = rememberArrangedItems(selectedTab to blockedPeople) { (tab, blocked) -> tab to blocked.map { it.key } }

    if (isPresented) {
        BitchatScreenContainer(
            modifier = modifier,
            extendsBehindNavigationBar = true
        ) {
          AnimatedContent(
            targetState = showLanguagePage,
            transitionSpec = {
                val towardPage = targetState
                (fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    slideInHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) {
                        if (towardPage) it / 6 else -it / 6
                    }) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS))
            },
            label = "settingsPage"
          ) { languagePage ->
            if (languagePage) {
                BackHandler { showLanguagePage = false }
                LanguagePage(onBack = { showLanguagePage = false })
            } else {
            Box(modifier = Modifier.fillMaxWidth()) {
                val (shownTab, shownBlockedPeople) = page.current
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = PageHeaderHeight + 8.dp,
                        bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    ),
                ) {
                    // Header: the app's identity card.
                    item(key = "hero") {
                        AboutHero(versionName = versionName ?: "", modifier = itemMotion(page))
                    }

                    item(key = "tabs") {
                        AboutTabBar(
                            selected = selectedTab,
                            onSelect = { selectedTab = it },
                            modifier = itemMotion(page).padding(top = PaperSpacing.Group)
                        )
                    }

                    if (shownTab == AboutTab.Info) {
                        // What the app is, then how to drive it. Both are reference material a
                        // new user reads once, so they belong on the same tab.
                        item(key = "features") {
                            Column(itemMotion(page)) {
                                AboutSectionLabel(text = stringResource(R.string.about_section_about))
                                AboutFeatureCard()
                            }
                        }

                        item(key = "how_to_use") {
                            AboutHowToUseSection(itemMotion(page))
                        }
                    }

                    if (shownTab == AboutTab.Settings) {
                        item(key = "missing_access") {
                            Box(itemMotion(page)) { MissingAccessSection(accessPrompts) }
                        }

                        item(key = "appearance") {
                            AppearanceGroup(itemMotion(page))
                        }

                        item(key = "language") {
                            LanguageGroup(onOpen = { showLanguagePage = true }, itemMotion(page))
                        }

                        item(key = "settings") {
                            GeneralSettingsGroup(
                                onBackgroundModeChanged = accessPrompts::refresh,
                                modifier = itemMotion(page)
                            )
                        }

                        item(key = "network") {
                            NetworkGroup(itemMotion(page))
                        }

                        item(key = "nostr_relays") {
                            CustomNostrRelaysSection(itemMotion(page))
                        }

                        item(key = "share") {
                            ShareAppGroup(itemMotion(page))
                        }

                        blockedPeopleItems(shownBlockedPeople, page, onUnblock)

                        item(key = "erase") {
                            PaperGroup(
                                modifier = itemMotion(page)
                                    .padding(horizontal = AboutHorizontalPadding)
                                    .padding(top = PaperSpacing.Group)
                            ) {
                                PaperRow(
                                    title = stringResource(R.string.erase_everything),
                                    titleColor = palette.accentRed,
                                    leading = {
                                        PaperRowIcon(icon = PaperIcons.Trash, tint = palette.accentRed)
                                    },
                                    onClick = onEraseEverything
                                )
                            }
                        }
                    }

                    // Footer
                    item(key = "footer") {
                        Column(
                            modifier = itemMotion(page)
                                .fillMaxWidth()
                                .padding(
                                    start = AboutHorizontalPadding,
                                    end = AboutHorizontalPadding,
                                    top = 28.dp
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            PaperReveal(onShowDebug?.takeIf { shownTab == AboutTab.Settings }) { showDebug ->
                                PaperButton(
                                    text = stringResource(R.string.about_debug_settings),
                                    onClick = showDebug,
                                    modifier = Modifier.padding(bottom = 16.dp),
                                    style = PaperButtonStyle.Tonal,
                                    leadingIcon = PaperIcons.Bug,
                                    compact = true
                                )
                            }
                            MonoLabel(
                                text = stringResource(R.string.about_footer),
                                maxLines = 2,
                                style = PaperType.monoLabel.copy(textAlign = TextAlign.Center)
                            )
                            Spacer(modifier = Modifier.height(28.dp))
                        }
                    }
                }

                // The header every page has: the way out and the title. It gains an opaque paper
                // backing and a soft fade once content scrolls beneath it.
                BitchatSheetTopBar(
                    onClose = onDismiss,
                    backgroundAlpha = topBarAlpha,
                    title = { BitchatSheetTitle(text = stringResource(R.string.about_section_settings)) },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            }
          }
        }
    }
}

/** Theme and transcript style, each a segmented choice. */
@Composable
private fun AppearanceGroup(modifier: Modifier = Modifier) {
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

/** App language: the row shows the current one and opens [LanguagePage] to change it. */
@Composable
private fun LanguageGroup(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    val supportedLanguages = remember(context) {
        LanguagePreferenceManager.supportedLanguages(context)
    }
    val selectedLanguageTag = remember { LanguagePreferenceManager.currentLanguageTag() }
    val selectedLanguageName = supportedLanguages
        .firstOrNull { it.languageTag == selectedLanguageTag }
        ?.endonym
        ?: stringResource(R.string.about_system_default)

    BoxWithConstraints(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group)
            .fillMaxWidth()
    ) {
        val rowWidth = maxWidth
        PaperGroup(title = stringResource(R.string.about_language)) {
            PaperRow(
                title = stringResource(R.string.about_app_language),
                leading = { PaperRowIcon(PaperIcons.Languages) },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.widthIn(max = rowWidth * 0.45f)
                    ) {
                        Text(
                            text = selectedLanguageName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = PaperIcons.ChevronRight,
                            contentDescription = null,
                            tint = palette.inkFaint,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
                onClick = onOpen
            )
        }
    }
}

/**
 * Every language the app speaks, each in its own name, on a page of its own: the current one
 * carries a check mark. Picking one goes back to the settings, which then redraw in it.
 */
@Composable
private fun LanguagePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    val languages = remember(context) { LanguagePreferenceManager.supportedLanguages(context) }
    val currentTag = remember { LanguagePreferenceManager.currentLanguageTag() }
    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "languageTopBarAlpha"
    )
    val pick: (String) -> Unit = { tag ->
        // Back first: changing the language recreates the screen, which should then show the
        // settings rather than this page.
        onBack()
        if (tag != currentTag) LanguagePreferenceManager.setLanguage(context, tag)
    }
    val options = remember(languages) {
        listOf<Pair<String, String?>>("" to null) + languages.map { it.languageTag to it.endonym }
    }
    val systemDefault = stringResource(R.string.about_system_default)

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = PageHeaderHeight + 8.dp,
                bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            ),
        ) {
            item(key = "languages") {
                PaperGroup(
                    modifier = Modifier.padding(horizontal = AboutHorizontalPadding)
                ) {
                    options.forEachIndexed { index, (tag, name) ->
                        if (index > 0) PaperDivider(startInset = PaperSpacing.Card)
                        val selected = tag == currentTag
                        PaperRow(
                            title = name ?: systemDefault,
                            modifier = Modifier.semantics { this.selected = selected },
                            trailing = {
                                if (selected) {
                                    Icon(
                                        imageVector = PaperIcons.Check,
                                        contentDescription = null,
                                        tint = palette.ink,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            },
                            onClick = { pick(tag) }
                        )
                    }
                }
            }
        }
        BitchatSheetTopBar(
            onClose = onBack,
            backgroundAlpha = topBarAlpha,
            title = { BitchatSheetTitle(text = stringResource(R.string.about_app_language)) },
            navigationIcon = {
                BackButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, end = 2.dp))
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/** Background mode, push-to-talk, proof of work (with its difficulty) and the spam filter. */
@Composable
private fun GeneralSettingsGroup(onBackgroundModeChanged: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    LaunchedEffect(Unit) { PoWPreferenceManager.init(context) }
    val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
    val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()
    val spamFilterEnabled by SpamFilterPreferences.enabled.collectAsState()
    var backgroundEnabled by remember { mutableStateOf(com.bitchat.android.service.MeshServicePreferences.isBackgroundEnabled(true)) }
    var liveVoiceEnabled by remember {
        mutableStateOf(com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context))
    }

    val groups = remember(context) { GroupRuntime.getInstance(context.applicationContext) }
    val helpsFind by groups.helpsFindCrews.collectAsStateWithLifecycle()
    val locationAccess = rememberCrewLocationAccess(
        remember(context) { LocationChannelManager.getInstance(context.applicationContext) }
    )

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_section_settings)
    ) {
        // Background Mode Toggle
        PaperToggleRow(
            icon = PaperIcons.Bluetooth,
            title = stringResource(R.string.about_background_title),
            subtitle = stringResource(R.string.about_background_desc),
            checked = backgroundEnabled,
            onCheckedChange = { enabled ->
                backgroundEnabled = enabled
                com.bitchat.android.service.MeshServicePreferences.setBackgroundEnabled(enabled)
                // What is worth asking for, and what Settings lists as missing, depends on it.
                onBackgroundModeChanged()
                if (!enabled) {
                    com.bitchat.android.service.MeshForegroundService.stop(context)
                } else {
                    com.bitchat.android.service.MeshForegroundService.start(context)
                }
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        // Here as well as on the crew radar, for people who are in no crew themselves.
        PaperToggleRow(
            icon = PaperIcons.Radar,
            title = stringResource(R.string.crew_help_find_title),
            subtitle = stringResource(R.string.crew_help_find_note),
            checked = helpsFind,
            onCheckedChange = { helps ->
                groups.setHelpsFindCrews(helps)
                if (helps && locationAccess.blocker != CrewLocationBlocker.NONE) locationAccess.request()
            }
        )
        RevealedBlocker(
            locationAccess.blocker.takeIf { helpsFind } ?: CrewLocationBlocker.NONE,
            locationAccess.request
        )

        PaperDivider(startInset = PaperRowDividerInset)

        PaperToggleRow(
            icon = PaperIcons.Mic,
            title = stringResource(R.string.about_live_voice_title),
            subtitle = stringResource(R.string.about_live_voice_desc),
            checked = liveVoiceEnabled,
            onCheckedChange = { enabled ->
                liveVoiceEnabled = enabled
                com.bitchat.android.features.voice.LiveVoicePreferences.setEnabled(context, enabled)
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        // Proof of Work Toggle, with its difficulty revealed underneath while it is on.
        PaperToggleRow(
            icon = PaperIcons.Gauge,
            title = stringResource(R.string.about_pow),
            subtitle = stringResource(R.string.about_pow_tip),
            checked = powEnabled,
            onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
        )
        RowDetail(powEnabled.takeIf { it }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.sunken, PaperShapes.Well)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Wraps as a whole: with large text the value takes its own line instead of
                // breaking the word beside it.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.about_difficulty),
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                    AnimatedCountLabel(
                        count = powDifficulty,
                        text = stringResource(
                            R.string.about_difficulty_value,
                            powDifficulty,
                            NostrProofOfWork.estimateMiningTime(powDifficulty)
                                ?: stringResource(R.string.pow_under_a_second)
                        ),
                        style = PaperType.monoValue,
                        color = palette.inkMuted
                    )
                }

                PaperSlider(
                    value = powDifficulty.toFloat(),
                    onValueChange = { PoWPreferenceManager.setPowDifficulty(it.roundToInt()) },
                    valueRange = 0f..32f,
                    steps = 31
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
        PaperToggleRow(
            icon = PaperIcons.Funnel,
            title = stringResource(R.string.about_spam_filter_title),
            subtitle = stringResource(R.string.about_spam_filter_desc),
            checked = spamFilterEnabled,
            onCheckedChange = { SpamFilterPreferences.setEnabled(it) }
        )
    }
}

/** Tor routing (with live status) and the mesh bridge. */
@Composable
private fun NetworkGroup(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    val torMode = remember { mutableStateOf(TorPreferenceManager.get(context)) }
    val torProvider = remember { ArtiTorManager.getInstance() }
    val torStatus by torProvider.statusFlow.collectAsState()
    val torAvailable = remember { torProvider.isTorAvailable() }
    val bridgeRuntime = remember(context) {
        com.bitchat.android.bridge.BridgeRuntime.getInstance(context)
    }
    val bridgeState by bridgeRuntime.uiState.collectAsStateWithLifecycle()

    // The preference flips before Arti reacts, so avoid flashing "off".
    val torDisplay = torStatusDisplay(
        if (torStatus.mode == TorMode.OFF) torStatus.copy(mode = TorMode.ON) else torStatus
    )

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_network),
        footer = if (!torAvailable) stringResource(R.string.tor_not_available_in_this_build) else null
    ) {
        // Tor Toggle
        PaperToggleRow(
            icon = PaperIcons.ShieldCheck,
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
                { PaperDot(color = torDisplay.color) }
            } else null
        )
        RowDetail(torDisplay.takeIf { torMode.value == TorMode.ON }) { shown ->
            Text(
                text = shown.label.replaceFirstChar { it.titlecase(LocalConfiguration.current.locales[0]) },
                style = MaterialTheme.typography.bodySmall,
                color = if (torStatus.state == TorState.ERROR) palette.accentRed else palette.inkMuted,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .easedTextHeight()
            )
        }

        PaperDivider(startInset = PaperRowDividerInset)

        // Mesh Bridge & Internet Gateway Toggle (unified, off by default)
        PaperToggleRow(
            icon = PaperIcons.Mesh,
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
        RowDetail(bridgeState.activeCell.orEmpty().takeIf { bridgeState.enabled }) { activeCell ->
            PaperSwap(activeCell) { cell ->
                Text(
                    text = if (cell.isEmpty()) stringResource(R.string.about_mesh_bridge_no_cell)
                        else stringResource(R.string.about_mesh_bridge_cell, cell),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }
        PaperReveal(bridgeState.enabled && bridgeState.activeCell == null) { BridgeLocationRow() }
    }
}

/** The bridge finds its cell by location, so the way to turn that on belongs next to it. */
@Composable
private fun BridgeLocationRow() {
    val context = LocalContext.current
    val locationManager = remember(context) { LocationChannelManager.getInstance(context) }
    val access = rememberPlaceFeedLocationAccess(locationManager)
    val permission by locationManager.permissionState.collectAsStateWithLifecycle()
    val isLocationOn by locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()
    PaperReveal(!isLocationOn || permission != LocationChannelManager.PermissionState.AUTHORIZED) {
        Column {
            PaperDivider(startInset = PaperRowDividerInset)
            PaperRow(
                title = stringResource(R.string.place_feed_enable_location),
                subtitle = if (access.blocker == PlaceFeedLocationBlocker.NONE) null
                    else stringResource(access.blocker.description),
                leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                trailing = { RowChevron() },
                onClick = access.request
            )
        }
    }
}

/** Preparing the APK for offline sharing, and the two ways to hand it over. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareAppGroup(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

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
        modifier = modifier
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
                    PaperIcons.Share
                } else {
                    PaperIcons.CloudDownload
                }
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PaperSwap(
                        state = shareableApk != null,
                        modifier = Modifier.weight(1f, fill = false)
                    ) { isReady ->
                        Text(
                            text = stringResource(
                                if (isReady) R.string.prepare_apk_ready_title else R.string.prepare_apk_title
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.ink
                        )
                    }
                    PaperReveal(
                        value = availableUpdate,
                        // Its touch target is taller than a line of the title and must not stretch it.
                        modifier = Modifier.height(0.dp).wrapContentHeight(unbounded = true),
                        style = PaperRevealStyle.Inline
                    ) { update ->
                        TooltipBox(
                            positionProvider = TooltipDefaults
                                .rememberTooltipPositionProvider(),
                            tooltip = {
                                PlainTooltip {
                                    Text(
                                        stringResource(
                                            R.string.prepare_apk_update_available,
                                            update.version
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
                                    imageVector = PaperIcons.TriangleAlert,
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
                PrepareApkStatusText(status = apkStatus, progressPercent = downloadProgress)

                // Progress lives in the column, not the trailing slot, which leaves that slot
                // free for a single control.
                ApkDownloadProgressBar(
                    status = apkStatus,
                    progressPercent = downloadProgress
                )
            }

            // One control, one width, in every state. The progress readout lives in the
            // column above, so nothing else competes for this slot.
            PrepareApkControl(status = apkStatus, onEvent = apkViewModel::onEvent)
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
                    leading = { PaperRowIcon(PaperIcons.Wifi) },
                    trailing = { RowChevron() },
                    onClick = { apkViewModel.onEvent(ApkUiEvent.HotspotShareClicked) }
                )

                PaperDivider(startInset = PaperRowDividerInset)

                // === Share via Bluetooth/Email Row (Fallback) ===
                PaperRow(
                    title = stringResource(R.string.hotspot_share_other),
                    subtitle = stringResource(R.string.hotspot_share_other_subtitle),
                    leading = { PaperRowIcon(PaperIcons.Bluetooth) },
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

/** Where preparing the APK stands, under the title of its row. */
@Composable
private fun PrepareApkStatusText(status: ApkPreparationStatus, progressPercent: Int) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    PaperSwap(
        state = status to progressPercent,
        modifier = Modifier.padding(top = 2.dp),
        // Another percentage is the same line with other digits.
        contentKey = { (shown, _) -> if (shown is ApkPreparationStatus.Downloading) shown.phase else shown }
    ) { (shown, percent) ->
        Text(
            text = when (shown) {
                is ApkPreparationStatus.Loading -> stringResource(R.string.checking)
                is ApkPreparationStatus.NotDownloaded ->
                    stringResource(R.string.prepare_apk_status_not_downloaded)
                is ApkPreparationStatus.Ready -> {
                    val source = when {
                        shown.source == UniversalApkManager.ApkSource.DOWNLOADED ->
                            stringResource(R.string.prepare_apk_source_downloaded)
                        shown.variant == ShareableApkVariant.ARM64 ->
                            stringResource(R.string.prepare_apk_source_installed_arm64)
                        else ->
                            stringResource(R.string.prepare_apk_source_installed)
                    }
                    stringResource(R.string.prepare_apk_ready_detail, shown.version, shown.sizeMB, source)
                }
                is ApkPreparationStatus.Downloading ->
                    // Only the transfer has a percentage worth showing; the other
                    // phases are named instead of pretending to be at 0%.
                    if (shown.phase.hasMeasurableProgress) {
                        stringResource(R.string.prepare_apk_status_downloading, percent)
                    } else {
                        stringResource(downloadPhaseLabel(shown.phase))
                    }
                is ApkPreparationStatus.Resumable ->
                    stringResource(
                        R.string.prepare_apk_status_resumable,
                        context.resolveApkFailureMessage(shown.failure),
                        shown.progressPercent
                    )
                is ApkPreparationStatus.Error -> context.resolveApkFailureMessage(shown.failure)
            },
            style = MaterialTheme.typography.bodySmall,
            color = when (shown) {
                is ApkPreparationStatus.Error -> palette.accentRed
                is ApkPreparationStatus.Resumable -> palette.ink
                else -> palette.inkMuted
            }
        )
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
        val palette = LocalPaperPalette.current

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
                val passwordLabel = stringResource(R.string.pwd_label)
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = onPasswordChange,
                    placeholder = { Text(passwordLabel, style = MaterialTheme.typography.bodyLarge) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    singleLine = true,
                    shape = PaperShapes.CardSmall,
                    colors = paperTextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = passwordLabel }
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
        val palette = LocalPaperPalette.current

        PaperAlertDialog(
            onDismissRequest = onDismiss,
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
                        imageVector = PaperIcons.Info,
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

/**
 * Hand-added Nostr relays (parity with iOS AppInfo settings). Built-ins are
 * listed read-only; customs can be removed. Bounded by [NostrRelaySettings.maxCustomRelays].
 */
@Composable
private fun CustomNostrRelaysSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    LaunchedEffect(Unit) {
        NostrRelaySettings.init(context)
        NostrRelayManager.getInstance(context)
    }
    val customRelays by NostrRelaySettings.customRelaysFlow.collectAsState()
    var relayInput by remember { mutableStateOf("") }
    var relayError by remember { mutableStateOf<NostrRelaySettings.AddFailure?>(null) }
    var relayPendingRemoval by remember { mutableStateOf<String?>(null) }

    fun addRelay() {
        when (val result = NostrRelaySettings.add(relayInput, NostrRelayManager.builtInRelayUrls)) {
            is NostrRelaySettings.AddResult.Success -> {
                relayInput = ""
                relayError = null
                NostrRelayManager.shared.syncCustomRelays()
            }
            is NostrRelaySettings.AddResult.Failure -> {
                relayError = result.reason
            }
        }
    }

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_nostr_relays_title),
        footer = stringResource(R.string.about_nostr_relays_desc)
    ) {
        NostrRelayManager.builtInRelayUrls.sorted().forEachIndexed { index, relay ->
            if (index > 0) PaperDivider(startInset = PaperRowDividerInset)
            PaperRow(
                title = relay,
                subtitle = stringResource(R.string.about_nostr_relays_built_in),
                leading = { PaperRowIcon(icon = PaperIcons.RadioTower) }
            )
        }

        PaperReveal(visible = customRelays.isNotEmpty()) {
            PaperDivider(startInset = PaperRowDividerInset)
        }
        PaperRevealRows(
            items = customRelays,
            itemKey = { it },
            dividerInset = PaperRowDividerInset
        ) { relay ->
            PaperRow(
                title = relay,
                leading = { PaperRowIcon(icon = PaperIcons.Link) },
                trailing = {
                    PaperIconButton(
                        icon = PaperIcons.Trash,
                        contentDescription = stringResource(R.string.about_nostr_relays_remove_cd),
                        onClick = { relayPendingRemoval = relay },
                        flat = true,
                        tint = palette.accentRed
                    )
                }
            )
        }

        PaperReveal(visible = customRelays.size < NostrRelaySettings.maxCustomRelays) {
            Column {
                PaperDivider(startInset = PaperRowDividerInset)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = relayInput,
                        onValueChange = {
                            relayInput = it
                            relayError = null
                        },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                text = stringResource(R.string.about_nostr_relays_placeholder),
                                style = MaterialTheme.typography.bodySmall
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall,
                        shape = PaperShapes.CardSmall,
                        colors = paperTextFieldColors(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(onDone = { addRelay() })
                    )
                    PaperIconButton(
                        icon = PaperIcons.Plus,
                        contentDescription = stringResource(R.string.about_nostr_relays_add_cd),
                        onClick = { addRelay() },
                        flat = true,
                        enabled = relayInput.trim().isNotEmpty(),
                        tint = if (relayInput.trim().isNotEmpty()) palette.action else palette.inkFaint
                    )
                }
            }
        }

        PaperReveal(relayError) { reason ->
            val err = when (reason) {
                NostrRelaySettings.AddFailure.Malformed ->
                    stringResource(R.string.about_nostr_relays_error_malformed)
                NostrRelaySettings.AddFailure.AlreadyPresent ->
                    stringResource(R.string.about_nostr_relays_error_duplicate)
                NostrRelaySettings.AddFailure.LimitReached ->
                    stringResource(
                        R.string.about_nostr_relays_error_limit,
                        NostrRelaySettings.maxCustomRelays
                    )
            }
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = palette.accentRed,
                modifier = Modifier
                    .padding(horizontal = PaperSpacing.Card, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }

    relayPendingRemoval?.let { relay ->
        PaperAlertDialog(
            onDismissRequest = { relayPendingRemoval = null },
            title = stringResource(R.string.about_nostr_relays_remove_title),
            text = stringResource(R.string.about_nostr_relays_remove_message, relay),
            confirm = PaperDialogAction(
                text = stringResource(R.string.about_nostr_relays_remove_confirm),
                onClick = {
                    NostrRelaySettings.remove(relay)
                    NostrRelayManager.shared.syncCustomRelays()
                    relayError = null
                    relayPendingRemoval = null
                },
                style = PaperButtonStyle.Destructive
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = { relayPendingRemoval = null },
                style = PaperButtonStyle.Text
            )
        )
    }
}
