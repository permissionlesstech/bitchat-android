package com.bitchat.android.ui.games

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.ScriptTrustAssessment
import com.bitchat.android.games.ScriptTrustTier
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Mandatory pre-install security gate for third-party Nostr scripts (relay-discovered or
 * BLE-beamed offline), built on [PaperAlertDialog].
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

    val title = when {
        trust.isBlocked -> "Blocked script"
        isUpdate -> "Update ${pkg.manifest.name}"
        else -> "Install ${pkg.manifest.name}"
    }

    val confirmAction = if (trust.isBlocked) {
        PaperDialogAction(
            text = "Close",
            style = PaperButtonStyle.Primary,
            onClick = onDismiss
        )
    } else {
        PaperDialogAction(
            text = if (isUpdate) "Update" else "Install",
            style = if (trust.requiresHighFrictionWarning) PaperButtonStyle.Destructive else PaperButtonStyle.Primary,
            enabled = !trust.requiresHighFrictionWarning || acknowledgedRisks,
            onClick = { onConfirmInstall(acknowledgedRisks) }
        )
    }

    val dismissAction = if (trust.isBlocked) null else {
        PaperDialogAction(
            text = "Cancel",
            style = PaperButtonStyle.Text,
            onClick = onDismiss
        )
    }

    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirm = confirmAction,
        dismiss = dismissAction,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when {
                    trust.requiresHighFrictionWarning -> {
                        PaperCallout(
                            title = "Unverified author",
                            body = "This script is not from a reputable author. It has no access to your keys, messages, or internet, but could still mislead or freeze a match.",
                            icon = PaperIcons.TriangleAlert,
                            iconTint = palette.accentOrange
                        )
                    }
                    trust.isBlocked -> {
                        PaperCallout(
                            body = trust.reasons.joinToString(". ") { it.summary },
                            icon = PaperIcons.Ban,
                            iconTint = palette.accentRed
                        )
                    }
                    else -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = PaperIcons.ShieldCheck,
                                contentDescription = null,
                                tint = palette.accentGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = trust.reasons.firstOrNull()?.summary ?: "Reputable author",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.accentGreen
                            )
                        }
                    }
                }

                // Compact pinned metadata well
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PaperShapes.Well)
                        .background(palette.sunken)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetadataLine(
                        label = "Type",
                        value = "${if (pkg.manifest.isMpm) "MPM · Bluetooth" else "Offline"} · v${pkg.manifest.version}"
                    )
                    MetadataLine(
                        label = "Author",
                        value = abbreviateKey(authorNpub),
                        monospace = true
                    )
                    MetadataLine(
                        label = "SHA-256",
                        value = pkg.manifest.sha256Hex.take(16),
                        monospace = true
                    )
                    MetadataLine(
                        label = "Permissions",
                        value = if (pkg.manifest.capabilities.isEmpty()) {
                            "Offline only"
                        } else {
                            pkg.manifest.capabilities.joinToString(", ") { it.label }
                        }
                    )
                }

                Text(
                    text = if (showSource) "Hide source" else "Inspect source (${pkg.scriptSource.length} chars)",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.link,
                    modifier = Modifier
                        .clickable(role = Role.Button) { showSource = !showSource }
                        .padding(vertical = 4.dp)
                )

                PaperReveal(showSource) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .clip(PaperShapes.Well)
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
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(PaperShapes.Well)
                            .background(palette.sunken)
                    ) {
                        PaperToggleRow(
                            title = "I accept the risks",
                            checked = acknowledgedRisks,
                            onCheckedChange = { acknowledgedRisks = it }
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun MetadataLine(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    val palette = LocalPaperPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MonoLabel(text = label, color = palette.inkFaint)
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatFontFamily)
            } else {
                MaterialTheme.typography.bodySmall
            },
            color = palette.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun abbreviateKey(value: String): String =
    if (value.length > 24) "${value.take(12)}…${value.takeLast(8)}" else value
