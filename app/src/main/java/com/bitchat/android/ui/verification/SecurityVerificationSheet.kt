package com.bitchat.android.ui.verification

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.core.ui.ConfirmationDialog
import androidx.compose.animation.core.tween
import com.bitchat.android.core.ui.component.paper.onHold
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.people.conversationSecurityLabel
import com.bitchat.android.ui.people.isFailedSession
import com.bitchat.android.ui.people.resolveConversationSessionState
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.animatePaperColorAsState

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
    modifier: Modifier = Modifier,
    peerIDOverride: String? = null
) {
    if (!isPresented) return

    val selectedPeer by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val peerID = peerIDOverride ?: selectedPeer
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val peerSessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()

    val palette = LocalPaperPalette.current
    val peerHexRegex = remember { Regex("^[0-9a-fA-F]{16}$") }

    Column(modifier = modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onDismiss,
            title = { BitchatSheetTitle(text = stringResource(R.string.security_verification_title)) }
        )

        if (peerID == null) {
            PaperEmptyState(
                icon = PaperIcons.Fingerprint,
                title = stringResource(R.string.fingerprint_no_peer),
                modifier = Modifier.padding(top = 24.dp),
            )
        } else {
            val selectedPeerID = peerID!!
            var removing by remember { mutableStateOf<String?>(null) }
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

                removing?.let { fp ->
                    RemoveVerificationDialog(
                        name = displayName,
                        onConfirm = { viewModel.unverifyFingerprintValue(fp) },
                        onDismiss = { removing = null }
                    )
                }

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
                    onUnverify = { removing = it }
                )
            }
        }
    }
}

@Composable
private fun buildStatusInfo(
    isVerified: Boolean,
    sessionState: String?,
    palette: PaperPalette
): SecurityStatusInfo {
    val text = stringResource(conversationSecurityLabel(isVerified, sessionState))
    val hasFailed = isFailedSession(sessionState)
    val icon = when {
        hasFailed -> PaperIcons.TriangleAlert
        isVerified -> PaperIcons.BadgeCheck
        sessionState == "handshaking" -> PaperIcons.RefreshCw
        sessionState == "established" -> PaperIcons.Lock
        else -> PaperIcons.LockOpen
    }
    // Colour is information: green when the channel is secure, warm red when it broke, and
    // plain ink for the in-between states.
    val tint = when {
        hasFailed -> palette.accentRed
        isVerified -> palette.accentGreen
        sessionState == "established" -> palette.accentGreen
        sessionState == "handshaking" -> palette.inkMuted
        else -> palette.inkFaint
    }
    val emphasized = isVerified || sessionState == "established" || hasFailed
    return SecurityStatusInfo(text, icon, tint, emphasized)
}

@Composable
private fun SecurityStatusCard(
    displayName: String,
    statusInfo: SecurityStatusInfo
) {
    val palette = LocalPaperPalette.current
    val iconTint by animatePaperColorAsState(
        statusInfo.tint, tween(BitchatMotion.STANDARD_MS), "securityStatusIcon"
    )
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = PaperSpacing.Card, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            PaperRowIcon(icon = statusInfo.icon, tint = iconTint)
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
                PaperSwap(statusInfo, contentKey = { it.text }) { shown ->
                    MonoLabel(
                        text = shown.text,
                        color = if (shown.emphasized) shown.tint else palette.inkFaint
                    )
                }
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
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PaperReveal(canStartHandshake) {
            PaperButton(
                text = stringResource(R.string.fingerprint_start_handshake),
                onClick = { if (canStartHandshake) onStartHandshake() },
                style = PaperButtonStyle.Primary,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            )
        }

        // The buttons do nothing any more once their side is on its way out.
        PaperSwap(isVerified) { shown ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (shown) {
                    VerificationStatusRow(
                        icon = PaperIcons.BadgeCheck,
                        tint = palette.accentGreen,
                        text = stringResource(R.string.fingerprint_verified_label),
                        textTint = palette.accentGreen,
                    )
                    VerificationExplanation(stringResource(R.string.fingerprint_verified_message))
                    PaperButton(
                        text = stringResource(R.string.verify_remove),
                        onClick = { if (isVerified) fingerprint?.let(onUnverify) },
                        style = PaperButtonStyle.Destructive,
                        modifier = Modifier.fillMaxWidth().padding(top = VerificationButtonGap)
                    )
                } else {
                    VerificationStatusRow(
                        icon = PaperIcons.ShieldAlert,
                        tint = palette.inkMuted,
                        text = stringResource(R.string.fingerprint_not_verified_label),
                        textTint = palette.ink,
                    )
                    VerificationExplanation(
                        stringResource(R.string.fingerprint_not_verified_message_fmt, displayName)
                    )
                    PaperReveal(fingerprint) { theirs ->
                        PaperButton(
                            text = stringResource(R.string.fingerprint_mark_verified),
                            onClick = { if (!isVerified && fingerprint != null) onVerify(theirs) },
                            style = PaperButtonStyle.Primary,
                            leadingIcon = PaperIcons.BadgeCheck,
                            modifier = Modifier.fillMaxWidth().padding(top = VerificationButtonGap)
                        )
                    }
                }
            }
        }
    }
}

private val VerificationButtonGap = 28.dp

@Composable
private fun VerificationExplanation(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalPaperPalette.current.inkMuted,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 12.dp),
        textAlign = TextAlign.Center
    )
}

/** Asks first: getting the verification back takes comparing or scanning the codes again. */
@Composable
internal fun RemoveVerificationDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmationDialog(
        title = stringResource(R.string.verify_remove_title),
        text = stringResource(R.string.verify_remove_text, name),
        confirm = R.string.verify_remove,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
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
    val palette = LocalPaperPalette.current
    val clipboardManager = LocalClipboardManager.current
    var showMenu by remember(fingerprint) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(PaperSpacing.Card),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        MonoLabel(text = title, style = PaperType.monoSection)
        PaperSwap(fingerprint) { shown ->
            if (shown != null) {
                Box {
                    Text(
                        text = formatFingerprint(shown),
                        style = PaperType.monoValue.copy(
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            letterSpacing = 0.04.em,
                            // A line of digits only would otherwise read right to left in RTL.
                            textDirection = TextDirection.Ltr
                        ),
                        color = palette.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.sunken, PaperShapes.Well)
                            .onHold { showMenu = true }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                    )
                    PaperDropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        actions = listOf(
                            PaperMenuAction(
                                title = stringResource(R.string.fingerprint_copy),
                                icon = PaperIcons.Copy,
                                onClick = { clipboardManager.setText(AnnotatedString(shown)) }
                            )
                        )
                    )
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
                        imageVector = PaperIcons.RefreshCw,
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
