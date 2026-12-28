package com.bitchat.android.ui.games

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.ScriptTrustAssessment
import com.bitchat.android.games.ScriptTrustTier
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Mandatory pre-install security gate for third-party Nostr scripts (both relay-discovered and
 * BLE-beamed offline).
 *
 * - [ScriptTrustTier.UNKNOWN]: displays a high-friction warning about unverified Nostr scripts,
 *   author npub, exact pinned SHA-256 hash, declared capabilities, inspectable source code, and
 *   an explicit risk-acknowledgment checkbox before Install is enabled.
 * - [ScriptTrustTier.REPUTABLE]: shows the verified trust reasons, permissions, and pinned hash.
 * - [ScriptTrustTier.BLOCKED_OR_REVOKED]: refuses installation cleanly.
 */
@Composable
fun GameSecurityInstallDialog(
    pkg: GamePackage,
    trust: ScriptTrustAssessment,
    isUpdate: Boolean = false,
    onConfirmInstall: (acknowledgedRisks: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPaperPalette.current
    var acknowledgedRisks by remember(pkg.manifest.sha256Hex) { mutableStateOf(false) }
    var showSource by remember(pkg.manifest.sha256Hex) { mutableStateOf(false) }
    val authorNpub = remember(pkg.manifest.authorPubkeyHex) {
        runCatching {
            Bech32.encode("npub", pkg.manifest.authorPubkeyHex.hexToByteArray())
        }.getOrElse { pkg.manifest.authorPubkeyHex }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(18.dp),
            color = palette.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val (icon, tint, heading) = when (trust.tier) {
                        ScriptTrustTier.BUILT_IN -> Triple(PaperIcons.BadgeCheck, palette.accentGreen, "Built-in Game")
                        ScriptTrustTier.REPUTABLE -> Triple(PaperIcons.ShieldCheck, palette.accentGreen, if (isUpdate) "Reputable Update" else "Reputable Nostr Script")
                        ScriptTrustTier.UNKNOWN -> Triple(PaperIcons.TriangleAlert, palette.accentOrange, if (isUpdate) "Unverified Script Update" else "Unverified Nostr Script")
                        ScriptTrustTier.BLOCKED_OR_REVOKED -> Triple(PaperIcons.Ban, palette.accentRed, "Blocked Script")
                    }
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                    Column {
                        Text(
                            text = heading,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink
                        )
                        MonoLabel(
                            text = "${pkg.manifest.name} · v${pkg.manifest.version} · ${pkg.manifest.primaryBadge}",
                            color = tint
                        )
                    }
                }

                // Mandatory high-friction risk notice for non-reputable / unknown scripts
                if (trust.requiresHighFrictionWarning) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.accentOrange.copy(alpha = 0.14f))
                            .border(1.dp, palette.accentOrange.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Security reminder: author is not reputable",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accentOrange
                            )
                            Text(
                                text = "This Nostr script comes from an unknown author. Although BitChat isolates scripts from your messages, keys, files, and internet, untrusted scripts can still contain logic bugs, freeze a match, or display misleading UI text. Only install scripts from authors you trust or have reviewed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.ink
                            )
                        }
                    }
                } else if (trust.isBlocked) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.accentRed.copy(alpha = 0.14f))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = trust.reasons.joinToString(". ") { it.summary },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accentRed
                        )
                    }
                } else {
                    Text(
                        text = trust.reasons.joinToString(" · ") { it.summary },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentGreen
                    )
                }

                PaperDivider()

                // Cryptographic identity & content-hash pin details
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MonoLabel(text = "AUTHOR NPUB", color = palette.inkFaint)
                    Text(
                        text = authorNpub,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatFontFamily),
                        color = palette.inkMuted
                    )
                    Spacer(Modifier.height(4.dp))
                    MonoLabel(text = "PINNED SHA-256 (NO SILENT AUTO-UPDATES)", color = palette.inkFaint)
                    Text(
                        text = pkg.manifest.sha256Hex,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatFontFamily),
                        color = palette.inkMuted
                    )
                }

                // Declared sandbox permissions
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MonoLabel(text = "DECLARED SANDBOX PERMISSIONS", color = palette.inkFaint)
                    if (pkg.manifest.capabilities.isEmpty()) {
                        Text(
                            text = "Offline single-device only (zero Bluetooth mesh permissions).",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    } else {
                        pkg.manifest.capabilities.forEach { cap ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.sunken)
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = cap.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = cap.riskNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                        }
                    }
                }

                // Auditable plaintext JS source preview toggle
                Text(
                    text = if (showSource) "Hide script source" else "Inspect plaintext JS source (${pkg.scriptSource.length} chars)",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.link,
                    modifier = Modifier.clickable { showSource = !showSource }
                )
                if (showSource) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.sunken)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            text = pkg.scriptSource,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatFontFamily),
                            color = palette.ink
                        )
                    }
                }

                if (trust.requiresHighFrictionWarning) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { acknowledgedRisks = !acknowledgedRisks },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = acknowledgedRisks,
                            onCheckedChange = { acknowledgedRisks = it }
                        )
                        Text(
                            text = "I understand this Nostr script is from an unverified author and accept the risks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.ink
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    PaperButton(
                        text = "Cancel",
                        style = PaperButtonStyle.Tonal,
                        compact = true,
                        onClick = onDismiss
                    )
                    if (!trust.isBlocked) {
                        PaperButton(
                            text = if (isUpdate) "Approve Update" else "Install",
                            style = if (trust.requiresHighFrictionWarning) PaperButtonStyle.Destructive else PaperButtonStyle.Primary,
                            enabled = !trust.requiresHighFrictionWarning || acknowledgedRisks,
                            compact = true,
                            onClick = { onConfirmInstall(acknowledgedRisks) }
                        )
                    }
                }
            }
        }
    }
}
