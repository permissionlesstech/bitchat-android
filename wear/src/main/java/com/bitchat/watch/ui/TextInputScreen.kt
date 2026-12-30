package com.bitchat.watch.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.theme.ChatVisualTokens

/**
 * Full-screen text input: field auto-focused so the watch IME (with its built-in dictation)
 * opens immediately, plus a dedicated dictation button using the system speech recognizer.
 * The line above the field names the destination, so a message is never sent to the wrong
 * place; the two round buttons match the chat action bar.
 */
@Composable
fun TextInputScreen(
    recipient: String?,
    autoFocus: Boolean = true,
    onSend: (String) -> Unit,
) {
    val palette = LocalPaperPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    val dictationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                WearHaptics.tick(context)
                onSend(spoken.trim())
            }
        }
    }

    val dictation = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak")
    }
    // A watch without a microphone may have nothing that listens.
    var canDictate by remember { mutableStateOf(dictation.resolveActivity(context.packageManager) != null) }

    fun send() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) {
            keyboardController?.hide()
            WearHaptics.tick(context)
            onSend(trimmed)
            text = ""
        }
    }

    LaunchedEffect(autoFocus) { if (autoFocus) focusRequester.requestFocus() }

    val canSend = text.isNotBlank()
    val sendContainer by animateColorAsState(
        targetValue = if (canSend) MaterialTheme.colorScheme.primary else palette.card,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "sendContainer",
    )
    val sendIcon by animateColorAsState(
        targetValue = if (canSend) MaterialTheme.colorScheme.onPrimary else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "sendIcon",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The phone's marks for the same two kinds of message: private, or everyone on the mesh.
            Icon(
                imageVector = if (recipient != null) PaperIcons.Lock else PaperIcons.RadioTower,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = recipient?.let { "To $it" } ?: "To Mesh",
                style = ChatVisualTokens.SystemActionStyle,
                color = palette.inkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        CompositionLocalProvider(LocalTextSelectionColors provides HiddenHandleSelectionColors) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = ChatVisualTokens.MessageBodyStyle.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .clip(FieldShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(1.dp, palette.composerBorder, FieldShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                decorationBox = { innerTextField ->
                    Box {
                        if (text.isEmpty()) {
                            Text(
                                text = "Message",
                                style = ChatVisualTokens.MessageBodyStyle,
                                color = palette.inkFaint
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canDictate) {
                RoundActionButton(
                    onClick = {
                        try {
                            dictationLauncher.launch(dictation)
                        } catch (_: ActivityNotFoundException) {
                            WearHaptics.reject(context)
                            canDictate = false
                        }
                    },
                    container = palette.card,
                ) {
                    Icon(
                        imageVector = PaperIcons.Mic,
                        contentDescription = "Dictate",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(ActionIconSize)
                    )
                }
            }
            RoundActionButton(
                onClick = { send() },
                enabled = canSend,
                container = sendContainer,
            ) {
                Icon(
                    imageVector = PaperIcons.ArrowUp,
                    contentDescription = "Send",
                    tint = sendIcon,
                    modifier = Modifier.size(ActionIconSize)
                )
            }
        }
    }
}

private val FieldShape = RoundedCornerShape(18.dp)
