package com.bitchat.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Fingerprint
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatAvatar
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.core.ui.component.polished.EmptyState
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.SectionGap
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer

private data class SecurityStatusInfo(
    val text: String,
    val icon: ImageVector,
    val tint: Color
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

    val peerHexRegex = remember { Regex("^[0-9a-fA-F]{16}$") }

    BitchatBottomSheet(
        modifier = modifier,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                title = {
                    BitchatSheetTitle(text = stringResource(R.string.security_verification_title))
                },
                onClose = onDismiss
            )

            val selectedPeerID = peerID
            if (selectedPeerID == null) {
                EmptyState(
                    icon = Icons.Outlined.Fingerprint,
                    title = stringResource(R.string.fingerprint_no_peer),
                    modifier = Modifier.padding(top = 24.dp)
                )
                return@Column
            }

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
                sessionState = sessionState
            )
            val canStartHandshake = fingerprint == null && selectedPeerID.matches(peerHexRegex)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp, bottom = 24.dp)
            ) {
                PeerSecurityHeader(
                    displayName = displayName,
                    avatarColor = colorForPeer(
                        sheetPeerIdentity(selectedPeerID),
                        LocalBitchatPalette.current
                    ),
                    isVerified = isVerified,
                    statusInfo = statusInfo
                )

                SectionGap()

                FingerprintSection(
                    title = stringResource(R.string.fingerprint_their),
                    fingerprint = fingerprint
                )

                SectionGap()

                FingerprintSection(
                    title = stringResource(R.string.fingerprint_yours),
                    fingerprint = viewModel.getMyFingerprint()
                )

                SectionGap()

                VerificationStateSection(isVerified = isVerified, displayName = displayName)

                SecurityVerificationActions(
                    isVerified = isVerified,
                    fingerprint = fingerprint,
                    canStartHandshake = canStartHandshake,
                    onStartHandshake = { viewModel.initiateMeshHandshake(selectedPeerID) },
                    onVerify = { fp -> viewModel.verifyFingerprintValue(fp) },
                    onUnverify = { fp -> viewModel.unverifyFingerprintValue(fp) }
                )
            }
        }
    }
}

/** Avatar seed for the open conversation; matches how chat colours mesh and Nostr peers. */
private fun sheetPeerIdentity(peerID: String): PeerIdentity =
    if (peerID.startsWith("nostr:", ignoreCase = true) || peerID.startsWith("nostr_", ignoreCase = true)) {
        PeerIdentity.nostr(peerID)
    } else {
        PeerIdentity.mesh(peerID)
    }

@Composable
private fun buildStatusInfo(
    isVerified: Boolean,
    sessionState: String?
): SecurityStatusInfo {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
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
    val tint = when {
        isVerified -> colors.primary
        sessionState == "failed" -> colors.error
        sessionState == "handshaking" -> palette.accentOrange
        sessionState == "established" -> colors.primary
        else -> colors.onSurfaceVariant
    }
    return SecurityStatusInfo(text, icon, tint)
}

/** Who this is, with a check badge on the avatar once verified and the session state below. */
@Composable
private fun PeerSecurityHeader(
    displayName: String,
    avatarColor: Color,
    isVerified: Boolean,
    statusInfo: SecurityStatusInfo
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            BitchatAvatar(name = displayName, color = avatarColor, size = 80.dp)
            if (isVerified) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 2.dp, y = 2.dp)
                        .size(28.dp)
                        // Ring in the sheet colour cuts the badge out of the avatar.
                        .border(3.dp, palette.groupedBackground, CircleShape)
                        .padding(3.dp)
                        .background(colors.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = displayName,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        StatusPill(
            text = statusInfo.text,
            color = statusInfo.tint,
            leading = {
                Icon(
                    imageVector = statusInfo.icon,
                    contentDescription = null,
                    tint = statusInfo.tint,
                    modifier = Modifier.size(12.dp)
                )
            }
        )
    }
}

/** Verified / not-verified explanation as a single grouped row. */
@Composable
private fun VerificationStateSection(isVerified: Boolean, displayName: String) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    GroupedSection {
        if (isVerified) {
            GroupedRow(
                title = stringResource(R.string.fingerprint_verified_label),
                subtitle = stringResource(R.string.fingerprint_verified_message),
                titleColor = colors.primary,
                leading = { IconTile(icon = Icons.Filled.Verified, color = colors.primary, iconTint = colors.onPrimary) }
            )
        } else {
            GroupedRow(
                title = stringResource(R.string.fingerprint_not_verified_label),
                subtitle = stringResource(R.string.fingerprint_not_verified_message_fmt, displayName),
                titleColor = palette.accentOrange,
                leading = { IconTile(icon = Icons.Filled.Warning, color = palette.accentOrange) }
            )
        }
    }
}

