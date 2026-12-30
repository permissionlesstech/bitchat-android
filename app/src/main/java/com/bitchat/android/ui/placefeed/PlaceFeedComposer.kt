package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperDot
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.annotation.StringRes
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import androidx.compose.ui.focus.onFocusChanged
import com.bitchat.android.ui.ComposerTextStyle
import com.bitchat.android.ui.composerOutline
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.annotation.DrawableRes
import com.bitchat.android.ui.theme.animatePaperColorAsState
import android.content.Context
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.nostr.placefeed.PostingIdentityMode
import com.bitchat.android.ui.ComposerButtonInset
import com.bitchat.android.ui.ComposerReach
import com.bitchat.android.ui.ComposerReachButton
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.ReachKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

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
    reach: ComposerReach,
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

        PostErrorCard(error = error?.text, onDismiss = onDismissError)

        PaperReveal(replyingTo) { name ->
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
                    text = stringResource(R.string.place_feed_replying_to, name),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                )
                PaperReveal(visible = onCancelReply != null, style = PaperRevealStyle.Inline) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .pressScaleClickable(
                                onClick = { onCancelReply?.invoke() },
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

        // Per-post choices on the left; on the right, the mining state or the byte counter
        // (only near the limit), as whispered mono labels.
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
                PaperSwap(isMining, alignment = Alignment.CenterEnd) { mines ->
                    if (mines) {
                        MonoLabel(text = stringResource(R.string.place_feed_mining))
                    } else {
                        PostByteCounter(draft.text, PlaceFeedValidation.MAX_COMPOSER_BYTES)
                    }
                }
            }
        }

        // Pending photos / upload status.
        val attachments = draft.attachments.mapIndexed { index, attachment -> PendingPhoto(index + 1, attachment) }
        val upload = PhotoUpload(draft.isUploading, draft.uploadError)
        PaperReveal(
            value = (attachments to upload).takeIf {
                attachments.isNotEmpty() || upload.isRunning || upload.error != null
            }
        ) { (photos, status) ->
            AttachmentStrip(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 8.dp)
                    // As tall as a pill from the start, so the end of the upload moves nothing.
                    .heightIn(min = PlaceFeedChipHeight)
            ) {
                PaperRevealEach(
                    items = photos,
                    itemKey = { it.attachment.sha256Hex },
                    style = PaperRevealStyle.Inline,
                    container = { pills -> Row(verticalAlignment = Alignment.CenterVertically) { pills() } }
                ) { photo ->
                    PendingAttachmentPill(
                        label = stringResource(R.string.place_feed_photo_n, photo.number),
                        sizeKb = photo.attachment.sizeBytes?.let { (it + 1023) / 1024 },
                        // The send already captured the attachments; removing one now would
                        // not take it out of the post.
                        removeEnabled = !isSending,
                        onRemove = { draft.attachments.remove(photo.attachment) },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                PaperSwap(status) { shown ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (shown.isRunning) {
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
                        shown.error?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.accentRed,
                                maxLines = 2,
                                // The strip scrolls, so it sets no width for the text to wrap at.
                                modifier = Modifier.widthIn(max = 240.dp)
                            )
                        }
                    }
                }
            }
        }

        // Attachments are frozen while sending: the send captured them, and draft.clear() on
        // success would drop a photo added mid-send without it ever being posted. Likewise
        // draft.canSend refuses while an upload is in flight, so the two never overlap.
        val canAttach = !isSending && !draft.isUploading &&
            draft.attachments.size < NostrProtocol.MAX_ATTACHMENTS_PER_NOTE
        val canSend = draft.canSend && !isSending

        PostField(
            text = draft.text,
            onTextChange = { draft.text = it },
            maxBytes = PlaceFeedValidation.MAX_COMPOSER_BYTES,
            placeholder = placeholder,
            reach = reach,
            enabled = !isSending
        ) {
            ComposerDisc(
                container = Color.Transparent,
                contentDescription = stringResource(R.string.place_feed_photo),
                modifier = Modifier.pressScaleClickable(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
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

/** What is left of [maxBytes], once that gets close. */
@Composable
internal fun PostByteCounter(text: String, maxBytes: Int) {
    val palette = LocalPaperPalette.current
    val remaining = maxBytes - text.toByteArray(Charsets.UTF_8).size
    PaperReveal(remaining.takeIf { it < 80 }, style = PaperRevealStyle.Overlay) { left ->
        MonoLabel(
            text = left.toString(),
            color = if (left < 20) palette.accentRed else palette.inkFaint
        )
    }
}

/** The message field for posts: a white capsule with its [reach] at the start and its [actions] at the end. */
@Composable
internal fun PostField(
    text: String,
    onTextChange: (String) -> Unit,
    maxBytes: Int,
    placeholder: String,
    reach: ComposerReach,
    enabled: Boolean = true,
    actions: @Composable RowScope.() -> Unit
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
        ComposerReachButton(
            reach = reach,
            modifier = Modifier.padding(start = ComposerButtonInset, bottom = ComposerButtonInset)
        )
        BasicTextField(
            value = text,
            onValueChange = { next ->
                // Hard byte cap matching the protocol limit; refuse rather than truncate so a
                // paste never silently loses its tail.
                if (next.toByteArray(Charsets.UTF_8).size <= maxBytes) {
                    onTextChange(next)
                }
            },
            enabled = enabled,
            textStyle = ComposerTextStyle.copy(color = palette.ink),
            cursorBrush = SolidColor(palette.action),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { fieldFocused = it.isFocused }
                .padding(start = 6.dp, end = 4.dp, top = 15.dp, bottom = 15.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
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
            actions()
        }
    }
}

/** Everyone who opens [geohash] can read a post or reply there. */
@Composable
internal fun placeReach(geohash: String?, isReply: Boolean): ComposerReach = ComposerReach(
    kind = if (isReply) ReachKind.PlaceReply else ReachKind.PlacePost,
    title = geohash?.let { RtlBidiHelper.isolateLtr("#$it") } ?: stringResource(R.string.place_feed_title),
    detail = stringResource(R.string.offline_reachable_via_nostr)
)

/** A photo above the field, with the number it has among the others. */
private data class PendingPhoto(val number: Int, val attachment: NostrProtocol.MediaAttachment)

private data class PhotoUpload(val isRunning: Boolean, val error: String?)

/** The last failure: a small white card with a red dot, never a red slab. */
@Composable
internal fun PostErrorCard(@StringRes error: Int?, onDismiss: () -> Unit) {
    val palette = LocalPaperPalette.current
    // Keeps its words while it folds away.
    var shown by remember { mutableStateOf(error) }
    if (error != null) shown = error
    AnimatedVisibility(
        visible = error != null,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 10.dp, bottom = 2.dp)
                .paperCard(shape = PaperShapes.CardSmall)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PaperDot(color = palette.accentRed)
            Text(
                text = shown?.let { stringResource(it) }.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = palette.ink,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.dismiss),
                onClick = onDismiss,
                iconSize = 16.dp,
                flat = true,
                tint = palette.inkMuted
            )
        }
    }
}

