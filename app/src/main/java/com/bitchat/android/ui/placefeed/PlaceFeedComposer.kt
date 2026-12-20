package com.bitchat.android.ui.placefeed

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.nostr.placefeed.PostingIdentityMode
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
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
 * Docked composer for posts and replies, presented as a raised sheet panel at the foot of the
 * feed: card fill with rounded top corners, a borderless filled field, and one toolbar row.
 *
 * The toolbar carries the photo button, two quiet chips for the per-post choices (identity:
 * unlinkable per-place persona vs the public key; and lifetime), the remaining-bytes counter,
 * and the primary Post pill. The pill turns into a spinner while sending (orange while proof of
 * work is mined), so a slow send never looks like a dead tap.
 */
@Composable
internal fun PlaceFeedComposer(
    draft: PlaceFeedDraft,
    placeholder: String,
    personaSuffix: String?,
    isSending: Boolean,
    isMining: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    replyingTo: String? = null,
    onCancelReply: (() -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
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
            .clip(ComposerPanelShape)
            .background(palette.card)
            .padding(top = 10.dp, bottom = 4.dp)
    ) {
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
                    .padding(start = PlaceFeedHorizontalPadding + 4.dp, end = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 3.dp, height = 16.dp)
                        .background(colorScheme.primary, RoundedCornerShape(2.dp))
                )
                Text(
                    text = stringResource(R.string.place_feed_replying_to, replyingTo.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp)
                )
                if (onCancelReply != null) {
                    CircleIconButton(
                        icon = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.place_feed_cancel_reply),
                        onClick = onCancelReply,
                        size = 26.dp,
                        iconSize = 14.dp,
                        contentColor = colorScheme.onSurfaceVariant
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

        var focused by remember { mutableStateOf(false) }
        val fieldColor by animateColorAsState(
            targetValue = if (focused) palette.inputSurfaceFocused else palette.inputSurface,
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "placeFeedComposerFill"
        )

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
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colorScheme.onSurface),
            cursorBrush = SolidColor(colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .heightIn(min = ComposerFieldMinHeight)
                .animateContentSize(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing))
                .clip(ComposerFieldShape)
                .background(fieldColor)
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.text.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            }
        )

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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                        color = colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.place_feed_photo_uploading),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
                draft.uploadError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.error,
                        maxLines = 2
                    )
                }
            }
        }

        // Toolbar: photo, per-post choices, counter, Post.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 12.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleIconButton(
                icon = Icons.Outlined.AddPhotoAlternate,
                contentDescription = stringResource(R.string.place_feed_photo),
                onClick = {
                    photoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                enabled = canAttach,
                size = 34.dp,
                iconSize = 20.dp,
                containerColor = Color.Transparent,
                contentColor = when {
                    !canAttach -> palette.textTertiary
                    draft.attachments.isNotEmpty() -> colorScheme.primary
                    else -> colorScheme.onSurfaceVariant
                }
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IdentityChip(draft = draft, personaSuffix = personaSuffix)
                ExpiryChip(draft = draft)
            }
            if (draft.text.isNotEmpty()) {
                val remaining = PlaceFeedValidation.MAX_COMPOSER_BYTES - draft.text.toByteArray(Charsets.UTF_8).size
                Text(
                    text = remaining.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = BitchatMonoFontFamily),
                    color = when {
                        remaining < 20 -> colorScheme.error
                        remaining < 80 -> palette.accentOrange
                        else -> palette.textTertiary
                    },
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
            PostButton(
                enabled = canSend,
                isSending = isSending,
                isMining = isMining,
                onClick = onSend
            )
        }
    }
}

/** Same min height as the chat composer pill; the field grows to six lines. */
private val ComposerFieldMinHeight = 48.dp
private val ComposerFieldShape = RoundedCornerShape(22.dp)

/** Top corners of the composer panel: the sheet radius, so it reads as a raised sheet. */
private val ComposerPanelShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

