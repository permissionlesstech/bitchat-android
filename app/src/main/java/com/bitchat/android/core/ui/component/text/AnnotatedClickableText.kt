package com.bitchat.android.core.ui.component.text

import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow

/**
 * Marks a range to be drawn on a rounded background. The item is the colour, as
 * [Color.value] in decimal. [AnnotatedClickableText] draws it; a plain span background would be
 * a hard rectangle.
 */
const val ROUNDED_HIGHLIGHT_TAG = "rounded_highlight"

internal data class ClickedAnnotation(
    val tag: String,
    val item: String,
)

internal fun findAnnotationAt(
    text: AnnotatedString,
    offset: Int,
    annotationTags: List<String>,
): ClickedAnnotation? {
    for (tag in annotationTags) {
        text.getStringAnnotations(tag = tag, start = offset, end = offset)
            .firstOrNull()
            ?.let { annotation ->
                return ClickedAnnotation(tag = tag, item = annotation.item)
            }
    }
    return null
}

/**
 * This text as a screen reader needs it. Taps on [annotationTags] are found by their position,
 * which says nothing to a screen reader; as links they are listed and opened from its own menu.
 */
internal fun AnnotatedString.withLinksFor(
    annotationTags: List<String>,
    onClick: (tag: String, item: String) -> Unit,
): AnnotatedString {
    val annotations = annotationTags.flatMap { getStringAnnotations(it, 0, length) }
    if (annotations.isEmpty()) return this
    return buildAnnotatedString {
        append(this@withLinksFor)
        annotations.forEach { range ->
            addLink(LinkAnnotation.Clickable(range.tag) { onClick(range.tag, range.item) }, range.start, range.end)
        }
    }
}

/** One rounded box per line of each [ROUNDED_HIGHLIGHT_TAG] range. */
private fun DrawScope.drawRoundedHighlights(
    text: AnnotatedString,
    layout: TextLayoutResult,
    padding: Float,
    radius: Float,
) {
    val length = layout.layoutInput.text.length
    text.getStringAnnotations(ROUNDED_HIGHLIGHT_TAG, 0, text.length).forEach { annotation ->
        val color = annotation.item.toULongOrNull()?.let { Color(it) } ?: return@forEach
        (annotation.start until minOf(annotation.end, length))
            .groupBy(layout::getLineForOffset)
            .values
            .forEach { offsets ->
                val box = offsets
                    .map(layout::getBoundingBox)
                    .filter { it.width > 0f }
                    .reduceOrNull { first, second ->
                        Rect(
                            minOf(first.left, second.left),
                            minOf(first.top, second.top),
                            maxOf(first.right, second.right),
                            maxOf(first.bottom, second.bottom),
                        )
                    } ?: return@forEach
                drawRoundRect(
                    color = color,
                    topLeft = Offset(box.left - padding, box.top),
                    size = Size(box.width + padding * 2, box.height),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AnnotatedClickableText(
    text: AnnotatedString,
    annotationTags: List<String>,
    onAnnotationClick: (tag: String, item: String) -> Boolean,
    modifier: Modifier = Modifier,
    /**
     * Set when the text as a whole does one thing: a screen reader then offers its first annotation
     * as a button that says this, rather than as a link within the words.
     */
    clickLabel: String? = null,
    /** Knocks as it fires, so a caller must not add a second haptic. */
    onLongPress: (() -> Unit)? = null,
    color: Color = Color.Unspecified,
    fontFamily: FontFamily? = null,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentOnAnnotationClick by rememberUpdatedState(onAnnotationClick)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val haptic = LocalHapticFeedback.current
    val spokenText = remember(text, annotationTags, clickLabel != null) {
        if (clickLabel != null) text
        else text.withLinksFor(annotationTags) { tag, item -> currentOnAnnotationClick(tag, item) }
    }

    val highlightPadding = with(LocalDensity.current) { 1.dp.toPx() }
    val highlightRadius = with(LocalDensity.current) { 5.dp.toPx() }
    Text(
        text = text,
        modifier = modifier.drawBehind {
            val layout = layoutResult ?: return@drawBehind
            drawRoundedHighlights(text, layout, highlightPadding, highlightRadius)
        }.pointerInput(text, annotationTags, onLongPress != null) {
            detectTapGestures(
                onTap = { position ->
                    val offset = layoutResult
                        ?.getOffsetForPosition(position)
                        ?: return@detectTapGestures

                    var remainingTags = annotationTags
                    while (remainingTags.isNotEmpty()) {
                        val annotation = findAnnotationAt(
                            text = text,
                            offset = offset,
                            annotationTags = remainingTags,
                        ) ?: break
                        if (currentOnAnnotationClick(annotation.tag, annotation.item)) {
                            return@detectTapGestures
                        }
                        remainingTags = remainingTags.drop(
                            remainingTags.indexOf(annotation.tag) + 1
                        )
                    }
                },
                // Looked up when it fires: this block outlives many recompositions.
                onLongPress = if (onLongPress != null) {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnLongPress?.invoke()
                    }
                } else {
                    null
                },
            )
        }.semantics {
            this.text = spokenText
            if (clickLabel != null) {
                onClick(clickLabel) {
                    annotationTags.any { tag ->
                        text.getStringAnnotations(tag, 0, text.length).firstOrNull()
                            ?.let { currentOnAnnotationClick(tag, it.item) } == true
                    }
                }
            }
            if (onLongPress != null) {
                onLongClick {
                    currentOnLongPress?.invoke()
                    true
                }
            }
        },
        color = color,
        fontFamily = fontFamily,
        softWrap = softWrap,
        overflow = overflow,
        style = style,
        onTextLayout = { result ->
            layoutResult = result
            onTextLayout?.invoke(result)
        },
    )
}
