package com.bitchat.android.core.ui.component.button

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton

/**
 * Soft Paper back control for full-screen pages: the same small paper circle as [CloseButton],
 * carrying an arrow that mirrors in right-to-left layouts.
 */
@Composable
fun BackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PaperIconButton(
        icon = Icons.AutoMirrored.Filled.ArrowBack,
        contentDescription = stringResource(R.string.back),
        onClick = onClick,
        modifier = modifier,
        size = 40.dp,
        iconSize = 19.dp,
    )
}
