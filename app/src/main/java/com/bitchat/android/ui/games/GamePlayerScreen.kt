package com.bitchat.android.ui.games

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.MatchStatus
import com.bitchat.android.games.UiTone
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Focused Soft Paper match screen (`GamePlayerRoute`).
 */
@Composable
fun GamePlayerScreen(
    matchId: String,
    viewModel: GamesViewModel,
    onDismiss: () -> Unit
) {
    val activeMatches by viewModel.activeMatches.collectAsStateWithLifecycle()
    val soundEnabled by viewModel.soundEnabled.collectAsStateWithLifecycle()
    val match = activeMatches.firstOrNull { it.matchIdHex == matchId }
    val palette = LocalPaperPalette.current
    val listState = rememberLazyListState()
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var menuOpen by remember { mutableStateOf(false) }
    var confirmResign by remember { mutableStateOf(false) }

    val resignAction = remember(match?.uiScreen?.actions) {
        match?.uiScreen?.actions?.firstOrNull { it.id == "resign" }
    }
    val headerSubtitle = remember(match?.status, match?.mode) {
        match?.let {
            when (it.status) {
                MatchStatus.PAUSED_RECONNECTING -> "RECONNECTING"
                MatchStatus.SYNCING -> "SYNCING"
                MatchStatus.WAITING_ACCEPT -> "WAITING"
                MatchStatus.FINISHED -> "FINISHED"
                MatchStatus.LIVE -> "BLUETOOTH"
                MatchStatus.LOCAL -> when (it.mode) {
                    GameMode.SOLO -> "SOLO"
                    GameMode.PASS_AND_PLAY -> "PASS & PLAY"
                    else -> "LOCAL"
                }
            }
        }
    }

    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                onClose = onDismiss,
                backgroundAlpha = rememberTopBarAlpha(listState),
                modifier = Modifier.zIndex(1f),
                title = {
                    BitchatSheetTitle(
                        text = match?.uiScreen?.headerTitle ?: "Match",
                        subtitle = headerSubtitle
                    )
                },
                actions = {
                    if (match != null) {
                        Box {
                            PaperIsland {
                                PaperIslandAction(
                                    icon = if (soundEnabled) PaperIcons.Volume else PaperIcons.VolumeOff,
                                    contentDescription = if (soundEnabled) "Mute sounds" else "Unmute sounds",
                                    onClick = viewModel::toggleSound
                                )
                                PaperIslandAction(
                                    icon = PaperIcons.Ellipsis,
                                    contentDescription = "Match options",
                                    onClick = { menuOpen = true }
                                )
                            }
                            PaperDropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                actions = buildList {
                                    if (resignAction != null) {
                                        add(
                                            PaperMenuAction(
                                                title = "Resign",
                                                icon = PaperIcons.Flag,
                                                isDestructive = true,
                                                onClick = { confirmResign = true }
                                            )
                                        )
                                    }
                                    add(
                                        PaperMenuAction(
                                            title = "Leave match",
                                            icon = PaperIcons.LogOut,
                                            isDestructive = true,
                                            onClick = {
                                                viewModel.leaveOrDeleteMatch(match.matchIdHex)
                                                onDismiss()
                                            }
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            )

            if (match == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PaperEmptyState(
                        icon = PaperIcons.Gamepad,
                        title = "Match ended",
                        body = "This session is no longer active."
                    )
                }
                return@Column
            }

            val hasDangerBanner = match.uiScreen.banners.any { it.tone == UiTone.DANGER }
            val statusDotColor = when {
                hasDangerBanner -> palette.accentRed
                match.status == MatchStatus.PAUSED_RECONNECTING ||
                    match.status == MatchStatus.SYNCING ||
                    match.status == MatchStatus.WAITING_ACCEPT -> palette.accentOrange
                match.status == MatchStatus.LIVE -> palette.accentGreen
                else -> null
            }
            val rightCaption = when {
                match.mode.isMpm && match.uiScreen.turnBadge.isNotEmpty() -> match.uiScreen.turnBadge
                match.uiScreen.log.isNotEmpty() -> "${match.uiScreen.log.size} MOVES"
                else -> ""
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = PaperSpacing.Screen,
                    end = PaperSpacing.Screen,
                    top = 8.dp,
                    bottom = 28.dp + navigationBarBottom
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Single quiet status strip directly on paper — no redundant card chrome
                item(key = "status_strip") {
                    Row(
                        modifier = Modifier
                            .animateItem()
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PaperReveal(statusDotColor, style = PaperRevealStyle.Inline) { dot ->
                                PaperDot(color = dot, size = 7.dp)
                            }
                            Text(
                                text = match.uiScreen.statusText.ifEmpty { match.gameName },
                                style = MaterialTheme.typography.titleMedium,
                                color = if (hasDangerBanner) palette.accentRed else palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (rightCaption.isNotEmpty()) {
                            MonoLabel(
                                text = rightCaption,
                                color = when {
                                    match.mode.isMpm && match.uiScreen.turnBadge == "YOUR TURN" -> palette.accentGreen
                                    else -> palette.inkFaint
                                }
                            )
                        }
                    }
                }

                // Board & contextual gameplay actions (resign lives safely in overflow menu)
                item(key = "game_surface") {
                    val suppressDuplicateCheckBanner =
                        match.uiScreen.banners.size == 1 &&
                            match.uiScreen.banners.first().tone == UiTone.DANGER &&
                            match.uiScreen.statusText.contains("check", ignoreCase = true)
                    SoftPaperGameRenderer(
                        screen = match.uiScreen,
                        excludedActionIds = setOf("resign"),
                        showBanners = !suppressDuplicateCheckBanner,
                        onAction = { payloadJson -> viewModel.dispatchAction(match.matchIdHex, payloadJson) },
                        modifier = Modifier.animateItem()
                    )
                }

                // Quiet single-row move ribbon instead of a tall card
                item(key = "move_strip") {
                    PaperReveal(match.uiScreen.log.isNotEmpty(), modifier = Modifier.animateItem()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(match.uiScreen.log.take(24), key = { idx, line -> "${idx}_$line" }) { index, line ->
                                Box(
                                    modifier = Modifier
                                        .clip(PaperShapes.Chip)
                                        .background(if (index == 0) palette.card else palette.sunken)
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = BitchatFontFamily),
                                        color = if (index == 0) palette.ink else palette.inkMuted,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmResign && match != null && resignAction != null) {
        PaperAlertDialog(
            onDismissRequest = { confirmResign = false },
            title = "Resign match?",
            text = "This ends the game immediately.",
            confirm = PaperDialogAction(
                text = "Resign",
                style = PaperButtonStyle.Destructive,
                onClick = {
                    confirmResign = false
                    viewModel.dispatchAction(match.matchIdHex, resignAction.payloadJson)
                }
            ),
            dismiss = PaperDialogAction(
                text = "Cancel",
                style = PaperButtonStyle.Text,
                onClick = { confirmResign = false }
            )
        )
    }
}
