package com.bitchat.android.ui.settings.share

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.bitchat.android.ui.settings.AboutHorizontalPadding
import com.bitchat.android.ui.settings.PaperRowDividerInset
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Preparing the APK for offline sharing, and the two ways to hand it over. */
@Composable
internal fun ShareAppGroup(modifier: Modifier = Modifier) {
    val apkViewModel: ApkDownloadViewModel = viewModel()
    val apkUiState by apkViewModel.state.collectAsStateWithLifecycle()
    val apkStatus = apkUiState.apkStatus
    val releaseStatus = apkUiState.releaseStatus
    val shareableApk = when (apkStatus) {
        is ApkPreparationStatus.Ready -> apkStatus
        is ApkPreparationStatus.Downloading ->
            apkStatus.shareableFallback
        else -> null
    }
    val availableUpdate = (releaseStatus as? ApkReleaseStatus.Known)
        ?.takeIf { it.isNewerThanSharedApk }

    ApkEffects(apkViewModel)

    PaperGroup(
        modifier = modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.share_bitchat_title)
    ) {
        ApkPrepareRow(
            apkStatus = apkStatus,
            releaseStatus = releaseStatus,
            availableUpdate = availableUpdate,
            isShareable = shareableApk != null,
            downloadProgress = apkUiState.downloadProgress,
            onEvent = apkViewModel::onEvent
        )

        // A GitHub update is optional. Keep sharing visible while the replacement downloads or
        // while metadata refreshes.
        AnimatedVisibility(
            visible = shareableApk != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            ApkShareRows(
                showsExplanation = apkUiState.showShareApkDialog,
                onEvent = apkViewModel::onEvent
            )
        }
    }

    if (apkUiState.showPrepareDialog) ApkPrepareDialog(availableUpdate, apkViewModel::onEvent)
    if (apkUiState.showDeleteDialog) {
        ApkDeleteDialog(
            sizeMB = (apkStatus as? ApkPreparationStatus.Ready)?.sizeMB ?: 0,
            onEvent = apkViewModel::onEvent
        )
    }
}

/** Carries out what the view model asks of the screen once: other pages, share sheets, toasts. */
@Composable
private fun ApkEffects(apkViewModel: ApkDownloadViewModel) {
    val context = LocalContext.current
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
}

/** The two ways to hand the APK over: a hotspot of our own, or any app that takes files. */
@Composable
private fun ApkShareRows(showsExplanation: Boolean, onEvent: (ApkUiEvent) -> Unit) {
    Column {
        PaperDivider(startInset = PaperRowDividerInset)

        // === Share via Hotspot Row ===
        PaperRow(
            title = stringResource(R.string.hotspot_share_via),
            subtitle = stringResource(R.string.hotspot_share_via_subtitle),
            leading = { PaperRowIcon(PaperIcons.Wifi) },
            trailing = { RowChevron() },
            onClick = { onEvent(ApkUiEvent.HotspotShareClicked) }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        // === Share via Bluetooth/Email Row (Fallback) ===
        PaperRow(
            title = stringResource(R.string.hotspot_share_other),
            subtitle = stringResource(R.string.hotspot_share_other_subtitle),
            leading = { PaperRowIcon(PaperIcons.Bluetooth) },
            trailing = { RowChevron() },
            onClick = { onEvent(ApkUiEvent.AppShareClicked) }
        )

        // APK Share Dialog
        ApkShareExplanationDialog(
            show = showsExplanation,
            onConfirm = {
                onEvent(ApkUiEvent.ConfirmAppShare)
            },
            onDismiss = { onEvent(ApkUiEvent.DismissShareDialog) }
        )
    }
}

/** Asks before a download, which is a large one. Names the update when there is one. */
@Composable
private fun ApkPrepareDialog(availableUpdate: ApkReleaseStatus.Known?, onEvent: (ApkUiEvent) -> Unit) {
    PaperAlertDialog(
        onDismissRequest = { onEvent(ApkUiEvent.DismissPrepareDialog) },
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
            onClick = { onEvent(ApkUiEvent.ConfirmDownload) }
        ),
        dismiss = PaperDialogAction(
            text = stringResource(R.string.cancel),
            onClick = { onEvent(ApkUiEvent.DismissPrepareDialog) },
            style = PaperButtonStyle.Text
        )
    )
}

@Composable
private fun ApkDeleteDialog(sizeMB: Int, onEvent: (ApkUiEvent) -> Unit) {
    PaperAlertDialog(
        onDismissRequest = { onEvent(ApkUiEvent.DismissDeleteDialog) },
        title = stringResource(R.string.prepare_apk_delete_confirm),
        text = stringResource(R.string.prepare_apk_delete_message, sizeMB),
        confirm = PaperDialogAction(
            text = stringResource(R.string.prepare_apk_button_delete),
            onClick = { onEvent(ApkUiEvent.ConfirmDelete) },
            style = PaperButtonStyle.Destructive
        ),
        dismiss = PaperDialogAction(
            text = stringResource(R.string.cancel),
            onClick = { onEvent(ApkUiEvent.DismissDeleteDialog) },
            style = PaperButtonStyle.Text
        )
    )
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
