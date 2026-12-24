package com.bitchat.android.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.hotspot.HotspotActivity
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.util.ShareableApkVariant
import com.bitchat.android.util.UniversalApkManager
import com.bitchat.android.util.downloadPhaseLabel

/** Preparing the APK for offline sharing, and the two ways to hand it over. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareAppGroup() {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    val apkViewModel: ApkDownloadViewModel = viewModel()
    val apkUiState by apkViewModel.state.collectAsStateWithLifecycle()
    val apkStatus = apkUiState.apkStatus
    val releaseStatus = apkUiState.releaseStatus
    val downloadProgress = apkUiState.downloadProgress
    val shareableApk = when (apkStatus) {
        is ApkPreparationStatus.Ready -> apkStatus
        is ApkPreparationStatus.Downloading ->
            apkStatus.shareableFallback
        else -> null
    }
    val availableUpdate = (releaseStatus as? ApkReleaseStatus.Known)
        ?.takeIf { it.isNewerThanSharedApk }

    // Handle one-shot effects (navigation, toasts, share intents)
    LaunchedEffect(Unit) {
        apkViewModel.onEvent(ApkUiEvent.CheckStatus)
        apkViewModel.effect.collect { effect ->
            when (effect) {
                is ApkUiEffect.NavigateToHotspot -> {
                    val intent = Intent(context, HotspotActivity::class.java)
                    intent.putExtra(HotspotActivity.EXTRA_APK_PATH, effect.apkPath)
                    context.startActivity(intent)
                }
                is ApkUiEffect.ShareApk -> {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.android.package-archive"
                        putExtra(Intent.EXTRA_STREAM, effect.apkUri)
                        clipData = android.content.ClipData.newRawUri("", effect.apkUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(intent, effect.chooserTitle).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(chooser)
                }
                is ApkUiEffect.ShowToast -> {
                    Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.share_bitchat_title)
    ) {
        // Prepare App for Sharing Row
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
                ) {
                    apkViewModel.onEvent(ApkUiEvent.PrepareRowClicked)
                }
                .padding(start = PaperSpacing.Card, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            PaperRowIcon(
                icon = if (shareableApk != null) {
                    PaperIcons.Share
                } else {
                    PaperIcons.CloudDownload
                }
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (shareableApk != null) {
                            stringResource(R.string.prepare_apk_ready_title)
                        } else {
                            stringResource(R.string.prepare_apk_title)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.ink,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (availableUpdate != null) {
                        TooltipBox(
                            positionProvider = TooltipDefaults
                                .rememberTooltipPositionProvider(),
                            tooltip = {
                                PlainTooltip {
                                    Text(
                                        stringResource(
                                            R.string.prepare_apk_update_available,
                                            availableUpdate.version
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
                                    .clickable(role = Role.Button) {
                                        apkViewModel.onEvent(
                                            ApkUiEvent.DownloadUniversalClicked
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = PaperIcons.TriangleAlert,
                                    contentDescription = stringResource(
                                        R.string.prepare_apk_update_warning
                                    ),
                                    tint = palette.accentOrange,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                Text(
                    text = when (val status = apkStatus) {
                        is ApkPreparationStatus.Loading -> stringResource(R.string.checking)
                        is ApkPreparationStatus.NotDownloaded ->
                            stringResource(
                                R.string.prepare_apk_status_not_downloaded
                            )
                        is ApkPreparationStatus.Ready -> {
                            val source = when {
                                status.source == UniversalApkManager.ApkSource.DOWNLOADED ->
                                    stringResource(R.string.prepare_apk_source_downloaded)
                                status.variant == ShareableApkVariant.ARM64 ->
                                    stringResource(R.string.prepare_apk_source_installed_arm64)
                                else ->
                                    stringResource(R.string.prepare_apk_source_installed)
                            }
                            stringResource(
                                R.string.prepare_apk_ready_detail,
                                status.version,
                                status.sizeMB,
                                source
                            )
                        }
                        is ApkPreparationStatus.Downloading ->
                            // Only the transfer has a percentage worth showing; the other
                            // phases are named instead of pretending to be at 0%.
                            if (status.phase.hasMeasurableProgress) {
                                stringResource(R.string.prepare_apk_status_downloading, downloadProgress)
                            } else {
                                stringResource(downloadPhaseLabel(status.phase))
                            }
                        is ApkPreparationStatus.Resumable ->
                            stringResource(
                                R.string.prepare_apk_status_resumable,
                                context.resolveApkFailureMessage(
                                    status.failure
                                ),
                                status.progressPercent
                            )
                        is ApkPreparationStatus.Error ->
                            context.resolveApkFailureMessage(
                                status.failure
                            )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when (apkStatus) {
                        is ApkPreparationStatus.Error -> palette.accentRed
                        is ApkPreparationStatus.Resumable -> palette.ink
                        else -> palette.inkMuted
                    }
                )

                // Progress lives in the column, not the trailing slot, which leaves that slot
                // free for a single control.
                ApkDownloadProgressBar(
                    status = apkStatus,
                    progressPercent = downloadProgress
                )
            }

            // One control, one width, in every state. The progress readout lives in the
            // column above, so nothing else competes for this slot.
            when (apkStatus) {
                is ApkPreparationStatus.Downloading ->
                    ApkPrepareRowIconButton(
                        icon = PaperIcons.Close,
                        description = stringResource(
                            R.string.prepare_apk_stop
                        ),
                        onClick = {
                            apkViewModel.onEvent(
                                ApkUiEvent.CancelDownload
                            )
                        }
                    )
                is ApkPreparationStatus.Ready -> {
                    if (
                        apkStatus.source ==
                        UniversalApkManager.ApkSource.INSTALLED
                    ) {
                        ApkPrepareRowIconButton(
                            icon = PaperIcons.CloudDownload,
                            description = stringResource(
                                R.string.prepare_apk_get_universal
                            ),
                            onClick = {
                                apkViewModel.onEvent(
                                    ApkUiEvent.DownloadUniversalClicked
                                )
                            }
                        )
                    } else if (
                        apkStatus.source ==
                        UniversalApkManager.ApkSource.DOWNLOADED
                    ) {
                        ApkPrepareRowIconButton(
                            icon = PaperIcons.Trash,
                            description = stringResource(
                                R.string.prepare_apk_button_delete
                            ),
                            onClick = {
                                apkViewModel.onEvent(
                                    ApkUiEvent.DeleteClicked
                                )
                            },
                            tint = palette.accentRed
                        )
                    }
                }
                is ApkPreparationStatus.Resumable,
                is ApkPreparationStatus.Error ->
                    ApkPrepareRowIconButton(
                        icon = PaperIcons.RotateCw,
                        description = stringResource(
                            R.string.prepare_apk_retry
                        ),
                        onClick = {
                            apkViewModel.onEvent(
                                ApkUiEvent.PrepareRowClicked
                            )
                        }
                    )
                else -> {}
            }
        }

        // A GitHub update is optional. Keep sharing visible while the replacement downloads or
        // while metadata refreshes.
        val canShareAPK = shareableApk != null

        AnimatedVisibility(
            visible = canShareAPK,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column {
                PaperDivider(startInset = PaperRowDividerInset)

                // === Share via Hotspot Row ===
                PaperRow(
                    title = stringResource(R.string.hotspot_share_via),
                    subtitle = stringResource(R.string.hotspot_share_via_subtitle),
                    leading = { PaperRowIcon(PaperIcons.Wifi) },
                    trailing = { RowChevron() },
                    onClick = { apkViewModel.onEvent(ApkUiEvent.HotspotShareClicked) }
                )

                PaperDivider(startInset = PaperRowDividerInset)

                // === Share via Bluetooth/Email Row (Fallback) ===
                PaperRow(
                    title = stringResource(R.string.hotspot_share_other),
                    subtitle = stringResource(R.string.hotspot_share_other_subtitle),
                    leading = { PaperRowIcon(PaperIcons.Bluetooth) },
                    trailing = { RowChevron() },
                    onClick = { apkViewModel.onEvent(ApkUiEvent.AppShareClicked) }
                )

                // APK Share Dialog
                ApkShareExplanationDialog(
                    show = apkUiState.showShareApkDialog,
                    onConfirm = {
                        apkViewModel.onEvent(ApkUiEvent.ConfirmAppShare)
                    },
                    onDismiss = { apkViewModel.onEvent(ApkUiEvent.DismissShareDialog) }
                )
            }
        }
    }

    // Prepare Dialog
    if (apkUiState.showPrepareDialog) {
        PaperAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
            title = stringResource(
                if (availableUpdate != null) {
                    R.string.prepare_apk_update_dialog_title
                } else {
                    R.string.prepare_apk_dialog_title
                }
            ),
            text = if (availableUpdate != null) {
                stringResource(
                    R.string.prepare_apk_update_dialog_message,
                    availableUpdate.version,
                    availableUpdate.sizeMB
                )
            } else {
                stringResource(
                    R.string.prepare_apk_dialog_message_unknown_size
                )
            },
            confirm = PaperDialogAction(
                text = stringResource(R.string.prepare_apk_dialog_confirm),
                onClick = { apkViewModel.onEvent(ApkUiEvent.ConfirmDownload) }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = { apkViewModel.onEvent(ApkUiEvent.DismissPrepareDialog) },
                style = PaperButtonStyle.Text
            )
        )
    }

    // Delete Dialog
    if (apkUiState.showDeleteDialog) {
        val sizeMB = (apkStatus as? ApkPreparationStatus.Ready)?.sizeMB ?: 0
        PaperAlertDialog(
            onDismissRequest = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
            title = stringResource(R.string.prepare_apk_delete_confirm),
            text = stringResource(R.string.prepare_apk_delete_message, sizeMB),
            confirm = PaperDialogAction(
                text = stringResource(R.string.prepare_apk_button_delete),
                onClick = { apkViewModel.onEvent(ApkUiEvent.ConfirmDelete) },
                style = PaperButtonStyle.Destructive
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = { apkViewModel.onEvent(ApkUiEvent.DismissDeleteDialog) },
                style = PaperButtonStyle.Text
            )
        )
    }
}

/**
 * Dialog explaining APK sharing feature before sharing
 */
@Composable
private fun ApkShareExplanationDialog(
    show: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (show) {
        val palette = LocalPaperPalette.current

        PaperAlertDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.share_apk_title),
            confirm = PaperDialogAction(
                text = stringResource(R.string.share_apk_confirm),
                onClick = onConfirm
            ),
            dismiss = PaperDialogAction(
                text = stringResource(R.string.cancel),
                onClick = onDismiss,
                style = PaperButtonStyle.Text
            ),
            content = {
                Text(
                    text = stringResource(R.string.share_apk_explanation),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted
                )

                // Receiver instructions in a sunken well.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.sunken, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = PaperIcons.Info,
                        contentDescription = null,
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.share_apk_receiver_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
            }
        )
    }
}
