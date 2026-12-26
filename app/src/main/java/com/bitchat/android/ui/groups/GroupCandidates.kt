package com.bitchat.android.ui.groups

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

internal val StringSetSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() }
)

/** The people who can be added to a group, each with a mark for whether they are picked. */
@Composable
internal fun GroupCandidateList(
    /** Null while loading. */
    candidates: List<GroupContact>?,
    selected: Set<String>,
    @StringRes emptyText: Int,
    onToggle: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperSwap(candidates, contentKey = { it?.isNotEmpty() }) { shown ->
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            when {
                shown == null -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = palette.inkMuted,
                        trackColor = palette.sunken,
                        strokeWidth = 2.dp
                    )
                }
                shown.isEmpty() -> Row(
                    modifier = Modifier.padding(PaperSpacing.Card),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PaperRowIcon(icon = PaperIcons.UserPlus, tint = palette.inkMuted)
                    SecondaryText(stringResource(emptyText), modifier = Modifier.weight(1f))
                }
                else -> PaperRevealRows(
                    items = shown,
                    itemKey = { it.fingerprint },
                    dividerInset = GroupPersonDividerInset
                ) { candidate ->
                    val isSelected = candidate.fingerprint in selected
                    GroupPersonRow(
                        fingerprint = candidate.fingerprint,
                        name = candidate.nickname,
                        details = stringResource(
                            if (candidate.isOnMesh) R.string.group_route_mesh else R.string.group_route_nostr
                        ),
                        detailDot = if (candidate.isOnMesh) palette.accentGreen else palette.accentPurple,
                        modifier = Modifier.toggleable(
                            value = isSelected,
                            // Not someone who has just gone, whose row is closing.
                            enabled = candidates.orEmpty().any { it.fingerprint == candidate.fingerprint },
                            role = Role.Checkbox,
                            onValueChange = { onToggle(candidate.fingerprint) }
                        )
                    ) {
                        PaperCheckMark(checked = isSelected)
                    }
                }
            }
        }
    }
}

/**
 * A round selection mark: an empty hairline ring, or an ink disc with a check. Purely visual; the
 * enclosing row carries the checkbox semantics.
 */
@Composable
private fun PaperCheckMark(checked: Boolean) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .size(24.dp)
            .border(1.5.dp, palette.inkFaint.copy(alpha = 0.6f), CircleShape)
    ) {
        // Grows over the ring and hides it.
        PaperReveal(checked, style = PaperRevealStyle.Overlay) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(palette.action, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = PaperIcons.Check,
                    contentDescription = null,
                    tint = palette.onAction,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** Null until first loaded. Refreshes while shown, because opening sessions takes a moment. */
@Composable
internal fun inviteCandidates(viewModel: ChatViewModel): List<GroupContact>? {
    val candidates by produceState<List<GroupContact>?>(initialValue = null) {
        while (true) {
            value = viewModel.groupInviteCandidates()
            delay(ROUTE_REFRESH_MS)
        }
    }
    return candidates
}

internal fun Set<String>.toggled(item: String): Set<String> =
    if (item in this) this - item else this + item

private const val ROUTE_REFRESH_MS = 2_000L
