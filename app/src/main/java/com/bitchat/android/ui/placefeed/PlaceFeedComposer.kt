package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.ComposerTextStyle
import com.bitchat.android.core.ui.composerOutline
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import androidx.compose.ui.focus.onFocusChanged
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft

/**
 * Docked composer for posts and replies, built like the Soft Paper chat composer: a white capsule
 * floating on the paper with its actions inside (a sunken photo disc, an ink send disc).
 *
 * Two quiet chips above the field carry the per-post choices: identity (unlinkable per-place
 * persona vs the public key) and lifetime. The send disc turns into a spinner while proof of
 * work is mined, and a whispered label says so, so a slow send never looks like a dead tap.
 *
 * What went wrong last sits right above it, in the feed and in a thread alike: that is where the
 * eyes are after a tap on Post.
 */
@Composable
internal fun PlaceFeedComposer(
    draft: PlaceFeedDraft,
    placeholder: String,
    isSending: Boolean,
    isMining: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    error: PlaceFeedError? = null,
    onDismissError: () -> Unit = {},
    replyingTo: String? = null,
    onCancelReply: (() -> Unit)? = null
) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            // Undispatched so isUploading is set before the next frame: send stays gated
            // from the moment a photo is picked until its upload settles.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { uploadPhoto(context, uri, draft) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.paper)
    ) {
        PaperDivider()

        PlaceFeedErrorCard(error = error, onDismiss = onDismissError)

        ReplyingToBar(replyingTo = replyingTo, onCancelReply = onCancelReply)

        PostChoicesRow(draft = draft, isMining = isMining)

        PendingPhotosRow(draft = draft, isSending = isSending)

        // Attachments are frozen while sending: the send captured them, and draft.clear() on
        // success would drop a photo added mid-send without it ever being posted. Likewise
        // draft.canSend refuses while an upload is in flight, so the two never overlap.
        val canAttach = !isSending && !draft.isUploading &&
            draft.attachments.size < NostrProtocol.MAX_ATTACHMENTS_PER_NOTE
        val canSend = draft.canSend && !isSending

        ComposerField(
            draft = draft,
            placeholder = placeholder,
            isSending = isSending,
            isMining = isMining,
            canAttach = canAttach,
            canSend = canSend,
            onPickPhoto = {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onSend = onSend
        )
    }
}

/** Who a reply answers, with a way back to answering the thread itself. */
@Composable
private fun ColumnScope.ReplyingToBar(replyingTo: String?, onCancelReply: (() -> Unit)?) {
    val palette = LocalPaperPalette.current
    AnimatedVisibility(
        visible = replyingTo != null,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PlaceFeedHorizontalPadding + 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(width = 2.dp, height = 16.dp)
                    .background(palette.ink, RoundedCornerShape(1.dp))
            )
            Text(
                text = stringResource(R.string.place_feed_replying_to, replyingTo.orEmpty()),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            )
            if (onCancelReply != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressScaleClickable(
                            onClick = onCancelReply,
                            onClickLabel = stringResource(R.string.place_feed_cancel_reply)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = PaperIcons.Close,
                        contentDescription = stringResource(R.string.place_feed_cancel_reply),
                        tint = palette.inkMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * Per-post choices on the left; on the right, the mining state or the byte counter (only near the
 * limit), as whispered mono labels.
 */
@Composable
private fun PostChoicesRow(draft: PlaceFeedDraft, isMining: Boolean) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IdentityChip(draft)
        ExpiryChip(draft)
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            val remaining = PlaceFeedValidation.MAX_COMPOSER_BYTES - draft.text.toByteArray(Charsets.UTF_8).size
            when {
                isMining -> MonoLabel(text = stringResource(R.string.place_feed_mining))
                remaining < 80 -> MonoLabel(
                    text = remaining.toString(),
                    color = if (remaining < 20) palette.accentRed else palette.inkFaint
                )
            }
        }
    }
}

/** Pending photos / upload status. */
@Composable
private fun ColumnScope.PendingPhotosRow(draft: PlaceFeedDraft, isSending: Boolean) {
    val palette = LocalPaperPalette.current
    AnimatedVisibility(
        visible = draft.attachments.isNotEmpty() || draft.isUploading || draft.uploadError != null,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            draft.attachments.forEachIndexed { index, attachment ->
                PendingAttachmentPill(
                    label = stringResource(R.string.place_feed_photo_n, index + 1),
                    sizeKb = attachment.sizeBytes?.let { (it + 1023) / 1024 },
                    // The send already captured the attachments; removing one now would
                    // not take it out of the post.
                    removeEnabled = !isSending,
                    onRemove = { draft.attachments.remove(attachment) }
                )
            }
            if (draft.isUploading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.5.dp,
                    color = palette.ink,
                    trackColor = Color.Transparent
                )
                Text(
                    text = stringResource(R.string.place_feed_photo_uploading),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
            draft.uploadError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentRed,
                    maxLines = 2
                )
            }
        }
    }
}

/** The white capsule: the text field with the photo and send discs inside. */
@Composable
private fun ComposerField(
    draft: PlaceFeedDraft,
    placeholder: String,
    isSending: Boolean,
    isMining: Boolean,
    canAttach: Boolean,
    canSend: Boolean,
    onPickPhoto: () -> Unit,
    onSend: () -> Unit
) {
    val palette = LocalPaperPalette.current
    var fieldFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)
            .heightIn(min = ComposerFieldMinHeight)
            // The surface and its shadow sit outside the size animation, which clips to its
            // bounds and would cut the shadow off.
            .paperCard(
                shape = ComposerFieldShape,
                color = palette.composerSurface,
                elevation = PaperElevation.Floating
            )
            .composerOutline(isFocused = fieldFocused, shape = ComposerFieldShape)
            .animateContentSize(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
        verticalAlignment = Alignment.Bottom
    ) {
        BasicTextField(
            value = draft.text,
            onValueChange = { next ->
                // Hard byte cap matching the protocol limit; refuse rather than truncate so a
                // paste never silently loses its tail.
                if (next.toByteArray(Charsets.UTF_8).size <= PlaceFeedValidation.MAX_COMPOSER_BYTES) {
                    draft.text = next
                }
            },
            enabled = !isSending,
            textStyle = ComposerTextStyle.copy(color = palette.ink),
            cursorBrush = SolidColor(palette.action),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { fieldFocused = it.isFocused }
                .padding(start = 20.dp, end = 4.dp, top = 15.dp, bottom = 15.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (draft.text.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = ComposerTextStyle,
                            color = palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // Clear of the cursor, which sits on the first letter's edge.
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                    inner()
                }
            }
        )
        Row(
            modifier = Modifier.padding(end = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ComposerDisc(
                container = Color.Transparent,
                contentDescription = stringResource(R.string.place_feed_photo),
                modifier = Modifier.pressScaleClickable(
                    onClick = onPickPhoto,
                    enabled = canAttach,
                    onClickLabel = stringResource(R.string.place_feed_photo)
                )
            ) {
                Icon(
                    imageVector = PaperIcons.ImagePlus,
                    contentDescription = null,
                    tint = if (canAttach) palette.inkMuted else palette.inkFaint,
                    modifier = Modifier.size(ComposerIconSize)
                )
            }
            SendButton(
                enabled = canSend,
                isSending = isSending,
                isMining = isMining,
                onClick = onSend
            )
        }
    }
}

/** Same geometry as the chat composer pill. */
private val ComposerFieldMinHeight = 52.dp
private val ComposerFieldShape = RoundedCornerShape(ComposerFieldMinHeight / 2)
