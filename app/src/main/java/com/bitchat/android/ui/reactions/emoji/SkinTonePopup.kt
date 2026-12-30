package com.bitchat.android.ui.reactions.emoji

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates

/** Sizes for the variant popup, in pixels. */
internal data class VariantPopupMetrics(
    val slot: Float,
    val gap: Float,
    val padding: Float,
    /** Closest the popup comes to the edges of the picker. */
    val margin: Float,
    /** Space between the popup and the emoji it belongs to. */
    val offset: Float,
)

/** Where the popup and each of its variants sit, in the picker's coordinates. */
internal data class VariantPopupLayout(
    val bounds: Rect,
    /** One per variant, in the variants' order. */
    val slots: List<Rect>,
    /** The popup hangs below the emoji because there is no room above it. */
    val below: Boolean,
    /** Horizontal centre of the emoji, as a fraction of the popup's width, for its growth origin. */
    val anchorFraction: Float,
)

/**
 * Rows for an emoji's variants: one row for a plain skin-tone set; rows of six for the
 * gender sets (neutral, women, men); and the default alone above a five-by-five grid for
 * two-person emoji such as handshakes, where each person has their own tone.
 */
internal fun variantRows(variants: List<String>): List<List<String>> = when {
    variants.size <= 6 -> listOf(variants)
    variants.size % 6 == 0 -> variants.chunked(6)
    (variants.size - 1) % 5 == 0 -> listOf(variants.take(1)) + variants.drop(1).chunked(5)
    else -> variants.chunked(6)
}

/** Places the popup centred over [anchor], or under it when it does not fit above. */
internal fun placeVariantPopup(
    anchor: Rect,
    rows: List<List<String>>,
    host: Size,
    metrics: VariantPopupMetrics,
): VariantPopupLayout {
    val columns = rows.maxOf { it.size }
    fun span(count: Int) = count * metrics.slot + (count - 1).coerceAtLeast(0) * metrics.gap
    val width = metrics.padding * 2 + span(columns)
    val height = metrics.padding * 2 + span(rows.size)

    val maxLeft = (host.width - metrics.margin - width).coerceAtLeast(metrics.margin)
    val left = (anchor.center.x - width / 2).coerceIn(metrics.margin, maxLeft)
    val above = anchor.top - metrics.offset - height
    val below = above < metrics.margin
    val top = if (below) anchor.bottom + metrics.offset else above

    val slots = rows.flatMapIndexed { row, forms ->
        val rowLeft = left + (width - span(forms.size)) / 2
        val rowTop = top + metrics.padding + row * (metrics.slot + metrics.gap)
        forms.indices.map { column ->
            val slotLeft = rowLeft + column * (metrics.slot + metrics.gap)
            Rect(slotLeft, rowTop, slotLeft + metrics.slot, rowTop + metrics.slot)
        }
    }
    return VariantPopupLayout(
        bounds = Rect(left, top, left + width, top + height),
        slots = slots,
        below = below,
        anchorFraction = ((anchor.center.x - left) / width).coerceIn(0f, 1f),
    )
}

/**
 * The variant under a finger at [position], or -1. Generous around the popup, so a finger
 * sliding just past it still picks the nearest variant, as the reaction bar does.
 */
internal fun VariantPopupLayout.variantNear(position: Offset, metrics: VariantPopupMetrics): Int {
    if (!bounds.inflate(metrics.slot * 0.75f).contains(position)) return -1
    return slots.indices.minByOrNull { (slots[it].center - position).getDistanceSquared() } ?: -1
}

/** The variant popup of the emoji picker: which emoji it is for, and where the finger is. */
@Stable
internal class SkinTonePopupState {
    var choice by mutableStateOf<EmojiChoice?>(null)
        private set

    /** The form the emoji is shown in now, ringed in the popup. */
    var current by mutableStateOf<String?>(null)
        private set

    var layout by mutableStateOf<VariantPopupLayout?>(null)
        private set

    var hovered by mutableIntStateOf(-1)
        private set

    /** The picker area the popup is drawn in. */
    var host: LayoutCoordinates? = null
    var metrics: VariantPopupMetrics? = null

    val isOpen: Boolean get() = choice != null

    /** Opens over the emoji at [anchor], in [host] coordinates. */
    fun open(choice: EmojiChoice, current: String, anchor: Rect) {
        val host = host ?: return
        val metrics = metrics ?: return
        if (choice.variants.isEmpty()) return
        layout = placeVariantPopup(
            anchor,
            variantRows(choice.variants),
            Size(host.size.width.toFloat(), host.size.height.toFloat()),
            metrics,
        )
        this.choice = choice
        this.current = current
        hovered = -1
    }

    /** Tracks the finger, in [host] coordinates. True when it moved to another variant. */
    fun hover(position: Offset): Boolean {
        if (!isOpen) return false
        val layout = layout ?: return false
        val metrics = metrics ?: return false
        val next = layout.variantNear(position, metrics)
        if (next == hovered) return false
        hovered = next
        return next >= 0
    }

    /** The variant the finger was lifted on, closing the popup; null leaves it open for a tap. */
    fun release(): String? {
        val variant = choice?.variants?.getOrNull(hovered) ?: return null
        close()
        return variant
    }

    /** The rest of it stays, for the popup to draw while it goes away. */
    fun close() {
        choice = null
    }
}
