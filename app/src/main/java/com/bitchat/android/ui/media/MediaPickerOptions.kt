package com.bitchat.android.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

private val AttachTileSize = 56.dp
private val AttachMenuCorner = 22.dp

/**
 * The composer's attach button and the menu it opens: a floating card of large round, coloured
 * tiles with a label under each, one per kind of attachment. Tapping a tile closes the menu and
 * starts that picker; tapping outside or pressing back just closes it.
 */
@Composable
fun MediaPickerOptions(
    modifier: Modifier = Modifier,
    onImagePick: (() -> Unit)? = null,
    onFilePick: (() -> Unit)? = null
) {
    val visible = remember { MutableTransitionState(false) }
    val open = visible.targetState
    val rotation by animateFloatAsState(
        targetValue = if (open) 45f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "attachRotation"
    )

    Box(modifier = modifier) {
        CircleIconButton(
            icon = Icons.Filled.Add,
            contentDescription = stringResource(R.string.cd_pick_media),
            onClick = { visible.targetState = !open },
            size = 40.dp,
            iconSize = 22.dp,
            contentColor = if (open) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.rotate(rotation)
        )

        // Stay composed until the exit animation has finished.
        if (visible.currentState || visible.targetState) {
            val density = LocalDensity.current
            Popup(
                alignment = Alignment.BottomStart,
                offset = with(density) { IntOffset(0, -(52.dp.roundToPx())) },
                onDismissRequest = { visible.targetState = false },
                properties = PopupProperties(focusable = true)
            ) {
                AnimatedVisibility(
                    visibleState = visible,
                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                        scaleIn(
                            spring(dampingRatio = 0.72f, stiffness = 900f),
                            initialScale = 0.8f,
                            transformOrigin = TransformOrigin(0.1f, 1f)
                        ),
                    exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                        scaleOut(tween(BitchatMotion.QUICK_MS), targetScale = 0.9f, transformOrigin = TransformOrigin(0.1f, 1f))
                ) {
                    AttachMenu(
                        onImagePick = onImagePick?.let { pick -> { visible.targetState = false; pick() } },
                        onFilePick = onFilePick?.let { pick -> { visible.targetState = false; pick() } }
                    )
                }
            }
        }
    }
}

@Composable
private fun AttachMenu(
    onImagePick: (() -> Unit)?,
    onFilePick: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val surface = if (colors.background.luminance() < 0.5f) colors.surfaceContainerHigh else palette.card
    Surface(
        shape = RoundedCornerShape(AttachMenuCorner),
        color = surface,
        shadowElevation = 12.dp,
        modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            onImagePick?.let {
                AttachTile(
                    icon = Icons.Filled.Photo,
                    label = stringResource(R.string.media_type_image),
                    color = colors.primary,
                    iconTint = colors.onPrimary,
                    onClick = it
                )
            }
            onFilePick?.let {
                AttachTile(
                    icon = Icons.Filled.Description,
                    label = stringResource(R.string.media_type_file),
                    color = palette.link,
                    iconTint = Color.White,
                    onClick = it
                )
            }
        }
    }
}

/** One attachment kind: a large round tile with its label underneath. */
@Composable
private fun AttachTile(
    icon: ImageVector,
    label: String,
    color: Color,
    iconTint: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.9f)
    Column(
        modifier = Modifier
            .widthIn(min = 72.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconTile(
            icon = icon,
            color = color,
            iconTint = iconTint,
            size = AttachTileSize,
            modifier = Modifier
                .scale(scale)
                .clip(CircleShape)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}
