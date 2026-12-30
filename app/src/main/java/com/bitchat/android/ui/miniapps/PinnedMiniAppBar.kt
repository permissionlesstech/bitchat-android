package com.bitchat.android.ui.miniapps

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.miniapps.MiniAppSessionState
import com.bitchat.android.miniapps.PinnedMiniApp
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

/** What the bar takes at the normal text size, with the room around it. */
internal val PinnedMiniAppBarHeight = 62.dp

private const val UNDO_MS = 10_000L

private data class BarContent(val app: PinnedMiniApp, val invite: MiniAppInvite, val isClosed: Boolean)

/**
 * The app that was opened last in a chat, under the chat's header, so that nobody has to look for
 * its invite. Closing it leaves the same card for a moment, with Undo.
 */
@Composable
internal fun PinnedMiniAppBar(
    pinned: PinnedMiniApp?,
    onOpen: (PinnedMiniApp) -> Unit,
    onClose: () -> Unit,
    onUndo: (PinnedMiniApp) -> Unit,
    modifier: Modifier = Modifier
) {
    /** What was closed here, or brought back and not pinned again yet. */
    var closed by remember { mutableStateOf<BarContent?>(null) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(closed) {
        if (closed == null) return@LaunchedEffect
        delay(
            accessibility?.calculateRecommendedTimeoutMillis(
                UNDO_MS, containsIcons = false, containsText = true, containsControls = true
            ) ?: UNDO_MS
        )
        closed = null
    }
    // Brought back, opened from its invite, or another one was.
    LaunchedEffect(pinned) { if (pinned != null) closed = null }
    val content = closed ?: remember(pinned) {
        pinned?.let { app -> MiniAppInvite.parse(app.invite)?.let { BarContent(app, it, isClosed = false) } }
    }
    PaperReveal(content, modifier, PaperRevealStyle.Bar) { shown ->
        val palette = LocalPaperPalette.current
        val open = stringResource(R.string.mini_app_open)
        Box(
            Modifier
                .padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, top = 4.dp, bottom = 6.dp)
                .fillMaxWidth()
                .paperSurface(palette = palette, shape = PaperShapes.CardSmall, elevation = PaperElevation.Raised)
                .clickable(enabled = !shown.isClosed, onClickLabel = open) { onOpen(shown.app) }
        ) {
            PaperSwap(shown, contentKey = { it.isClosed }) { content ->
                val (app, invite, isClosed) = content
                val invites = LocalMiniAppInvites.current
                val name = invites?.app(invite)?.shownName() ?: invite.name
                if (isClosed) {
                    ClosedContent(
                        name = name,
                        onUndo = {
                            closed = content.copy(isClosed = false)
                            onUndo(app)
                        },
                        onDismiss = { closed = null }
                    )
                } else {
                    PinnedContent(
                        icon = invite.icon,
                        name = name,
                        state = invites?.state(invite) ?: MiniAppSessionState(),
                        action = open,
                        onOpen = { onOpen(app) },
                        onClose = {
                            closed = content.copy(isClosed = true)
                            onClose()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PinnedContent(
    icon: String,
    name: String,
    state: MiniAppSessionState,
    action: String,
    onOpen: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val status = when {
        state.hasNews -> stringResource(R.string.mini_app_news)
        state.participants.isNotEmpty() ->
            pluralStringResource(R.plurals.mini_app_joined, state.participants.size, state.participants.size)
        else -> stringResource(R.string.mini_app)
    }
    val description = "${stringResource(R.string.mini_app_preview, name)}, $status"
    val isLargeText = LocalDensity.current.fontScale > 1.3f
    // The whole card opens the app, so this one is for the eye.
    val button: @Composable () -> Unit = {
        PaperButton(text = action, onClick = onOpen, compact = true, modifier = Modifier.clearAndSetSemantics {})
    }
    Row(BarRow, verticalAlignment = Alignment.CenterVertically) {
        MiniAppIcon(icon, size = 36.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = description }) {
            Name(name)
            PaperSwap(status to state.hasNews) { (text, isNews) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isNews) {
                        Box(Modifier.size(7.dp).background(palette.accentOrange, CircleShape))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isNews) FontWeight.SemiBold else null,
                        color = if (isNews) palette.ink else palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // Side by side, large text would be squeezed to a few letters.
            if (isLargeText) Box(Modifier.padding(vertical = 6.dp)) { button() }
        }
        if (!isLargeText) {
            Spacer(Modifier.width(8.dp))
            button()
        }
        CloseCross(onClose)
    }
}

@Composable
private fun ClosedContent(name: String, onUndo: () -> Unit, onDismiss: () -> Unit) {
    Row(BarRow, verticalAlignment = Alignment.CenterVertically) {
        Name(
            stringResource(R.string.mini_app_closed, name),
            Modifier.weight(1f).padding(start = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(Modifier.width(8.dp))
        PaperButton(
            text = stringResource(R.string.undo),
            onClick = onUndo,
            style = PaperButtonStyle.Tonal,
            compact = true
        )
        // Where the other cross was, so a second tap there does not bring the app back.
        CloseCross(onDismiss)
    }
}

private val BarRow = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 10.dp, end = 4.dp)

@Composable
private fun Name(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
    color = LocalPaperPalette.current.ink,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier
)

@Composable
private fun CloseCross(onClick: () -> Unit) = PaperIconButton(
    icon = PaperIcons.Close,
    contentDescription = stringResource(R.string.close_plain),
    onClick = onClick,
    size = 40.dp,
    iconSize = 17.dp,
    flat = true,
    tint = LocalPaperPalette.current.inkMuted
)
