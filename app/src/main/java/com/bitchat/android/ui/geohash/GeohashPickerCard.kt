package com.bitchat.android.ui.geohash

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.geohash.GeohashChannelActivity
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/** First-run gesture coaching in the card, so it covers none of the map. Gone once it is touched. */
@Composable
internal fun PickerGestureHints(visible: Boolean, showTapHint: Boolean) {
    var timedOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(GESTURE_HINT_TIMEOUT_MS)
        timedOut = true
    }
    AnimatedVisibility(
        visible = visible && !timedOut,
        enter = fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) + expandVertically(tween(BitchatMotion.EMPHASIZED_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(tween(BitchatMotion.STANDARD_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            GestureHint(PaperIcons.Rotate3d, stringResource(R.string.globe_hint_drag))
            Spacer(Modifier.width(16.dp))
            GestureHint(PaperIcons.ZoomIn, stringResource(R.string.globe_hint_pinch))
            PaperReveal(showTapHint, style = PaperRevealStyle.Inline) {
                Box(Modifier.padding(start = 16.dp)) {
                    GestureHint(PaperIcons.Pointer, stringResource(R.string.globe_hint_tap))
                }
            }
        }
    }
}

private const val GESTURE_HINT_TIMEOUT_MS = 12_000L

@Composable
private fun GestureHint(icon: ImageVector, label: String) {
    val palette = LocalPaperPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, contentDescription = null, tint = palette.ink, modifier = Modifier.size(15.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.inkMuted,
            maxLines = 1
        )
    }
}

@Composable
internal fun PickerCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    PickerChromeSurface(modifier = modifier.fillMaxWidth(), shape = PaperShapes.Card) {
        Column(Modifier.padding(PaperSpacing.Card + 2.dp)) { content() }
    }
}

/**
 * The cell under the crosshair: its geohash, which can also be typed, its level and coverage, its
 * activity, and the button that takes you there.
 */
@Composable
internal fun PickerSelectionSummary(
    entry: GeohashEntry,
    geohash: String,
    level: GeohashChannelLevel,
    coverage: String,
    channel: GeohashChannelActivity?,
    busiestInside: GeohashChannelActivity?,
    colors: GlobeActivityColors,
    onTeleport: (String) -> Unit,
    /** Shows a typed place on the map. */
    onTyped: (String) -> Unit,
    /** Goes to a place that was tapped. */
    onPick: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    val focusManager = LocalFocusManager.current
    val target = entry.target(geohash)
    LaunchedEffect(entry.typed) {
        val place = entry.typed?.takeIf(Geohash::isValidLowercase) ?: return@LaunchedEffect
        // Turns the globe once the typing pauses, not on every key.
        delay(TYPING_PAUSE_MS)
        onTyped(place)
    }
    Column {
        GeohashField(
            value = entry.text(geohash),
            onValueChange = entry::type,
            onDone = {
                focusManager.clearFocus()
                target?.let(onTeleport)
            },
            modifier = Modifier.padding(bottom = 12.dp)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MonoLabel(text = "${levelName(level)} · $coverage")
                val lastChannel = lastShown(channel)
                PaperSwap(channel != null) { isActive ->
                    if (isActive && lastChannel != null) {
                        GeohashActivityLine(lastChannel, colors, Modifier.padding(top = 4.dp))
                    } else {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PaperDot(color = palette.inkFaint.copy(alpha = 0.6f), size = 6.dp)
                            Text(
                                text = stringResource(R.string.globe_no_activity),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            PaperButton(
                text = stringResource(R.string.teleport),
                onClick = { target?.let(onTeleport) },
                enabled = target != null
            )
        }
        PaperReveal(busiestInside) { busiest ->
            Column {
                PaperDivider(modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                GeohashActivityRow(
                    channel = busiest,
                    colors = colors,
                    leadingIcon = PaperIcons.Flame,
                    onClick = { onPick(busiest.geohash) }
                )
            }
        }
    }
}

private const val TYPING_PAUSE_MS = 500L
private const val MAX_GEOHASH_LENGTH = 12
private const val GEOHASH_ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

/** The selected geohash in a well, so it reads as something to type into. */
@Composable
private fun GeohashField(
    value: String,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val style = PaperType.monoValue.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = palette.ink,
        textDirection = TextDirection.Ltr
    )
    BasicTextField(
        value = value,
        onValueChange = { text ->
            onValueChange(text.lowercase().filter { it in GEOHASH_ALPHABET }.take(MAX_GEOHASH_LENGTH))
        },
        textStyle = style,
        cursorBrush = SolidColor(palette.action),
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Go
        ),
        keyboardActions = KeyboardActions(onGo = { onDone() }),
        decorationBox = { field ->
            // "#" and the geohash are one word, which reads left to right in every language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(palette.sunken, PaperShapes.Well)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val label = stringResource(R.string.geohash_placeholder)
                    // Spoken as the name of the field.
                    Text(
                        text = stringResource(R.string.hash_symbol),
                        style = style,
                        color = palette.inkFaint,
                        modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(label) }
                    )
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) {
                            Text(
                                text = label,
                                style = style,
                                color = palette.inkFaint,
                                modifier = Modifier.clearAndSetSemantics {}
                            )
                        }
                        field()
                    }
                    Icon(
                        imageVector = PaperIcons.Pencil,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.inkFaint
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
    )
}
