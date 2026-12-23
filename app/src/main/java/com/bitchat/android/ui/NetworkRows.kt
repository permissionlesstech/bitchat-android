package com.bitchat.android.ui

import com.bitchat.android.util.RtlBidiHelper
import java.util.Date
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCardSlice
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer

private val AvatarGutter = 12.dp

/** Height of a row with a single line: a 44dp avatar with 8dp above and below. */
private val NetworkRowMinHeight = 60.dp

/** Rules between avatar-led rows start under the name, past the avatar. */
internal val NetworkRowDividerInset = PaperSpacing.Card + PeerAvatarSize + AvatarGutter

/** One list item of the network sheet: a slice of its section's card, with a rule above it. */
@Composable
internal fun NetworkCardRow(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    PaperCardSlice(isFirst = isFirst, isLast = isLast, modifier = modifier) {
        Column {
            if (!isFirst) PaperDivider(startInset = NetworkRowDividerInset)
            content()
        }
    }
}

/**
 * The one row layout of the network sheet: an avatar, a [title] line and optional [details].
 * Avatars share one slot, so names line up across the whole sheet.
 */
@Composable
internal fun NetworkRow(
    avatar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = NetworkRowMinHeight,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    details: (@Composable RowScope.() -> Unit)? = null,
    title: @Composable RowScope.() -> Unit
) {
    val interaction = if (onClick == null) Modifier else Modifier.combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(interaction)
            .heightIn(min = minHeight)
            .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AvatarGutter)
    ) {
        Box(modifier = Modifier.width(PeerAvatarSize), contentAlignment = Alignment.Center) { avatar() }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = title
            )
            if (details != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = details
                )
            }
        }
    }
}

/** A name and its disambiguating [suffix]. */
@Composable
internal fun RowScope.NetworkName(
    name: String,
    suffix: String = "",
    isEmphasized: Boolean = false,
    color: Color = LocalPaperPalette.current.ink,
    /** Mono for a piece of an ID, sans for words. */
    suffixStyle: TextStyle = PaperType.monoValue
) {
    Row(
        modifier = Modifier.weight(1f, fill = false),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (isEmphasized) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                style = suffixStyle,
                color = LocalPaperPalette.current.inkFaint,
                maxLines = 1,
                modifier = Modifier.padding(start = 2.dp)
            )
        }
    }
}

/**
 * How a reachable person can be reached: a green transport while they are in range, or a purple
 * globe while they are only reachable over Nostr. Everyone else gets no badge.
 */
@Composable
internal fun ReachabilityBadge(
    isConnected: Boolean,
    isWifiAware: Boolean,
    isDirect: Boolean
) {
    val palette = LocalPaperPalette.current
    Icon(
        painter = painterResource(
            conversationTransportIcon(
                isReachedOverInternet = !isConnected,
                isWifiAware = isWifiAware,
                isDirect = isDirect
            )
        ),
        contentDescription = reachabilityDescription(
            isConnected = isConnected,
            isReachableOverNostr = true,
            isWifiAware = isWifiAware,
            isDirect = isDirect
        ),
        modifier = Modifier.size(12.dp),
        tint = if (isConnected) palette.accentGreen else palette.accentPurple
    )
}

@Composable
internal fun reachabilityDescription(
    isConnected: Boolean,
    isReachableOverNostr: Boolean,
    isWifiAware: Boolean,
    isDirect: Boolean
): String = stringResource(
    when {
        !isConnected && isReachableOverNostr -> R.string.offline_reachable_via_nostr
        !isConnected -> R.string.offline_not_in_mesh
        isWifiAware -> R.string.cd_direct_wifi_aware
        isDirect -> R.string.cd_direct_bluetooth
        else -> R.string.cd_routed_mesh
    }
)

/** What is typed but not sent to [conversationID]. Empty when nothing is. */
@Composable
internal fun rememberConversationDraft(viewModel: ChatViewModel, conversationID: String): String {
    val drafts by viewModel.conversationDrafts.collectAsStateWithLifecycle()
    return remember(drafts, conversationID) { viewModel.conversationDraft(conversationID).trim() }
}

/** Says that a [draft] waits in this person's chat. */
@Composable
internal fun RowScope.DraftPreview(draft: String) {
    Text(
        text = stringResource(R.string.conversation_draft_preview, draft),
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
        color = LocalPaperPalette.current.accentOrange,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f)
    )
}