@Composable
private fun SecurityVerificationActions(
    isVerified: Boolean,
    fingerprint: String?,
    canStartHandshake: Boolean,
    onStartHandshake: () -> Unit,
    onVerify: (String) -> Unit,
    onUnverify: (String) -> Unit
) {
    val buttonModifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp)
    Column(
        modifier = Modifier.padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (canStartHandshake) {
            BitchatPrimaryButton(
                text = stringResource(R.string.fingerprint_start_handshake),
                onClick = onStartHandshake,
                modifier = buttonModifier
            )
        }
        if (isVerified) {
            BitchatTonalButton(
                text = stringResource(R.string.verify_remove),
                onClick = { fingerprint?.let(onUnverify) },
                contentColor = MaterialTheme.colorScheme.error,
                modifier = buttonModifier
            )
        } else if (fingerprint != null) {
            BitchatPrimaryButton(
                text = stringResource(R.string.fingerprint_mark_verified),
                onClick = { onVerify(fingerprint) },
                icon = Icons.Filled.Verified,
                modifier = buttonModifier
            )
        }
    }
}

/**
 * A fingerprint as a grid of four-character groups, four groups per line, in mono so columns
 * line up for comparing by eye. Long-press (or the copy button) copies the raw value.
 */
@Composable
private fun FingerprintSection(
    title: String,
    fingerprint: String?
) {
    val clipboardManager = LocalClipboardManager.current
    var showMenu by remember(fingerprint) { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val copyLabel = stringResource(R.string.fingerprint_copy)
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    // Four groups per line normally; two once large text would no longer fit across the card.
    val groupsPerLine = if (LocalDensity.current.fontScale > 1.3f) 2 else 4

    GroupedSection(
        title = title,
        titleTrailing = if (fingerprint != null) {
            {
                CircleIconButton(
                    icon = Icons.Outlined.ContentCopy,
                    contentDescription = copyLabel,
                    onClick = { clipboardManager.setText(AnnotatedString(fingerprint)) },
                    size = 28.dp,
                    iconSize = 14.dp,
                    contentColor = colors.onSurfaceVariant
                )
            }
        } else {
            null
        }
    ) {
        if (fingerprint != null) {
            Box {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = {},
                            onLongClick = { showMenu = true },
                            onLongClickLabel = copyLabel
                        )
                        .semantics { contentDescription = fingerprint.chunked(4).joinToString(" ") }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    fingerprintLines(fingerprint, groupsPerLine).forEach { line ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            line.forEach { group ->
                                Text(
                                    text = group,
                                    fontFamily = BitchatMonoFontFamily,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 1.sp,
                                    color = colors.onSurface
                                )
                            }
                            // Keep a short last line aligned to the grid columns.
                            repeat(groupsPerLine - line.size) {
                                Text(
                                    text = " ".repeat(FINGERPRINT_GROUP_SIZE),
                                    fontFamily = BitchatMonoFontFamily,
                                    fontSize = 15.sp,
                                    letterSpacing = 1.sp
                                )
                            }
                        }
                    }
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = colors.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium
                ) {
                    DropdownMenuItem(
                        text = { Text(text = copyLabel, style = MaterialTheme.typography.bodyLarge) },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        onClick = {
                            clipboardManager.setText(AnnotatedString(fingerprint))
                            showMenu = false
                        }
                    )
                }
            }
        } else {
            GroupedRow(
                title = stringResource(R.string.fingerprint_pending),
                titleColor = palette.accentOrange,
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = null,
                        tint = palette.accentOrange,
                        modifier = Modifier.size(20.dp)
                    )
                }
            )
        }
    }
}

/** Uppercase four-character groups, [groupsPerLine] per line. */
private fun fingerprintLines(fingerprint: String, groupsPerLine: Int): List<List<String>> =
    fingerprint.uppercase()
        .chunked(FINGERPRINT_GROUP_SIZE)
        .chunked(groupsPerLine)

private const val FINGERPRINT_GROUP_SIZE = 4
