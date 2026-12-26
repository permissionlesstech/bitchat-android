package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.nostr.placefeed.PostingIdentityMode
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft

/** Who the post is from. Both choices say what they mean, so the public one is never a stray tap. */
@Composable
internal fun IdentityChip(draft: PlaceFeedDraft) {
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
internal fun ExpiryChip(draft: PlaceFeedDraft) {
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
