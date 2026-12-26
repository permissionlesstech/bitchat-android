package com.bitchat.android.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.features.apk.DistributionInfoProvider.DistributionInfo
import com.bitchat.android.ui.theme.LocalPaperPalette

/** This build and its spam filter. */
internal fun LazyListScope.debugAppTab(info: DistributionInfo?) {
    item(key = "install_info") { InstallInfoSection(info) }
    item(key = "spam_filter") { SpamFilterDebugSection() }
    item(key = "spam_limits") { SpamLimitsDebugSection() }
}

@Composable
private fun InstallInfoSection(info: DistributionInfo?) {
    DebugSectionHeader(stringResource(R.string.debug_install_info))
    DebugCard {
        PaperSwap(info) { shown ->
            if (shown == null) {
                DebugCaption("Inspecting installed package…", Modifier.padding(PaperSpacing.Card))
            } else {
                InstallInfoRows(shown)
            }
        }
    }
    PaperReveal(info?.let { Certificate(it.certificateSha256) }) { CertificateSection(it.sha256) }
}

@Composable
private fun InstallInfoRows(info: DistributionInfo) = Column {
    DebugValueRow("Version", "${info.versionName} (${info.versionCode})")
    PaperDivider(startInset = PaperSpacing.Card)
    DebugValueRow("Source", info.installSource)
    info.installerPackage?.let { DebugValueRow("Installer", it) }
    DebugValueRow("Format", info.packageFormat)
    DebugValueRow("Architecture", info.architecture)
    DebugValueRow("Shares", info.sharingSource)
    PaperDivider(startInset = PaperSpacing.Card)
    DebugValueRow("Signing", info.signingChannel)
}

/** Known to be missing when [sha256] is null. */
private class Certificate(val sha256: String?)

@Composable
private fun CertificateSection(fingerprint: String?) = Column {
    val context = LocalContext.current
    DebugSectionHeader(
        label = "Certificate SHA-256",
        actionLabel = if (fingerprint == null) null else "Copy",
        onAction = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                ClipData.newPlainText("BitChat signing certificate SHA-256", fingerprint)
            )
            Toast.makeText(context, "Certificate fingerprint copied", Toast.LENGTH_SHORT).show()
        }
    )
    DebugCard {
        Column(Modifier.padding(PaperSpacing.Card), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Groups of 8 keep a fingerprint comparable by eye.
            DebugMono(
                text = fingerprint?.chunked(8)?.joinToString(" ") ?: "Unavailable",
                color = LocalPaperPalette.current.ink
            )
        }
    }
}
