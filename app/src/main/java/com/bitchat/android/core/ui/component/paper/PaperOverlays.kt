package com.bitchat.android.core.ui.component.paper

import androidx.compose.runtime.remember
import android.view.WindowManager
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** One line of a menu. Every menu of the app is made of these. */
data class PaperMenuAction(
    val title: String,
    val icon: ImageVector? = null,
    val isDestructive: Boolean = false,
    /** For a menu that picks one of several: true for the current one, which gets a check. */
    val isSelected: Boolean? = null,
    /** What choosing it means, in a second, quieter line. */
    val description: String? = null,
    /** A short value at the end of the line, such as a time; below the title where both do not fit. */
    val trailing: String? = null,
    val onClick: () -> Unit,
)

/** A small menu anchored to what opened it: a white card of [PaperMenuItems]. */
@Composable
fun PaperDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    actions: List<PaperMenuAction>,
    modifier: Modifier = Modifier,
) {
    // A choice closes the menu, which goes on showing what was chosen from until it is gone.
    val shown = remember { arrayOf(actions) }
    if (expanded) shown[0] = actions
    PaperDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        // Descriptions wrap instead of stretching the menu from edge to edge.
        modifier = modifier.widthIn(max = MenuMaxWidth)
    ) {
        PaperMenuItems(
            actions = shown[0].map { action ->
                action.copy(
                    onClick = {
                        onDismissRequest()
                        action.onClick()
                    }
                )
            }
        )
    }
}

/** The lines of a menu: a glyph and a label each, with hairlines between them. */
@Composable
fun PaperMenuItems(
    actions: List<PaperMenuAction>,
    enabled: Boolean = true,
) {
    val palette = LocalPaperPalette.current
    actions.forEachIndexed { index, action ->
        if (index > 0) {
            PaperDivider(startInset = if (action.icon != null) MenuTextInset else MenuRowPadding)
        }
        val color = if (action.isDestructive) palette.accentRed else palette.ink
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = action.onClick)
                .then(
                    if (action.isSelected != null) {
                        Modifier.semantics { selected = action.isSelected }
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = MenuRowPadding, vertical = 10.dp),
        ) {
            action.icon?.let { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = color.copy(alpha = MenuIconAlpha),
                    modifier = Modifier.size(MenuIconSize),
                )
                Spacer(Modifier.width(MenuIconGap))
            }
            Column(Modifier.weight(1f)) {
                // With large text the value goes below the title rather than taking its room.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = action.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (action.isSelected == true) FontWeight.SemiBold else null,
                        color = color,
                        modifier = Modifier.padding(end = if (action.trailing != null) MenuIconGap else 0.dp),
                    )
                    action.trailing?.let { trailing ->
                        Text(
                            text = trailing,
                            style = PaperType.monoValue.copy(textDirection = TextDirection.Content),
                            color = palette.inkMuted,
                        )
                    }
                }
                action.description?.let { description ->
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                    )
                }
            }
            if (action.isSelected != null) {
                Spacer(Modifier.width(MenuIconGap))
                Box(Modifier.size(18.dp)) {
                    if (action.isSelected) {
                        Icon(PaperIcons.Check, contentDescription = null, tint = palette.ink)
                    }
                }
            }
        }
    }
}

private val MenuMaxWidth = 300.dp
private val MenuRowPadding = 16.dp
private val MenuIconSize = 18.dp
private val MenuIconGap = 14.dp
private val MenuTextInset = MenuRowPadding + MenuIconSize + MenuIconGap
private const val MenuIconAlpha = 0.75f

/**
 * Material's menu window, except that it leaves the keyboard alone. Material's own takes the input
 * focus, which hides an open keyboard and drops the screen behind the menu. This one still takes
 * the back gesture and the taps beside it, but nothing inside it can be typed into.
 */
private val MenuPopupProperties = PopupProperties(
    flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
)

/**
 * Material dropdown menu dressed as a Soft Paper card, for content other than plain lines. Not for
 * text fields: see [MenuPopupProperties].
 */
@Composable
fun PaperDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = PaperShapes.CardSmall,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPaperPalette.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        properties = MenuPopupProperties,
        shape = shape,
        containerColor = palette.card,
        tonalElevation = 0.dp,
        // The most a popup window leaves room for; a taller shadow is cut off in a straight line.
        shadowElevation = 8.dp,
        border = if (palette.useCardHairline) BorderStroke(1.dp, palette.hairline) else null,
        content = content,
    )
}

/** One button of a [PaperAlertDialog]. */
data class PaperDialogAction(
    val text: String,
    val onClick: () -> Unit,
    val style: PaperButtonStyle = PaperButtonStyle.Primary,
    val enabled: Boolean = true,
)

/**
 * The app's dialog: a white card (lifted charcoal at night) with a sans title, muted body and
 * pill buttons. Use [content] for custom bodies such as text fields; it replaces [text]. It has no
 * icon on purpose: Material centres the title of a dialog with one, and the app's all start at the
 * same edge.
 */
@Composable
fun PaperAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirm: PaperDialogAction,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismiss: PaperDialogAction? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        containerColor = palette.card,
        tonalElevation = 0.dp,
        titleContentColor = palette.ink,
        textContentColor = palette.inkMuted,
        title = { Text(title, style = PaperType.title) },
        text = if (content != null || text != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (content != null) content() else Text(text!!, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            null
        },
        confirmButton = {
            PaperButton(
                text = confirm.text,
                onClick = confirm.onClick,
                style = confirm.style,
                enabled = confirm.enabled,
                compact = true,
            )
        },
        dismissButton = dismiss?.let {
            {
                PaperButton(
                    text = it.text,
                    onClick = it.onClick,
                    style = it.style,
                    enabled = it.enabled,
                    compact = true,
                )
            }
        },
    )
}
