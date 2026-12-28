package com.bitchat.android.ui.games

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.games.MatchStatus
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Active match player screen (`GamePlayerRoute`).
 * Renders declarative Soft Paper game UI, live BLE connection / fairness state, and move log.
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

    BitchatScreenContainer(modifier = Modifier.fillMaxSize(), applySystemBarInsets = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.pageTop)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                BitchatSheetTopBar(
                    onClose = onDismiss,
                    title = { BitchatSheetTitle(match?.uiScreen?.headerTitle ?: "Match") },
                    actions = {
                        PaperIconButton(
                            icon = if (soundEnabled) PaperIcons.Volume else PaperIcons.VolumeOff,
                            contentDescription = if (soundEnabled) "Mute game sounds" else "Unmute game sounds",
                            onClick = viewModel::toggleSound
                        )
                    }
                )

                if (match == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PaperEmptyState(
                            icon = PaperIcons.Gamepad,
                            title = "Match ended",
                            body = "This game session is no longer active."
                        )
                    }
                    return@Column
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "match_status_bar") {
                        PaperCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = match.uiScreen.statusText.ifEmpty { match.gameName },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = palette.ink
                                    )
                                    val badgeColor = when (match.status) {
                                        MatchStatus.LIVE -> palette.accentGreen
                                        MatchStatus.PAUSED_RECONNECTING, MatchStatus.SYNCING -> palette.accentOrange
                                        else -> palette.inkFaint
                                    }
                                    MonoLabel(
                                        text = match.uiScreen.turnBadge.ifEmpty { match.status.label },
                                        color = badgeColor
                                    )
                                }
                                MonoLabel(
                                    text = "${match.status.label} · ${match.mode.displayLabel} · ${match.fairness.badgeLabel}",
                                    color = palette.inkFaint
                                )
                                if (match.uiScreen.headerSubtitle.isNotEmpty()) {
                                    Text(
                                        text = match.uiScreen.headerSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.inkMuted
                                    )
                                }
                            }
                        }
                    }

                    item(key = "game_surface") {
                        SoftPaperGameRenderer(
                            screen = match.uiScreen,
                            onAction = { payloadJson -> viewModel.dispatchAction(match.matchIdHex, payloadJson) }
                        )
                    }

                    if (match.uiScreen.log.isNotEmpty()) {
                        item(key = "log_hdr") { PaperSectionHeader("Move Log") }
                        item(key = "log_card") {
                            PaperCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(PaperSpacing.Card),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    match.uiScreen.log.take(12).forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatFontFamily),
                                            color = palette.inkMuted
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "leave_row") {
                        Spacer(Modifier.height(4.dp))
                        PaperButton(
                            text = "Leave & Close Match",
                            style = PaperButtonStyle.Tonal,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                viewModel.leaveOrDeleteMatch(match.matchIdHex)
                                onDismiss()
                            }
                        )
                    }
                }
            }
        }
    }
}
