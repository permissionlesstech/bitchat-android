package com.bitchat.android.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/**
 * Shows the channel password dialog for as long as the prompt state asks for it. The typed
 * password lives only while the prompt is open.
 */
@Composable
internal fun ChannelPasswordPrompt(
    showPrompt: StateFlow<Boolean>,
    promptChannel: StateFlow<String?>,
    onSubmit: (channel: String, password: String) -> Boolean,
    onDismiss: () -> Unit,
    dialog: @Composable (
        show: Boolean,
        channelName: String?,
        passwordInput: String,
        onPasswordChange: (String) -> Unit,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit
    ) -> Unit = { show, channelName, passwordInput, onPasswordChange, onConfirm, dismiss ->
        PasswordPromptDialog(show, channelName, passwordInput, onPasswordChange, onConfirm, dismiss)
    }
) {
    val show by showPrompt.collectAsStateWithLifecycle()
    val channel by promptChannel.collectAsStateWithLifecycle()
    var passwordInput by remember(show, channel) { mutableStateOf("") }

    dialog(
        show,
        channel,
        passwordInput,
        { passwordInput = it },
        {
            val target = channel
            if (target != null && passwordInput.isNotEmpty() && onSubmit(target, passwordInput)) {
                onDismiss()
            }
        },
        onDismiss
    )
}