/** Someone we have not written with yet, perhaps with a [draft] waiting. */
@Composable
internal fun NetworkPersonRow(
    person: NetworkPerson,
    draft: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val name = splitSuffix(person.displayName).first
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = name,
                color = colorForPeer(PeerIdentity.mesh(person.peerID), palette),
                isFavorite = person.isFavorite,
                theyFavoritedUs = person.theyFavoritedUs,
                isVerified = person.isVerified,
                isOffline = !person.isConnected,
                badge = if (!person.isConnected && !person.isReachableOverNostr) null else {
                    {
                        ReachabilityBadge(
                            isConnected = person.isConnected,
                            isWifiAware = person.isWifiAware,
                            isDirect = person.isDirect
                        )
                    }
                }
            )
        },
        modifier = modifier,
        onClick = onClick,
        // The badge says how someone in range is connected. Words are for those who are not.
        details = if (person.isConnected && draft.isEmpty()) null else {
            {
                if (draft.isNotEmpty()) DraftPreview(draft) else PeerPresenceLabel(
                    text = reachabilityDescription(
                        isConnected = false,
                        isReachableOverNostr = person.isReachableOverNostr,
                        isWifiAware = false,
                        isDirect = false
                    ),
                    dotColor = if (person.isReachableOverNostr) palette.accentPurple else palette.inkFaint
                )
            }
        }
    ) {
        NetworkName(
            name = truncateNickname(name),
            suffix = person.suffix,
            color = if (person.isConnected) palette.ink else palette.inkMuted
        )
    }
}

/**
 * Mono label above a section's card, with a rolling [count] and, for sections that say how people
 * got here, a [dotColor].
 */
@Composable
internal fun NetworkSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    countDescription: String? = null,
    dotColor: Color? = null
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
            .padding(start = 6.dp, end = 4.dp, top = PaperSpacing.Group, bottom = PaperSpacing.Label)
            .semantics(mergeDescendants = true) {
                heading()
                if (countDescription != null) contentDescription = countDescription
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (dotColor != null) PaperDot(color = dotColor, size = 6.dp)
        MonoLabel(text = text, style = PaperType.monoSection, color = palette.sectionLabel)
        if (count != null) {
            AnimatedCount(
                count = count,
                style = PaperType.monoSection,
                color = palette.inkMuted,
                modifier = Modifier
                    .background(palette.sunken, PaperShapes.Pill)
                    .padding(horizontal = 7.dp)
            )
        }
    }
}

@Composable
internal fun NetworkSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
            .padding(bottom = 12.dp),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = {
            Text(
                text = stringResource(R.string.network_search),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(PaperIcons.Search, contentDescription = null, modifier = Modifier.size(20.dp))
        },
        trailingIcon = if (query.isEmpty()) null else {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = PaperIcons.Close,
                        contentDescription = stringResource(R.string.clear),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        },
        // Results follow the text, so the search key only has to get the keyboard out of the way.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        colors = paperTextFieldColors(),
        shape = PaperShapes.Pill
    )
}

/** Starts a group from anywhere in the list. Shrinks to its icon once the list is scrolled. */
@Composable
internal fun NewGroupButton(
    isExpanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val label = stringResource(R.string.group_new)
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = PaperShapes.Pill,
        color = palette.action,
        contentColor = palette.onAction,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minWidth = 52.dp, minHeight = 52.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = PaperIcons.Plus,
                contentDescription = label.takeUnless { isExpanded },
                modifier = Modifier.size(20.dp)
            )
            AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally()
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp, end = 6.dp)
                )
            }
        }
    }
}

/** For when the page has nothing to list, set like every other empty page. */
@Composable
internal fun NetworkNotice(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    isLoading: Boolean = false
) {
    PaperEmptyState(
        icon = icon,
        title = title,
        body = text,
        loading = isLoading,
        modifier = modifier.padding(top = 48.dp)
    )
}

/** The time today, "Yesterday", the weekday within a week, and the date before that. */
@Composable
internal fun conversationTimeLabel(timestampMs: Long): String {
    val context = LocalContext.current
    val nowMs = System.currentTimeMillis()
    val timeFormatter = rememberMessageTimeFormatter()
    return when {
        // Written exactly as under a message.
        DateUtils.isToday(timestampMs) -> RtlBidiHelper.isolate(timeFormatter.format(Date(timestampMs)))
        DateUtils.isToday(timestampMs + DateUtils.DAY_IN_MILLIS) ->
            DateUtils.getRelativeTimeSpanString(
                timestampMs, nowMs, DateUtils.DAY_IN_MILLIS
            ).toString()
        nowMs - timestampMs in 0 until 6 * DateUtils.DAY_IN_MILLIS ->
            DateUtils.formatDateTime(
                context,
                timestampMs,
                DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
            )
        else -> DateUtils.formatDateTime(
            context, timestampMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        )
    }
}
