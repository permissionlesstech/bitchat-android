package com.bitchat.android.ui.placefeed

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.nostr.placefeed.PostingIdentityMode
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Draft held by the sheet rather than the composer, so switching between the feed and a thread
 * never throws away what the user was typing. Identity and expiry start from the defaults in
 * Place Feed settings and can be overridden per post.
 */
@Stable
internal class PlaceFeedDraft(
    initialIdentity: PostingIdentityMode,
    initialExpiry: PostExpiry
) {
    var text by mutableStateOf("")
    var identityMode by mutableStateOf(initialIdentity)
    var expiry by mutableStateOf(initialExpiry)
    val attachments = mutableStateListOf<NostrProtocol.MediaAttachment>()
    var isUploading by mutableStateOf(false)
    var uploadError by mutableStateOf<String?>(null)

    /**
     * Thread drafts only: id of the reply being answered, or null to answer the thread's root.
     * Kept with the text so it comes back with it; resolved against the thread's current replies
     * when shown or sent, so a reply that was deleted or hidden falls back to the root.
     */
    var replyTargetId by mutableStateOf<String?>(null)

    val canSend: Boolean
        get() = text.isNotBlank() && !isUploading

    fun clear() {
        text = ""
        attachments.clear()
        uploadError = null
        replyTargetId = null
    }
}

/**
 * Every draft of one open Place Feed sheet for one place: the top-level post draft plus a reply
 * draft per thread root. Held by the sheet, so moving between the feed, a thread, an author or
 * settings never loses what the user was typing or the photos already uploaded for it.
 *
 * Thread drafts are kept for the [MAX_THREAD_DRAFTS] most recently opened threads. Entries are
 * created lazily on first use; this is a plain cache (each draft's own fields are the observable
 * state), and creating an entry twice would be harmless.
 */
internal class PlaceFeedDrafts(private val newDraft: () -> PlaceFeedDraft) {
    val feed: PlaceFeedDraft = newDraft()

    private val threads = object : LinkedHashMap<String, PlaceFeedDraft>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaceFeedDraft>?): Boolean =
            size > MAX_THREAD_DRAFTS
    }

    fun thread(rootId: String): PlaceFeedDraft = threads.getOrPut(rootId.lowercase(), newDraft)

    companion object {
        const val MAX_THREAD_DRAFTS = 20
    }
}

/**
 * Drafts for the sheet's current place. Keyed by [placeGeohash], so a draft written for one place
 * never shows up in another: changing place, or losing it (location revoked, panic reset), starts
 * over with empty drafts. Like the rest of the sheet's state they end when the sheet closes.
 */
@Composable
internal fun rememberPlaceFeedDrafts(placeGeohash: String?): PlaceFeedDrafts = remember(placeGeohash) {
    PlaceFeedDrafts {
        PlaceFeedDraft(
            initialIdentity = PlaceFeedPreferences.postingIdentityMode.value,
            initialExpiry = PlaceFeedPreferences.defaultExpiry.value
        )
    }
}

/**
 * Docked composer for posts and replies, built like the Soft Paper chat composer: a white capsule
 * floating on the paper with its actions inside (a sunken photo disc, an ink send disc).
 *
 * Two quiet chips above the field carry the per-post choices: identity (unlinkable per-place
 * persona vs the public key) and lifetime. The send disc turns into a spinner while proof of
 * work is mined, and a whispered label says so, so a slow send never looks like a dead tap.
 */
@Composable
internal fun PlaceFeedComposer(
    draft: PlaceFeedDraft,
    placeholder: String,
    isSending: Boolean,
    isMining: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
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
                    .heightIn(min = 40.dp)
                    .padding(start = PlaceFeedHorizontalPadding + 4.dp, end = 4.dp, top = 6.dp),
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
                            .size(40.dp)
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

        // Pending photos / upload status.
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

        // Attachments are frozen while sending: the send captured them, and draft.clear() on
        // success would drop a photo added mid-send without it ever being posted. Likewise
        // draft.canSend refuses while an upload is in flight, so the two never overlap.
        val canAttach = !isSending && !draft.isUploading &&
            draft.attachments.size < NostrProtocol.MAX_ATTACHMENTS_PER_NOTE
        val canSend = draft.canSend && !isSending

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
                modifier = Modifier.padding(end = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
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
                        tint = if (canAttach) palette.ink else palette.inkFaint,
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
}

/** Same geometry as the chat composer pill. */
private val ComposerFieldMinHeight = 52.dp
private val ComposerFieldShape = RoundedCornerShape(ComposerFieldMinHeight / 2)
private val ComposerIconSize = 22.dp

/** A 40.dp touch target around a 36.dp disc, the composer's action geometry; bare when transparent. */
@Composable
private fun ComposerDisc(
    container: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.size(40.dp),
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
private fun <T> ChoiceChip(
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
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                val isChosen = option == chosen
                DropdownMenuItem(
                    text = {
                        Text(
                            text = optionLabel(option),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Normal,
                            color = palette.ink
                        )
                    },
                    trailingIcon = {
                        if (isChosen) {
                            Icon(
                                imageVector = PaperIcons.Check,
                                contentDescription = null,
                                tint = palette.ink,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    onClick = {
                        onChoose(option)
                        expanded = false
                    },
                    modifier = Modifier.semantics { this.selected = isChosen }
                )
            }
        }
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
    onRemove: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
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
private fun SendButton(
    enabled: Boolean,
    isSending: Boolean,
    isMining: Boolean,
    onClick: () -> Unit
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
    val tint = if (armed) palette.onAction else palette.inkFaint
    ComposerDisc(
        container = container,
        contentDescription = label,
        modifier = Modifier.pressScaleClickable(onClick = onClick, enabled = enabled, onClickLabel = label)
    ) {
        if (isSending) {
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
        throw e
    } catch (_: Exception) {
        draft.uploadError = context.getString(R.string.place_feed_photo_upload_failed)
    } finally {
        draft.isUploading = false
    }
}