@get:StringRes
private val PlaceFeedError.text: Int
    get() = when (this) {
        PlaceFeedError.NO_RELAYS -> R.string.place_feed_no_relays_title
        PlaceFeedError.NOT_POSTED -> R.string.place_feed_error_not_posted
        PlaceFeedError.POW_TIMED_OUT -> R.string.place_feed_error_pow
        PlaceFeedError.REACTION_FAILED -> R.string.place_feed_error_reaction
        PlaceFeedError.NOT_DELETED -> R.string.place_feed_error_not_deleted
    }

/** Same geometry as the chat composer pill. */
private val ComposerFieldMinHeight = 52.dp
private val ComposerFieldShape = RoundedCornerShape(ComposerFieldMinHeight / 2)
private val ComposerIconSize = 22.dp

/** A 48.dp touch target around a 36.dp disc, the composer's action geometry; bare when transparent. */
@Composable
private fun ComposerDisc(
    container: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.size(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(container, CircleShape)
                .semantics { contentDescription?.let { this.contentDescription = it } },
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

/** Who the post is from. Both choices say what they mean, so the public one is never a stray tap. */
@Composable
private fun IdentityChip(draft: PlaceFeedDraft) {
    val isPublic = draft.identityMode == PostingIdentityMode.PUBLIC_IDENTITY
    ChoiceChip(
        text = stringResource(
            if (isPublic) R.string.place_feed_identity_public_short else R.string.place_feed_identity_persona_short
        ),
        selected = isPublic,
        menuTitle = stringResource(R.string.place_feed_settings_identity),
        options = PostingIdentityMode.entries,
        chosen = draft.identityMode,
        optionLabel = { it.menuLabel() },
        onChoose = { draft.identityMode = it },
        iconRes = if (isPublic) R.drawable.ic_spec_person else R.drawable.ic_spec_shuffle
    )
}

@Composable
private fun PostingIdentityMode.menuLabel(): String = stringResource(
    when (this) {
        PostingIdentityMode.PLACE_PERSONA -> R.string.place_feed_identity_persona
        PostingIdentityMode.PUBLIC_IDENTITY -> R.string.place_feed_identity_public
    }
)

@Composable
private fun ExpiryChip(draft: PlaceFeedDraft) {
    ChoiceChip(
        text = draft.expiry.label(),
        selected = !draft.expiry.isPermanent,
        menuTitle = stringResource(R.string.place_feed_expiry_title),
        options = PlaceFeedExpiryOrder,
        chosen = draft.expiry,
        optionLabel = { expiryMenuLabel(it) },
        onChoose = { draft.expiry = it },
        icon = PaperIcons.Timer
    )
}

/** A composer chip that opens a small menu of its options, the chosen one ticked. */
@Composable
internal fun <T> ChoiceChip(
    text: String,
    selected: Boolean,
    menuTitle: String,
    options: List<T>,
    chosen: T,
    optionLabel: @Composable (T) -> String,
    onChoose: (T) -> Unit,
    @DrawableRes iconRes: Int? = null,
    icon: ImageVector? = null
) {
    val palette = LocalPaperPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        PlaceFeedChip(
            text = text,
            selected = selected,
            iconRes = iconRes,
            icon = icon,
            restingColor = palette.sunken,
            role = Role.DropdownList,
            onClickLabel = menuTitle,
            onClick = { expanded = true }
        )
        PaperDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            actions = options.map { option ->
                PaperMenuAction(
                    title = optionLabel(option),
                    isSelected = option == chosen,
                    onClick = { onChoose(option) }
                )
            }
        )
    }
}

