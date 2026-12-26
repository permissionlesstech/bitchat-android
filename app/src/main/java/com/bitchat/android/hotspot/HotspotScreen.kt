package com.bitchat.android.hotspot

import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.ui.theme.LocalPaperPalette
import java.io.File

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun HotspotScreen(
    viewModel: HotspotViewModel,
    apkFile: File,
    onClose: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalPaperPalette.current

    Scaffold(
        containerColor = palette.paper,
        contentColor = palette.ink,
        topBar = { HotspotTopBar(onClose = onClose) }
    ) { padding ->
        // Only another screen fades in. A changed detail, such as one more friend connected, stays
        // on the screen it is on, with its tab and scroll position.
        updateTransition(state, label = "HotspotState").Crossfade(
            contentKey = { it::class },
            modifier = Modifier.padding(padding)
        ) { currentState ->
            when (currentState) {
                is HotspotViewModel.HotspotState.Intro -> {
                    IntroScreen(
                        onStartHotspot = { viewModel.startHotspot(apkFile) }
                    )
                }
                is HotspotViewModel.HotspotState.Starting -> {
                    LoadingScreen()
                }
                is HotspotViewModel.HotspotState.ConfirmDisconnect -> {
                    ExistingGroupConfirmation(
                        onConfirm = viewModel::confirmDisconnectAndStart,
                        onCancel = viewModel::cancelDisconnect
                    )
                }
                is HotspotViewModel.HotspotState.Active -> {
                    ActiveHotspotScreen(state = currentState)
                }
                is HotspotViewModel.HotspotState.Error -> {
                    ErrorScreen(
                        message = currentState.message,
                        onRetry = { viewModel.resetToIntro() },
                        onClose = onClose
                    )
                }
            }
        }
    }
}

/** The header every page has. */
@Composable
private fun HotspotTopBar(onClose: () -> Unit) {
    CompositionLocalProvider(LocalPresentation provides Presentation.Page) {
        BitchatSheetTopBar(
            onClose = onClose,
            title = { BitchatSheetTitle(text = stringResource(R.string.hotspot_title)) }
        )
    }
}

@Composable
private fun ExistingGroupConfirmation(
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    PaperAlertDialog(
        onDismissRequest = onCancel,
        title = stringResource(R.string.hotspot_disconnect_title),
        text = stringResource(R.string.hotspot_disconnect_message),
        confirm = PaperDialogAction(
            text = stringResource(R.string.hotspot_disconnect_confirm),
            onClick = onConfirm
        ),
        dismiss = PaperDialogAction(
            text = stringResource(R.string.cancel),
            onClick = onCancel,
            style = PaperButtonStyle.Text
        )
    )
}

@Composable
fun LoadingScreen() {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                color = palette.ink,
                trackColor = palette.sunken,
                strokeWidth = 3.dp
            )
            Text(
                text = stringResource(R.string.hotspot_starting),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted
            )
        }
    }
}

@Composable
fun ErrorScreen(
    @StringRes message: Int,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PaperSpacing.Screen, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        PaperHeroIcon(icon = PaperIcons.CircleAlert, tint = palette.accentRed)

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.hotspot_error_title),
            style = MaterialTheme.typography.headlineMedium,
            color = palette.ink
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = palette.inkMuted
        )

        Spacer(modifier = Modifier.height(32.dp))

        PaperButton(
            text = stringResource(R.string.try_again),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        PaperButton(
            text = stringResource(R.string.close_plain),
            onClick = onClose,
            style = PaperButtonStyle.Text,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
