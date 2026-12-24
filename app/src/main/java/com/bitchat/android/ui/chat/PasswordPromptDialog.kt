package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Password prompt dialog for password-protected channels
 * Kept as dialog since it requires user input
 */
@Composable
fun PasswordPromptDialog(
    show: Boolean,
    channelName: String?,
    passwordInput: String,
    onPasswordChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (show && channelName != null) {
        val palette = LocalPaperPalette.current

        PaperAlertDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.pwd_prompt_title),
            confirm = PaperDialogAction(
                text = stringResource(R.string.join),
                onClick = onConfirm
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = onDismiss,
                style = PaperButtonStyle.Text
            ),
            content = {
                Text(
                    text = stringResource(R.string.pwd_prompt_message, channelName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )
                val passwordLabel = stringResource(R.string.pwd_label)
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = onPasswordChange,
                    placeholder = { Text(passwordLabel, style = MaterialTheme.typography.bodyLarge) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    singleLine = true,
                    shape = PaperShapes.CardSmall,
                    colors = paperTextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = passwordLabel }
                )
            }
        )
    }
}
