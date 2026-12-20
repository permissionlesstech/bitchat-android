package com.bitchat.android.core.ui.component.button

import com.bitchat.android.core.ui.component.polished.CircleIconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R

@Composable
fun CloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    CircleIconButton(
        icon = Icons.Default.Close,
        contentDescription = stringResource(R.string.close_plain),
        onClick = onClick,
        modifier = modifier,
        size = 32.dp,
        iconSize = 16.dp,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
