package com.bitchat.watch.ui

import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.withStrokeScale

/**
 * [PaperIcons] cut for marks of 11 to 14dp beside text. A glyph's stroke shrinks with its size, and
 * at list weight these would be hairlines next to semibold names.
 */
internal object WearGlyphs {
    private const val SMALL_STROKE = 1.35f

    val Users by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Users.withStrokeScale(SMALL_STROKE) }
    val Mail by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Mail.withStrokeScale(SMALL_STROKE) }
    val Lock by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Lock.withStrokeScale(SMALL_STROKE) }
    val LockOpen by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.LockOpen.withStrokeScale(SMALL_STROKE) }
    val Pencil by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Pencil.withStrokeScale(SMALL_STROKE) }
}
