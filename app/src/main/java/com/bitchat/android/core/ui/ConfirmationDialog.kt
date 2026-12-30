package com.bitchat.android.core.ui

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction

@Composable
internal fun ConfirmationDialog(
    title: String,
    text: String,
    @StringRes confirm: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    @StringRes dismiss: Int = android.R.string.cancel,
    confirmStyle: PaperButtonStyle = PaperButtonStyle.Destructive
) {
    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = text,
        confirm = PaperDialogAction(
            text = stringResource(confirm),
            onClick = {
                onDismiss()
                onConfirm()
            },
            style = confirmStyle
        ),
        dismiss = PaperDialogAction(
            text = stringResource(dismiss),
            onClick = onDismiss,
            style = PaperButtonStyle.Text
        )
    )
}
