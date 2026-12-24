package com.bitchat.android.ui.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.people.PeerAvatar
import com.bitchat.android.ui.people.PeerAvatarSize
import com.bitchat.android.ui.people.groupMemberColor
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Divider inset for rows led by a [PeerAvatar]. */
internal val GroupPersonDividerInset = PaperSpacing.Card + PeerAvatarSize + 12.dp

/** A person in a group list, in the colour they have in chat. */
@Composable
internal fun GroupPersonRow(
    fingerprint: String,
    name: String,
    details: String,
    modifier: Modifier = Modifier,
    avatarName: String = name,
    detailDot: Color? = null,
    isSelf: Boolean = false,
    trailing: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PeerAvatar(
            name = avatarName,
            color = if (isSelf) palette.accentOrange else groupMemberColor(fingerprint, palette),
            modifier = Modifier.clearAndSetSemantics { }
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (detailDot != null) PaperDot(color = detailDot, size = 6.dp)
                    MonoLabel(text = details)
                }
            }
        }
        trailing()
    }
}
