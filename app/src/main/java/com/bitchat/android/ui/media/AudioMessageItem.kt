package com.bitchat.android.ui.media

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import java.text.SimpleDateFormat
import androidx.compose.ui.platform.LocalContext

@Composable
fun AudioMessageItem(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
) {
    val context = LocalContext.current
    val liveMessageIDs by com.bitchat.android.features.voice.LiveVoiceManager
        .getInstance(context).liveMessageIDs.collectAsState()
    val isLive = message.id in liveMessageIDs
    val path = message.content.trim()
    // Derive sending progress if applicable
    val (overrideProgress, overrideColor) = when (val st = message.deliveryStatus) {
        is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> {
            if (st.total > 0 && st.reached < st.total) {
                (st.reached.toFloat() / st.total.toFloat()) to null
            } else null to null
        }
        else -> null to null
    }
    MediaBubbleShell(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = meshService.myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = { onMessageLongPress?.invoke(message) },
        modifier = modifier,
    ) {
        // One width for the whole row, so the live label and the cancel button take their room
        // from the waveform rather than widening the card while the note is going out.
        Row(
            modifier = Modifier.width(232.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isLive) {
                com.bitchat.android.core.ui.component.paper.PaperDot(
                    color = com.bitchat.android.ui.theme.LocalPaperPalette.current.accentRed,
                    size = 7.dp,
                )
                Spacer(Modifier.width(5.dp))
                com.bitchat.android.core.ui.component.paper.MonoLabel(
                    text = stringResource(R.string.voice_live_label),
                    color = com.bitchat.android.ui.theme.LocalPaperPalette.current.accentRed,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
            VoiceNotePlayer(
                path = path,
                progressOverride = overrideProgress,
                progressColor = overrideColor,
                onLongPress = onMessageLongPress?.let { { it(message) } },
                modifier = Modifier.weight(1f)
            )
            val showCancel = message.sender == currentUserNickname && (message.deliveryStatus is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered)
            if (showCancel) {
                Spacer(Modifier.width(8.dp))
                com.bitchat.android.core.ui.component.paper.PaperIconButton(
                    icon = PaperIcons.Close,
                    contentDescription = stringResource(R.string.cd_cancel),
                    onClick = { onCancelTransfer?.invoke(message) },
                    size = 28.dp,
                    iconSize = 14.dp,
                )
            }
        }
    }
}
