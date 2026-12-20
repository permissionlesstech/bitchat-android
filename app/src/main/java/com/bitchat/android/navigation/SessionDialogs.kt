package com.bitchat.android.navigation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.ui.ChannelPasswordPrompt
import com.bitchat.android.ui.LegacyPrivateMediaConsentRequest
import kotlinx.coroutines.flow.StateFlow

/**
 * Session-wide modal dialogs hoisted above [BitchatNavDisplay] whenever [ChatRoute] is root so
 * prompts raised from any full-screen destination (private chat, peer list, channels) appear
 * immediately instead of being trapped behind a paused screen.
 */
@Composable
fun SessionDialogs(
    showPasswordPrompt: StateFlow<Boolean>,
    passwordPromptChannel: StateFlow<String?>,
    onSubmitChannelPassword: (channel: String, password: String) -> Boolean,
    onDismissPasswordPrompt: () -> Unit,
    legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?>,
    onApproveLegacyPrivateMedia: (requestId: String) -> Unit,
    onCancelLegacyPrivateMedia: (requestId: String) -> Unit,
    showPanicConfirmation: Boolean,
    onConfirmPanic: () -> Unit,
    onDismissPanicConfirmation: () -> Unit
) {
    ChannelPasswordPrompt(
        showPrompt = showPasswordPrompt,
        promptChannel = passwordPromptChannel,
        onSubmit = onSubmitChannelPassword,
        onDismiss = onDismissPasswordPrompt
    )

    val consent by legacyPrivateMediaConsent.collectAsStateWithLifecycle()
    consent?.let { request ->
        AlertDialog(
            onDismissRequest = { onCancelLegacyPrivateMedia(request.requestId) },
            title = { Text(stringResource(R.string.private_media_legacy_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.private_media_legacy_body,
                        request.fileName,
                        request.recipientNickname,
                        request.warning
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { onApproveLegacyPrivateMedia(request.requestId) }) {
                    Text(stringResource(R.string.private_media_legacy_send_once))
                }
            },
            dismissButton = {
                TextButton(onClick = { onCancelLegacyPrivateMedia(request.requestId) }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showPanicConfirmation) {
        AlertDialog(
            onDismissRequest = onDismissPanicConfirmation,
            title = { Text(stringResource(R.string.panic_confirm_title)) },
            text = { Text(stringResource(R.string.panic_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = onConfirmPanic,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(stringResource(R.string.panic_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPanicConfirmation) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}
