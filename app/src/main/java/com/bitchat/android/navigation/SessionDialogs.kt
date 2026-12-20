package com.bitchat.android.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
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
        PaperAlertDialog(
            onDismissRequest = { onCancelLegacyPrivateMedia(request.requestId) },
            icon = Icons.Filled.Warning,
            title = stringResource(R.string.private_media_legacy_title),
            text = stringResource(
                R.string.private_media_legacy_body,
                request.fileName,
                request.recipientNickname,
                request.warning
            ),
            confirm = PaperDialogAction(
                text = stringResource(R.string.private_media_legacy_send_once),
                onClick = { onApproveLegacyPrivateMedia(request.requestId) },
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { onCancelLegacyPrivateMedia(request.requestId) },
            ),
        )
    }

    if (showPanicConfirmation) {
        PaperAlertDialog(
            onDismissRequest = onDismissPanicConfirmation,
            icon = Icons.Filled.Warning,
            title = stringResource(R.string.panic_confirm_title),
            text = stringResource(R.string.panic_confirm_body),
            confirm = PaperDialogAction(
                text = stringResource(R.string.panic_confirm_action),
                style = PaperButtonStyle.Destructive,
                onClick = onConfirmPanic,
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = onDismissPanicConfirmation,
            ),
        )
    }
}
