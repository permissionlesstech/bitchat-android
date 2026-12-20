package com.bitchat.android.core.ui.component.button

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton

/** Soft Paper close control: a small paper circle lifted off the sheet. */
@Composable
fun CloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PaperIconButton(
        icon = Icons.Default.Close,
        contentDescription = stringResource(R.string.close_plain),
        onClick = onClick,
        modifier = modifier,
        size = 40.dp,
        iconSize = 19.dp,
    )
}