@Composable
private fun IdentityChip(draft: PlaceFeedDraft, personaSuffix: String?) {
    val isPersona = draft.identityMode == PostingIdentityMode.PLACE_PERSONA
    PlaceFeedChip(
        text = if (isPersona) {
            personaSuffix?.let { stringResource(R.string.place_feed_identity_persona_suffix, it) }
                ?: stringResource(R.string.place_feed_identity_persona_short)
        } else {
            stringResource(R.string.place_feed_identity_public_short)
        },
        selected = !isPersona,
        iconRes = if (isPersona) R.drawable.ic_spec_shuffle else R.drawable.ic_spec_person,
        restingColor = LocalBitchatPalette.current.inputButton,
        role = Role.Switch,
        onClick = {
            draft.identityMode = if (isPersona) {
                PostingIdentityMode.PUBLIC_IDENTITY
            } else {
                PostingIdentityMode.PLACE_PERSONA
            }
        }
    )
}

@Composable
private fun ExpiryChip(draft: PlaceFeedDraft) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        PlaceFeedChip(
            text = draft.expiry.label(),
            selected = !draft.expiry.isPermanent,
            icon = Icons.Outlined.Timer,
            restingColor = LocalBitchatPalette.current.inputButton,
            role = Role.DropdownList,
            onClickLabel = stringResource(R.string.place_feed_expiry_title),
            onClick = { expanded = true }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.medium
        ) {
            PlaceFeedExpiryOrder.forEach { option ->
                val selected = option == draft.expiry
                DropdownMenuItem(
                    text = {
                        Text(
                            text = expiryMenuLabel(option),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    },
                    trailingIcon = {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    onClick = {
                        draft.expiry = option
                        expanded = false
                    }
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
    else -> stringResource(R.string.place_feed_expiry_fades_after, option.shortLabel)
}

@Composable
private fun PendingAttachmentPill(
    label: String,
    sizeKb: Int?,
    removeEnabled: Boolean,
    onRemove: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .heightIn(min = PlaceFeedChipHeight)
            .clip(CircleShape)
            .background(colorScheme.surfaceContainerHigh)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Image,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colorScheme.onSurface,
            modifier = Modifier.padding(start = 6.dp)
        )
        if (sizeKb != null) {
            Text(
                text = " · ${sizeKb}KB",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = BitchatMonoFontFamily),
                color = palette.textTertiary
            )
        }
        CircleIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.place_feed_photo_remove),
            onClick = onRemove,
            enabled = removeEnabled,
            size = 22.dp,
            iconSize = 12.dp,
            containerColor = colorScheme.surfaceContainerHighest,
            contentColor = if (removeEnabled) colorScheme.onSurfaceVariant else palette.textTertiary
        )
    }
}

/**
 * The primary Post pill. Disabled it sits on the neutral fill; while sending it keeps its
 * width and shows a spinner, in orange while proof of work is mined.
 */
@Composable
private fun PostButton(
    enabled: Boolean,
    isSending: Boolean,
    isMining: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val label = when {
        isMining -> stringResource(R.string.place_feed_mining)
        isSending -> stringResource(R.string.place_feed_sending)
        else -> stringResource(R.string.place_feed_send)
    }
    val active = enabled || isSending
    val container by animateColorAsState(
        targetValue = when {
            isMining -> palette.accentOrange
            active -> colorScheme.primary
            else -> colorScheme.surfaceContainerHighest
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedPostFill"
    )
    val content = if (active) colorScheme.onPrimary else palette.textTertiary
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .pressScaleClickable(onClick = onClick, enabled = enabled, onClickLabel = label, pressedScale = 0.94f)
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(container)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        // The label stays laid out (invisible) under the spinner, so the pill never changes width.
        Text(
            text = stringResource(R.string.place_feed_send),
            style = MaterialTheme.typography.labelLarge,
            color = if (isSending) Color.Transparent else content,
            maxLines = 1
        )
        if (isSending) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = content,
                trackColor = Color.Transparent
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

