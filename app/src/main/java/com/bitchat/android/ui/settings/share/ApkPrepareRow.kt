package com.bitchat.android.ui.settings.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.features.apk.ShareableApkVariant
import com.bitchat.android.features.apk.UniversalApkManager
import com.bitchat.android.features.apk.downloadPhaseLabel
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The row that gets an APK ready to share: what there is to share, how far along it is, and one
 * control for it. The row itself does the next obvious thing when tapped.
 */
@Composable
internal fun ApkPrepareRow(
    apkStatus: ApkPreparationStatus,
    releaseStatus: ApkReleaseStatus,
    availableUpdate: ApkReleaseStatus.Known?,
    isShareable: Boolean,
    downloadProgress: Int,
    onEvent: (ApkUiEvent) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            // Enabled by the same mapping that decides what the tap does, so the row can
            // never look tappable and do nothing.
            .clickable(
                enabled = prepareRowTapAction(
                    apkStatus,
                    releaseStatus
                ) != null,
                role = Role.Button
            ) { onEvent(ApkUiEvent.PrepareRowClicked) }
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperRowIcon(
            icon = if (isShareable) {
                PaperIcons.Share
            } else {
                PaperIcons.CloudDownload
            }
        )

        Column(modifier = Modifier.weight(1f)) {
            ApkPrepareRowTitle(isShareable, availableUpdate, onEvent)
            PrepareApkStatusText(status = apkStatus, progressPercent = downloadProgress)

            // Progress lives in the column, not the trailing slot, which leaves that slot
            // free for a single control.
            ApkDownloadProgressBar(
                status = apkStatus,
                progressPercent = downloadProgress
            )
        }

        // One control, one width, in every state. The progress readout lives in the
        // column above, so nothing else competes for this slot.
        PrepareApkControl(status = apkStatus, onEvent = onEvent)
    }
}

/** Whether there is something to share yet, with a mark when it is not the latest version. */
@Composable
private fun ApkPrepareRowTitle(
    isShareable: Boolean,
    availableUpdate: ApkReleaseStatus.Known?,
    onEvent: (ApkUiEvent) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        PaperSwap(
            state = isShareable,
            modifier = Modifier.weight(1f, fill = false)
        ) { isReady ->
            Text(
                text = stringResource(
                    if (isReady) R.string.prepare_apk_ready_title else R.string.prepare_apk_title
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = LocalPaperPalette.current.ink
            )
        }
        PaperReveal(
            value = availableUpdate,
            // Its touch target is taller than a line of the title and must not stretch it.
            modifier = Modifier.height(0.dp).wrapContentHeight(unbounded = true),
            style = PaperRevealStyle.Inline
        ) { update ->
            ApkUpdateWarning(
                version = update.version,
                onClick = { onEvent(ApkUiEvent.DownloadUniversalClicked) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApkUpdateWarning(version: String, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults
            .rememberTooltipPositionProvider(),
        tooltip = {
            PlainTooltip {
                Text(
                    stringResource(
                        R.string.prepare_apk_update_available,
                        version
                    )
                )
            }
        },
        state = rememberTooltipState()
    ) {
        Box(
            modifier = Modifier
                .padding(start = 2.dp)
                .size(32.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.TriangleAlert,
                contentDescription = stringResource(
                    R.string.prepare_apk_update_warning
                ),
                tint = LocalPaperPalette.current.accentOrange,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** Where preparing the APK stands, under the title of its row. */
@Composable
private fun PrepareApkStatusText(status: ApkPreparationStatus, progressPercent: Int) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    PaperSwap(
        state = status to progressPercent,
        modifier = Modifier.padding(top = 2.dp),
        // Another percentage is the same line with other digits.
        contentKey = { (shown, _) -> if (shown is ApkPreparationStatus.Downloading) shown.phase else shown }
    ) { (shown, percent) ->
        Text(
            text = when (shown) {
                is ApkPreparationStatus.Loading -> stringResource(R.string.checking)
                is ApkPreparationStatus.NotDownloaded ->
                    stringResource(R.string.prepare_apk_status_not_downloaded)
                is ApkPreparationStatus.Ready -> {
                    val source = when {
                        shown.source == UniversalApkManager.ApkSource.DOWNLOADED ->
                            stringResource(R.string.prepare_apk_source_downloaded)
                        shown.variant == ShareableApkVariant.ARM64 ->
                            stringResource(R.string.prepare_apk_source_installed_arm64)
                        else ->
                            stringResource(R.string.prepare_apk_source_installed)
                    }
                    stringResource(R.string.prepare_apk_ready_detail, shown.version, shown.sizeMB, source)
                }
                is ApkPreparationStatus.Downloading ->
                    // Only the transfer has a percentage worth showing; the other
                    // phases are named instead of pretending to be at 0%.
                    if (shown.phase.hasMeasurableProgress) {
                        stringResource(R.string.prepare_apk_status_downloading, percent)
                    } else {
                        stringResource(downloadPhaseLabel(shown.phase))
                    }
                is ApkPreparationStatus.Resumable ->
                    stringResource(
                        R.string.prepare_apk_status_resumable,
                        context.resolveApkFailureMessage(shown.failure),
                        shown.progressPercent
                    )
                is ApkPreparationStatus.Error -> context.resolveApkFailureMessage(shown.failure)
            },
            style = MaterialTheme.typography.bodySmall,
            color = when (shown) {
                is ApkPreparationStatus.Error -> palette.accentRed
                is ApkPreparationStatus.Resumable -> palette.ink
                else -> palette.inkMuted
            }
        )
    }
}