/** Menu order: permanent first (the default), then increasing lifetimes. */
internal val PlaceFeedExpiryOrder = listOf(
    PostExpiry.PERMANENT,
    PostExpiry.HOURS_1,
    PostExpiry.HOURS_6,
    PostExpiry.HOURS_24,
    PostExpiry.DAYS_7
)

@Composable
internal fun expiryMenuLabel(option: PostExpiry): String = when (option) {
    PostExpiry.PERMANENT -> stringResource(R.string.place_feed_expiry_permanent_long)
    else -> stringResource(R.string.place_feed_expiry_fades_after, option.label())
}

/** A picked photo waiting to be posted: a sunken pill with its caption as a mono label. */
@Composable
private fun PendingAttachmentPill(
    label: String,
    sizeKb: Int?,
    removeEnabled: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .height(PlaceFeedChipHeight)
            .background(palette.sunken, PlaceFeedControlShape)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = PaperIcons.ImagePlus,
            contentDescription = null,
            tint = palette.ink,
            modifier = Modifier.size(14.dp)
        )
        MonoLabel(
            text = if (sizeKb != null) "$label · ${sizeKb} KB" else label,
            color = palette.inkMuted,
            modifier = Modifier.padding(start = 6.dp)
        )
        Box(
            modifier = Modifier
                .size(PlaceFeedChipHeight)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = onRemove,
                    enabled = removeEnabled,
                    onClickLabel = stringResource(R.string.place_feed_photo_remove)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = stringResource(R.string.place_feed_photo_remove),
                tint = if (removeEnabled) palette.ink else palette.inkFaint,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

/** Send: a bare arrow while there is nothing to send, on an ink disc once armed or sending. */
@Composable
internal fun SendButton(
    enabled: Boolean,
    onClick: () -> Unit,
    isSending: Boolean = false,
    isMining: Boolean = false
) {
    val palette = LocalPaperPalette.current
    val label = when {
        isMining -> stringResource(R.string.place_feed_mining)
        isSending -> stringResource(R.string.place_feed_sending)
        else -> stringResource(R.string.place_feed_send)
    }
    val armed = enabled || isSending
    val container by animatePaperColorAsState(
        targetValue = if (armed) palette.action else palette.action.copy(alpha = 0f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedSendFill"
    )
    val tint by animatePaperColorAsState(
        targetValue = if (armed) palette.onAction else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedSendGlyph"
    )
    ComposerDisc(
        container = container,
        contentDescription = label,
        modifier = Modifier.pressScaleClickable(onClick = onClick, enabled = enabled, onClickLabel = label)
    ) {
        PaperSwap(isSending, alignment = Alignment.Center) { isBusy ->
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tint,
                    trackColor = Color.Transparent
                )
            } else {
                Icon(
                    imageVector = PaperIcons.ArrowUp,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(ComposerIconSize)
                )
            }
        }
    }
}

private suspend fun uploadPhoto(context: Context, uri: Uri, draft: PlaceFeedDraft) {
    if (draft.attachments.size >= NostrProtocol.MAX_ATTACHMENTS_PER_NOTE) return
    draft.isUploading = true
    draft.uploadError = null
    try {
        val attachment = PlaceFeedMediaService.uploadImageUri(context, uri)
        if (draft.attachments.none { it.sha256Hex == attachment.sha256Hex }) {
            draft.attachments.add(attachment)
        }
    } catch (e: CancellationException) {
        // The page was left before the photo was up. The draft stays, so it has to say so.
        draft.uploadError = context.getString(R.string.place_feed_photo_upload_failed)
        throw e
    } catch (_: Exception) {
        draft.uploadError = context.getString(R.string.place_feed_photo_upload_failed)
    } finally {
        draft.isUploading = false
    }
}
