package com.bitchat.android.ui.settings

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContent
import androidx.activity.compose.BackHandler
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.ui.chat.MissingAccessSection
import com.bitchat.android.ui.people.BlockedPerson
import com.bitchat.android.ui.people.blockedPeopleItems
import com.bitchat.android.ui.settings.share.ShareAppGroup
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.onboarding.AccessPromptsViewModel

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

    var selectedTab by rememberSaveable { mutableStateOf(AboutTab.Settings) }
    var showLanguagePage by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isPresented) { if (!isPresented) showLanguagePage = false }
    val openLanguages = { showLanguagePage = true }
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

                    if (shownTab == AboutTab.Info) infoItems(page)

                    if (shownTab == AboutTab.Settings) {
                        settingsItems(
                            page = page,
                            accessPrompts = accessPrompts,
                            blockedPeople = shownBlockedPeople,
                            onUnblock = onUnblock,
                            onOpenLanguages = openLanguages,
                            onEraseEverything = onEraseEverything
                        )
                    }

                    item(key = "footer") {
                        AboutFooter(
                            onShowDebug = onShowDebug?.takeIf { shownTab == AboutTab.Settings },
                            modifier = itemMotion(page)
                        )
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

/**
 * What the app is, then how to drive it. Both are reference material a new user reads once, so
 * they belong on the same tab.
 */
private fun LazyListScope.infoItems(page: ArrangedItems<*>) {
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

private fun LazyListScope.settingsItems(
    page: ArrangedItems<*>,
    accessPrompts: AccessPromptsViewModel,
    blockedPeople: List<BlockedPerson>,
    onUnblock: (BlockedPerson) -> Unit,
    onOpenLanguages: () -> Unit,
    onEraseEverything: () -> Unit
) {
    item(key = "missing_access") {
        Box(itemMotion(page)) { MissingAccessSection(accessPrompts) }
    }

    item(key = "appearance") {
        AppearanceGroup(itemMotion(page))
    }

    item(key = "language") {
        LanguageGroup(onOpen = onOpenLanguages, itemMotion(page))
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

    item(key = "share") {
        ShareAppGroup(itemMotion(page))
    }

    blockedPeopleItems(blockedPeople, page, onUnblock)

    item(key = "erase") {
        EraseEverythingGroup(onEraseEverything, itemMotion(page))
    }
}

@Composable
private fun EraseEverythingGroup(onEraseEverything: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    PaperGroup(
        modifier = modifier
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

/** The closing line, below the way into the debug settings where [onShowDebug] offers one. */
@Composable
private fun AboutFooter(onShowDebug: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = AboutHorizontalPadding,
                end = AboutHorizontalPadding,
                top = 28.dp
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PaperReveal(onShowDebug) { showDebug ->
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
