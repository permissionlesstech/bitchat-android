package com.bitchat.android.ui.games

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.games.PendingChallenge
import com.bitchat.android.ui.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Channels entry row for Games, placed directly beneath Notices inside the Nearby card.
 */
@Composable
fun GamesRow(
    activeMatchCount: Int,
    pendingChallengeCount: Int,
    beaconActive: Boolean,
    onOpen: () -> Unit
) {
    val subtitle = when {
        pendingChallengeCount > 0 -> "$pendingChallengeCount incoming challenge${if (pendingChallengeCount > 1) "s" else ""}"
        activeMatchCount > 0 -> "$activeMatchCount active match${if (activeMatchCount > 1) "es" else ""}"
        beaconActive -> "Open to Play beacon active"
        else -> "Chess, mesh party & offline games"
    }
    PaperRow(
        title = "Games",
        subtitle = subtitle,
        leading = { PaperRowIcon(icon = PaperIcons.Gamepad) },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (pendingChallengeCount > 0) {
                    PaperBadge(text = pendingChallengeCount.toString())
                }
                RowChevron()
            }
        },
        onClick = onOpen
    )
}

/**
 * Subtle, non-intrusive challenge strip under the Nearby chat header when a nearby peer
 * sends an MPM challenge. Trusted contacts offer instant Accept; strangers stay calm and dismissible.
 */
@Composable
fun ChallengeStrip(
    challenges: List<PendingChallenge>,
    onAccept: (PendingChallenge) -> Unit,
    onOpenGames: () -> Unit,
    modifier: Modifier = Modifier
) {
    val first = challenges.firstOrNull() ?: return
    val palette = LocalPaperPalette.current
    Column(modifier.fillMaxWidth().background(palette.paper.copy(alpha = 0.95f))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onOpenGames)
                .padding(horizontal = PaperSpacing.Card, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PaperRowIcon(
                icon = PaperIcons.Gamepad,
                tint = if (first.isFromTrustedContact) palette.accentGreen else palette.ink
            )
            Text(
                text = "${first.fromNickname} invited you to ${first.gameName}",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (first.isFromTrustedContact && !first.missingScript && !first.versionMismatch) {
                PaperButton(
                    text = "Accept",
                    style = PaperButtonStyle.Primary,
                    compact = true,
                    onClick = { onAccept(first) }
                )
            } else {
                Icon(
                    imageVector = PaperIcons.ChevronRight,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        PaperDivider()
    }
}
