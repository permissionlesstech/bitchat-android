package com.bitchat.android.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.ChannelPasswordPrompt
import com.bitchat.android.ui.LegacyPrivateMediaConsentRequest
import com.bitchat.android.ui.PendingDeepLinkVerification
import com.bitchat.android.ui.formatFingerprint
import com.bitchat.android.ui.theme.PaperType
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
    pendingDeepLinkVerification: StateFlow<PendingDeepLinkVerification?>,
    onConfirmDeepLinkVerification: (requestId: String) -> Unit,
    onDismissDeepLinkVerification: (requestId: String) -> Unit,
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
            icon = PaperIcons.TriangleAlert,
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

    val deepLinkVerification by pendingDeepLinkVerification.collectAsStateWithLifecycle()
    deepLinkVerification?.let { request ->
        val bodyRes = if (request.isDirectConnection) {
            R.string.verify_deeplink_confirm_direct
        } else {
            R.string.verify_deeplink_confirm_relayed
        }
        PaperAlertDialog(
            onDismissRequest = { onDismissDeepLinkVerification(request.requestId) },
            icon = PaperIcons.TriangleAlert,
            title = stringResource(R.string.verify_deeplink_confirm_title, request.liveNickname),
            confirm = PaperDialogAction(
                text = stringResource(R.string.verify_title),
                onClick = { onConfirmDeepLinkVerification(request.requestId) },
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { onDismissDeepLinkVerification(request.requestId) },
            ),
            content = {
                Text(
                    text = stringResource(bodyRes),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = formatFingerprint(request.fingerprint),
                    style = PaperType.monoValue.copy(textDirection = TextDirection.Ltr)
                )
            },
        )
    }

    if (showPanicConfirmation) {
        PaperAlertDialog(
            onDismissRequest = onDismissPanicConfirmation,
            icon = PaperIcons.TriangleAlert,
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
