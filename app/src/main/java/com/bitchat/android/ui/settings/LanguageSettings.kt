package com.bitchat.android.ui.settings

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.language.LanguagePreferenceManager
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/** App language: the row shows the current one and opens [LanguagePage] to change it. */
@Composable
internal fun LanguageGroup(onOpen: () -> Unit, modifier: Modifier = Modifier) {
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
internal fun LanguagePage(onBack: () -> Unit) {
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
