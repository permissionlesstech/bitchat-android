package com.bitchat.android.ui.placefeed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The "⋯" at the end of a post's first line, and its menu. Both open through [menu]. */
@Composable
internal fun PostMenuButton(menu: MutableState<Boolean>, actions: List<PaperMenuAction>) {
    val palette = LocalPaperPalette.current
    var expanded by menu
    Box {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = { expanded = true },
                    onClickLabel = stringResource(R.string.place_feed_more_actions)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Ellipsis,
                contentDescription = stringResource(R.string.place_feed_more_actions),
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        PaperDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            actions = actions
        )
    }
}
