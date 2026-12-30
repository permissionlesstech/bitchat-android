package com.bitchat.android.ui.placefeed

import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.core.ui.component.paper.onHoldAnywhere
import com.bitchat.android.core.ui.rememberPressScale
import com.bitchat.android.ui.message.MessageSpecialParser
import com.bitchat.android.ui.message.openMessageUrl
import com.bitchat.android.ui.message.splitTrailingUrlPunctuation
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Everything a card needs to know about a post beyond the post itself. */
internal data class PlaceFeedPostMeta(
    val isOwn: Boolean,
    val trust: PlaceFeedAuthorTrust,
    val replyCount: Int,
    val reactions: List<PlaceFeedReaction>,
    val parentAuthor: String? = null
)

/** Every action a card can raise; a null callback hides the matching affordance. */
internal class PlaceFeedPostActions(
    val onOpenThread: (() -> Unit)?,
    val onReply: (() -> Unit)?,
    val onOpenAuthor: () -> Unit,
    val onToggleReaction: (String) -> Unit,
    val onDelete: (() -> Unit)?,
    val onBlock: (() -> Unit)?,
    val onCopyText: () -> Unit,
    val onCopyNpub: () -> Unit,
    val onOpenPhoto: (PlaceFeedPhoto) -> Unit
)

/**
 * A top-level Place Feed post, set like a Soft Paper chat card: a white card on the paper, the
 * author's name beside their identity dot, metadata as whispered mono labels, the post in the
 * reading sans, and a quiet footer of reactions and the reply count. The whole card opens the
 * thread, and its menu when held; the author line, links, photos, chips and overflow are their own
 * targets.
 */
@Composable
internal fun PlaceFeedPostCard(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    nowSeconds: Long,
    autoLoadMedia: Boolean,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.985f)
    val openThread = actions.onOpenThread
    val menu = remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (openThread != null) Modifier.scale(scale) else Modifier)
            .paperCard(
                shape = PlaceFeedCardShape,
                // The root of an open thread floats a step above its replies.
                elevation = if (emphasized) PaperElevation.Floating else PaperElevation.Raised
            )
            .onHoldAnywhere(stringResource(R.string.place_feed_more_actions)) { menu.value = true }
            .then(
                if (openThread != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClickLabel = stringResource(R.string.place_feed_open_thread),
                        onClick = openThread
                    )
                } else {
                    Modifier
                }
            )
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PlaceFeedAuthorLine(
            post = post,
            meta = meta,
            actions = actions,
            nowSeconds = nowSeconds,
            avatarSize = 30,
            menu = menu
        )
        PlaceFeedPostBody(
            post = post,
            autoLoadMedia = autoLoadMedia,
            onOpenPhoto = actions.onOpenPhoto,
            modifier = Modifier.padding(end = 8.dp)
        )
        PlaceFeedPostFooter(
            post = post,
            meta = meta,
            actions = actions
        )
    }
}

/** Post text in the reading sans with its links, then its photos. */
@Composable
internal fun PlaceFeedPostBody(
    post: PlaceFeedPost,
    autoLoadMedia: Boolean,
    onOpenPhoto: (PlaceFeedPhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (post.content.isNotBlank()) {
            val context = LocalContext.current
            val palette = LocalPaperPalette.current
            val text = remember(post.content, palette.link, context) {
                postTextWithLinks(post.content, palette.link) { openMessageUrl(context, it) }
            }
            Text(
                text = text,
                style = ChatVisualTokens.MessageBodyStyle,
                color = palette.ink
            )
        }
        post.attachments.forEach { attachment ->
            PlaceFeedAttachment(
                attachment = attachment,
                autoLoad = autoLoadMedia,
                onOpen = onOpenPhoto
            )
        }
    }
}

/**
 * [content] with every web address as a link, styled as in the chats. Taps beside a link still
 * reach the card.
 */
internal fun postTextWithLinks(content: String, linkColor: Color, onOpen: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        val styles = TextLinkStyles(
            SpanStyle(color = linkColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
        )
        var end = 0
        MessageSpecialParser.findUrls(content).forEach { match ->
            val url = splitTrailingUrlPunctuation(match.url).first
            if (match.start < end || url.isEmpty()) return@forEach
            append(content, end, match.start)
            withLink(LinkAnnotation.Clickable(url, styles) { onOpen(url) }) {
                append(RtlBidiHelper.isolateLtr(url))
            }
            end = match.start + url.length
        }
        append(content, end, content.length)
    }
