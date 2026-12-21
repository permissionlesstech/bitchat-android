package com.bitchat.android.core.ui.component.paper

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
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** Material dropdown menu dressed as a Soft Paper card. */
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
        shape = shape,
        containerColor = palette.card,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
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
 * pill buttons. Use [content] for custom bodies such as text fields; it replaces [text].
 */
@Composable
fun PaperAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirm: PaperDialogAction,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismiss: PaperDialogAction? = null,
    icon: ImageVector? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        containerColor = palette.card,
        tonalElevation = 0.dp,
        iconContentColor = palette.ink,
        titleContentColor = palette.ink,
        textContentColor = palette.inkMuted,
        icon = icon?.let { { PaperHeroIcon(it, size = 32.dp) } },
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
