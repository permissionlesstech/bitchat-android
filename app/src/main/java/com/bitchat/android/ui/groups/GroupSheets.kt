package com.bitchat.android.ui.groups

import androidx.compose.foundation.layout.WindowInsets
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.TitledList
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The one action a group sheet leads up to, always in reach below its list. */
@Composable
internal fun GroupSheetButton(text: String, isEnabled: Boolean, onClick: () -> Unit) {
    PaperButton(
        text = text,
        onClick = onClick,
        enabled = isEnabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupSheet(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    isOpen: Boolean = true,
    /** Stays below the list, above the keyboard. */
    bottomBar: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        isOpen = isOpen,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        TitledList(title, onDismiss, bottomBar, content = content)
    }
}

@Composable
internal fun SecondaryText(
    text: String,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        textAlign = textAlign,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalPaperPalette.current.inkMuted
    )
}
