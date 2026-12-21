package com.bitchat.android.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.SheetCardDivider
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.util.DistributionInfoProvider.DistributionInfo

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
        if (info == null) {
            DebugCaption("Inspecting installed package…", Modifier.padding(SheetRowHorizontal))
            return@DebugCard
        }
        DebugValueRow("Version", "${info.versionName} (${info.versionCode})")
        SheetCardDivider(startInset = SheetRowHorizontal)
        DebugValueRow("Source", info.installSource)
        info.installerPackage?.let { DebugValueRow("Installer", it) }
        DebugValueRow("Format", info.packageFormat)
        DebugValueRow("Architecture", info.architecture)
        DebugValueRow("Shares", info.sharingSource)
        SheetCardDivider(startInset = SheetRowHorizontal)
        DebugValueRow("Signing", info.signingChannel)
    }

    if (info == null) return

    val fingerprint = info.certificateSha256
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
        Column(Modifier.padding(SheetRowHorizontal), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Groups of 8 keep a fingerprint comparable by eye.
            DebugCaption(
                text = fingerprint?.chunked(8)?.joinToString(" ") ?: "Unavailable",
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
