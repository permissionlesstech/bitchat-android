package com.bitchat.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.NoEncryption
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Warning as OutlinedWarning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.theme.BitchatPalette
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

private data class SecurityStatusInfo(
    val text: String,
    val icon: ImageVector,
    val tint: Color,
    /** True when the state carries meaning worth a hue (verified/encrypted/failed). */
    val emphasized: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityVerificationSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    if (!isPresented) return

    val peerID by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val peerSessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()

    val palette = LocalBitchatPalette.current
    val peerHexRegex = remember { Regex("^[0-9a-fA-F]{16}$") }

    BitchatBottomSheet(
        modifier = modifier,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SecurityVerificationHeader(onClose = onDismiss)

            if (peerID == null) {
                PaperEmptyState(
                    icon = Icons.Outlined.Fingerprint,
                    title = stringResource(R.string.fingerprint_no_peer),
                    modifier = Modifier.padding(top = 24.dp),
                )
            } else {
                val selectedPeerID = peerID!!
                val displayName = viewModel.resolvePeerDisplayNameForFingerprint(selectedPeerID)
                val fingerprint = viewModel.getPeerFingerprintForDisplay(selectedPeerID)
                val isVerified = fingerprint != null && verifiedFingerprints.contains(fingerprint)
                val activeMeshPeerID = ContactDirectory.resolve(selectedPeerID).meshPeerID
                val sessionState = resolveConversationSessionState(
                    conversationID = selectedPeerID,
                    activeMeshPeerID = activeMeshPeerID,
                    peerSessionStates = peerSessionStates
                )
                val statusInfo = buildStatusInfo(
                    isVerified = isVerified,
                    sessionState = sessionState,
                    palette = palette
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = PaperSpacing.Screen)
                        .padding(top = 8.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
                ) {
                    SecurityStatusCard(
                        displayName = displayName,
                        statusInfo = statusInfo
                    )

                    PaperCard(modifier = Modifier.fillMaxWidth()) {
                        FingerprintBlock(
                            title = stringResource(R.string.fingerprint_their),
                            fingerprint = fingerprint
                        )
                        PaperDivider()
                        FingerprintBlock(
                            title = stringResource(R.string.fingerprint_yours),
                            fingerprint = viewModel.getMyFingerprint()
                        )
                    }

                    SecurityVerificationActions(
                        isVerified = isVerified,
                        fingerprint = fingerprint,
                        displayName = displayName,
                        canStartHandshake = fingerprint == null && selectedPeerID.matches(peerHexRegex),
                        onStartHandshake = { viewModel.initiateMeshHandshake(selectedPeerID) },
                        onVerify = { fp -> viewModel.verifyFingerprintValue(fp) },
                        onUnverify = { fp -> viewModel.unverifyFingerprintValue(fp) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SecurityVerificationHeader(
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PaperSpacing.Screen + 4.dp, end = PaperSpacing.Screen, top = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.weight(1f)) {
            BitchatSheetTitle(text = stringResource(R.string.security_verification_title))
        }
        val dismiss = LocalSheetDismiss.current
        CloseButton(onClick = { dismiss?.invoke() ?: onClose() })
    }
}

@Composable
private fun buildStatusInfo(
    isVerified: Boolean,
    sessionState: String?,
    palette: BitchatPalette
): SecurityStatusInfo {
    val text = when {
        isVerified -> stringResource(R.string.fingerprint_status_verified)
        sessionState == "established" -> stringResource(R.string.fingerprint_status_encrypted)
        sessionState == "handshaking" -> stringResource(R.string.fingerprint_status_handshaking)
        sessionState == "failed" -> stringResource(R.string.fingerprint_status_failed)
        else -> stringResource(R.string.fingerprint_status_uninitialized)
    }
    val icon = when {
        isVerified -> Icons.Filled.Verified
        sessionState == "handshaking" -> Icons.Outlined.Sync
        sessionState == "failed" -> Icons.Outlined.OutlinedWarning
        sessionState == "established" -> Icons.Filled.Lock
        else -> Icons.Outlined.NoEncryption
    }
    // Colour is information: green when the channel is secure, warm red when it broke, and
    // plain ink for the in-between states.
    val tint = when {
        isVerified -> palette.accentGreen
        sessionState == "failed" -> palette.accentRed
        sessionState == "established" -> palette.accentGreen
        sessionState == "handshaking" -> palette.inkMuted
        else -> palette.inkFaint
    }
    val emphasized = isVerified || sessionState == "established" || sessionState == "failed"
    return SecurityStatusInfo(text, icon, tint, emphasized)
}

@Composable
private fun SecurityStatusCard(
    displayName: String,
    statusInfo: SecurityStatusInfo
) {
    val palette = LocalBitchatPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = PaperSpacing.Card, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(
                        if (statusInfo.emphasized) statusInfo.tint.copy(alpha = 0.12f) else palette.sunken,
                        RoundedCornerShape(14.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = statusInfo.icon,
                    contentDescription = null,
                    tint = statusInfo.tint,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                MonoLabel(
                    text = statusInfo.text,
                    color = if (statusInfo.emphasized) statusInfo.tint else palette.inkFaint
                )
            }
        }
    }
}

@Composable
private fun SecurityVerificationActions(
    isVerified: Boolean,
    fingerprint: String?,
    displayName: String,
    canStartHandshake: Boolean,
    onStartHandshake: () -> Unit,
    onVerify: (String) -> Unit,
    onUnverify: (String) -> Unit
) {
    val palette = LocalBitchatPalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (canStartHandshake) {
            PaperButton(
                text = stringResource(R.string.fingerprint_start_handshake),
                onClick = onStartHandshake,
                style = PaperButtonStyle.Primary,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (isVerified) {
            VerificationStatusRow(
                icon = Icons.Filled.Verified,
                tint = palette.accentGreen,
                text = stringResource(R.string.fingerprint_verified_label),
                textTint = palette.accentGreen,
            )
            Text(
                text = stringResource(R.string.fingerprint_verified_message),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            PaperButton(
                text = stringResource(R.string.verify_remove),
                onClick = { fingerprint?.let(onUnverify) },
                style = PaperButtonStyle.Destructive,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            VerificationStatusRow(
                icon = Icons.Outlined.GppMaybe,
                tint = palette.inkMuted,
                text = stringResource(R.string.fingerprint_not_verified_label),
                textTint = palette.ink,
            )
            Text(
                text = stringResource(R.string.fingerprint_not_verified_message_fmt, displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                textAlign = TextAlign.Center
            )
            if (fingerprint != null) {
                Spacer(modifier = Modifier.height(4.dp))
                PaperButton(
                    text = stringResource(R.string.fingerprint_mark_verified),
                    onClick = { onVerify(fingerprint) },
                    style = PaperButtonStyle.Primary,
                    leadingIcon = Icons.Filled.Verified,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun VerificationStatusRow(
    icon: ImageVector,
    tint: Color,
    text: String,
    textTint: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.size(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = textTint
        )
    }
}

@Composable
private fun FingerprintBlock(
    title: String,
    fingerprint: String?
) {
    val palette = LocalBitchatPalette.current
    val clipboardManager = LocalClipboardManager.current
    var showMenu by remember(fingerprint) { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(PaperSpacing.Card),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        MonoLabel(text = title, style = PaperType.monoSection)
        if (fingerprint != null) {
            Box {
                Text(
                    text = formatFingerprint(fingerprint),
                    style = PaperType.monoValue.copy(
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        letterSpacing = 0.04.em
                    ),
                    color = palette.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.sunken, PaperShapes.Well)
                        .combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = {},
                            onLongClick = { showMenu = true }
                        )
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = palette.card,
                    shape = PaperShapes.CardSmall
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.fingerprint_copy),
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.ink
                            )
                        },
                        onClick = {
                            clipboardManager.setText(AnnotatedString(fingerprint))
                            showMenu = false
                        }
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.sunken, PaperShapes.Well)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = null,
                    tint = palette.inkMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.fingerprint_pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )
            }
        }
    }
}

private fun formatFingerprint(fingerprint: String): String {
    val upper = fingerprint.uppercase()
    val sb = StringBuilder()
    upper.forEachIndexed { index, c ->
        if (index > 0 && index % 4 == 0) {
            if (index % 16 == 0) sb.append('\n') else sb.append(' ')
        }
        sb.append(c)
    }
    return sb.toString()
}
